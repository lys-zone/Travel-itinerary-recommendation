"""行程规划：TOP-TW 建模（A-03）与初始解构造。

当前版本（S5-4 第一阶段）提供：
    1) 候选池：四路召回 Top-N（不含住宿）+ 住宿候选单独取；
    2) 初始解：地理聚类分天 → 每天最便宜插入 → 时间轴推演校验；
    3) 住宿锚点：每晚 1 个、相邻日优先复用、次日从酒店出发（TD-34）。

目标函数（与《任务书》§4.4 一致，ALNS 阶段直接复用）：
    max  Σ p_i − λ·Σ t_ij − μ·Σ c_i
其中 p_i 为发现页综合分（0~1），t_ij 为交通分钟，c_i 为单次消费（元）。

待办：ALNS 破坏/修复算子（TD 内后续）、交通矩阵替换（TD-13）、行程落库（S5-4f）。
"""

from __future__ import annotations

import math
from dataclasses import dataclass, field
from datetime import date, timedelta

import numpy as np

from features import FeatureStore
from geo import haversine_m
from recall import DAILY_BUDGET, recall
from travel import TravelEstimator, estimate_leg, pick_mode

# 每日 POI 上限：轻松 3 / 适中 5 / 紧凑 7
PACE_MAX_POIS = {"relaxed": 3, "moderate": 5, "packed": 7}
# 一天可用的游玩时长（分钟）：自定义时间窗优先，否则按 pace
PACE_DAY_MINUTES = {"relaxed": 600, "moderate": 720, "packed": 780}
# 停留时长按 pace 缩放（TD-44）：轻松放慢、紧凑压缩
PACE_STAY_FACTOR = {"relaxed": 1.2, "moderate": 1.0, "packed": 0.8}
DAY_START_MIN = 9 * 60
# 等待开门超过该值就跳过该点，避免"到了门口干等两小时"
MAX_WAIT_MIN = 90
# 晚餐单独放宽：下午行程 15:30 结束到 17:00 正好卡在 90 分钟边界
MAX_WAIT_DINNER_MIN = 150
# 同类景点每天限额：只针对"公园/广场"这类内容量低的类目，避免"一天三家公园"
DAY_L3_CAP = {"公园": 2, "公园广场": 1, "城市广场": 1}
# 低内容量类目的排序降权：它们更适合"顺路一逛"，不该挤掉博物馆/寺庙等主体景点
LOW_VALUE_L3 = {"公园", "公园广场", "城市广场"}
LOW_VALUE_FACTOR = 0.7
# 住宿价格区间（元/晚）：预算档位决定"住哪一档"，DP 只在区间内优化，
# 避免"高预算住青旅、低预算住五星"这种与档位不符的结果
LODGING_TIER_RANGE = {
    "low": (100.0, 240.0),
    "medium": (200.0, 380.0),
    "high": (380.0, 900.0),
}
# 换酒店的等效惩罚（元）：reuse=少搬行李优先（愿意为不搬行李多花钱），
# cheap=价格优先（换店几乎不痛），auto=折中
LODGING_SWITCH_PENALTY = {"reuse": 300.0, "cheap": 30.0, "auto": 120.0}
# 住宿占日预算的比例上限：超过则没有钱吃饭和买门票
LODGING_BUDGET_RATIO = 0.6
# 有住宿的天，白天预算里额外预留的交通费（元）
TRAVEL_RESERVE = 50.0
# 相邻日复用同一酒店的容忍距离：超过说明换酒店更顺路
LODGING_REUSE_M = 4000.0
# 目标函数权重（收益 p_i 已归一化到 0~1）：
#   f = Σp_i − λ·Σ交通分钟 − μ·Σ花费(元) + ν·时间利用率
# 默认值由 S5-9 网格搜索 + 配对检验确定：λ=0.02（50 分钟交通 ≈ 1 个满分点），
# μ/ν 与调优前一致（无统计显著差异，保持原值）。调参见 scripts/tune_weights.py。
# 权重放在 PlanParams 上（而非模块常量），便于离线实验逐组切换、不影响在线默认值。
DEFAULT_TRAVEL_PENALTY = 0.02
DEFAULT_COST_PENALTY = 0.002
DEFAULT_UTIL_WEIGHT = 1.5
# 餐饮时段：午餐 11:00-14:00、晚餐 17:00-20:30；不在时段内的餐饮点顺延或跳过
MEAL_WINDOWS = ((11 * 60, 14 * 60), (17 * 60, 20 * 60 + 30))
# 夜宵属性明显的餐馆只能在晚餐时段安排，避免"上午十一点吃夜市"
NIGHT_MEAL_WORDS = ("夜市", "夜宵", "酒吧", "烧烤", "大排档", "串串")
# 最早入住时间：避免下午三点就回酒店，行程显得"一天只玩半天"
LODGING_EARLIEST = 17 * 60 + 30
# 候选池的类别下限（每天所需数量）：召回 Top-N 容易全是景点，行程必须保证有饭吃
MIN_POOL_PER_DAY = {"餐饮服务": 2, "风景名胜": 2}
# 餐饮单顿不超过日预算的比例，避免补充候选时引入明显超预算的餐厅
MEAL_BUDGET_RATIO = 0.4


@dataclass
class PlanParams:
    start_lng: float
    start_lat: float
    days: int
    nights: int | None = None
    pace: str = "moderate"
    budget_level: str = "medium"
    budget_amount: float | None = None      # 总预算
    daily_budget: float | None = None       # 日预算，优先级最高
    interests: dict[str, float] = field(default_factory=dict)
    companion: str = "solo"
    preferred_tags: list[str] = field(default_factory=list)
    avoid_tags: list[str] = field(default_factory=list)
    strict_tag_filter: bool = False
    # 目标函数权重：交通惩罚 λ / 花费惩罚 μ / 利用率奖励 ν
    travel_penalty_per_min: float = DEFAULT_TRAVEL_PENALTY
    cost_penalty_per_yuan: float = DEFAULT_COST_PENALTY
    util_weight: float = DEFAULT_UTIL_WEIGHT
    start_date: date | None = None
    day_start: int | None = None            # 自定义时间窗（分钟），优先于 pace
    day_end: int | None = None
    max_pois: int | None = None
    lodging_preference: str = "auto"        # reuse=少搬行李 / cheap=价格优先 / auto=折中
    must_visit_ids: list[int] = field(default_factory=list)  # 用户指定的必去点位
    # 按天指定的必去点：下标 0 = 第 1 天，每天最多 3 个
    must_visit_by_day: list[list[int]] = field(default_factory=list)
    # 按晚指定的酒店：下标 0 = 第 1 晚，None 表示该晚交给算法自动选择
    lodging_poi_ids: list[int | None] = field(default_factory=list)
    lodging_poi_id: int | None = None       # 旧版单酒店参数（等价于每晚都固定这一家）
    pool: int = 80
    lodging_pool: int = 16
    seed: int = 42

    def resolved_nights(self) -> int:
        if self.nights is not None:
            return max(0, min(int(self.nights), self.days))
        return max(0, self.days - 1)

    def resolved_lodging_ids(self) -> list[int | None]:
        """归一化为长度 = 晚数的列表；空位为 None（自动选择）。"""
        nights = self.resolved_nights()
        if self.lodging_poi_ids:
            vals = list(self.lodging_poi_ids[:nights])
            vals += [None] * (nights - len(vals))
            return [int(v) if v else None for v in vals]
        if self.lodging_poi_id:
            return [int(self.lodging_poi_id)] * nights
        return [None] * nights

    def resolved_must_visit(self) -> tuple[list[int], dict[int, int]]:
        """合并必去点并解析按天锁定：返回 (全部必去点, poi_id → 天序号 1-based)。

        同一个点重复出现在多天时只按第一次归天；每天最多取前 3 个。
        """
        day_map: dict[int, int] = {}
        for day, ids in enumerate(self.must_visit_by_day[: self.days], start=1):
            for raw in (ids or [])[:3]:
                pid = int(raw)
                if pid > 0 and pid not in day_map:
                    day_map[pid] = day
        merged = list(dict.fromkeys(
            [int(x) for x in self.must_visit_ids] + list(day_map)))
        return merged, day_map

    def resolved_window(self) -> tuple[int, int]:
        """时间窗优先级：自定义 day_start/day_end > pace 动态 > 默认 09:00-21:00。"""
        start = int(self.day_start) if self.day_start is not None else DAY_START_MIN
        if self.day_end is not None:
            end = int(self.day_end)
        else:
            end = start + PACE_DAY_MINUTES.get(self.pace, 720)
        if end <= start:
            # 反向或等长输入：整体回退到默认时段，由 Planner 在 summary 里提示
            start = DAY_START_MIN
            end = start + PACE_DAY_MINUTES.get(self.pace, 720)
        return start, end

    def resolved_max_pois(self) -> int:
        if self.max_pois is not None and self.max_pois > 0:
            return int(self.max_pois)
        return PACE_MAX_POIS.get(self.pace, 5)

    def resolved_daily_budget(self) -> float:
        """日预算优先级：日预算 > 总预算均摊 > 档位日预算（与 S4-8 口径一致）。"""
        if self.daily_budget and self.daily_budget > 0:
            return float(self.daily_budget)
        if self.budget_amount and self.budget_amount > 0:
            return float(self.budget_amount) / max(1, self.days)
        return float(DAILY_BUDGET.get(self.budget_level) or 600.0)


@dataclass
class Stop:
    """规划用的候选点。pos 是它在 store 数组中的行号，用于取营业时段。"""

    poi_id: int
    name: str
    category_l1: str
    category_l3: str
    lng: float
    lat: float
    stay: int
    cost: float
    score: float
    pos: int = -1
    category_l2: str = ""
    item_type: str = "visit"
    rating: float | None = None
    must_visit: bool = False


@dataclass
class DayPlan:
    day_index: int
    weekday: int
    items: list[dict] = field(default_factory=list)
    travel_minutes: int = 0
    distance_m: int = 0
    cost: float = 0.0
    score: float = 0.0
    lodging: Stop | None = None

    @property
    def end_point(self) -> tuple[int, float, float] | None:
        """当天最后一个游玩点（住宿不算），用于就近选酒店。"""
        play = [x for x in self.items if x["item_type"] != "lodging"]
        if not play:
            return None
        last = play[-1]
        return last["poi_id"], last["lng"], last["lat"]


def _hhmm(minutes: int) -> str:
    minutes = int(minutes) % (24 * 60)
    return f"{minutes // 60:02d}:{minutes % 60:02d}"


def _to_min(hhmm: str) -> int:
    h, m = hhmm.split(":")
    return int(h) * 60 + int(m)


def _meal_start(arrive: int, night_only: bool = False) -> int | None:
    """餐饮只能落在午餐/晚餐时段：已在窗口内直接返回，早到等到开窗，过点返回 None。

    night_only 为真时（夜市/烧烤/酒吧）只允许晚餐窗口。
    """
    windows = MEAL_WINDOWS[1:] if night_only else MEAL_WINDOWS
    for lo, hi in windows:
        if lo <= arrive <= hi:
            return arrive
    for lo, _ in windows:
        if arrive < lo:
            return lo
    return None


def _stop_type(category_l1: str) -> str:
    return "meal" if category_l1 == "餐饮服务" else "visit"


def _day_hours(store: FeatureStore, stop: Stop, weekday: int) -> tuple[int, int, bool]:
    """取某天该 POI 的营业时段（分钟）。跨天营业视为延长到 24 点，住宿 24 小时。"""
    if stop.item_type == "lodging":
        return 0, 24 * 60, True
    if stop.pos < 0:
        return 8 * 60, 22 * 60, False
    open_min = int(store.hours_open[weekday][stop.pos])
    close_min = int(store.hours_close[weekday][stop.pos])
    real = bool(store.hours_real[weekday][stop.pos])
    if close_min <= open_min:
        close_min += 24 * 60
    return open_min, min(close_min, 24 * 60), real


class Planner:
    def __init__(self, store: FeatureStore, params: PlanParams) -> None:
        if params.days < 1:
            raise ValueError("days 必须 >= 1")
        self.store = store
        self.p = params
        self.estimator = TravelEstimator()
        self.day_start, self.day_end = params.resolved_window()
        # 自定义时间窗反向/等长时已回退到 pace 默认，需要向调用方说明
        self._window_fallback = (
            params.day_end is not None
            and params.day_end <= (params.day_start if params.day_start is not None
                                   else DAY_START_MIN))
        self.daily_budget = params.resolved_daily_budget()
        self.max_pois = params.resolved_max_pois()
        self.nights = params.resolved_nights()
        self.start_date = params.start_date or date.today()
        # 按晚指定的酒店（None = 自动）；归一化后长度等于晚数
        self._fixed_ids: list[int | None] = params.resolved_lodging_ids()
        self._fixed_hotels: list[Stop | None] = []
        # 指定酒店无效时的提示（不阻断，回退到自动选择）
        self._lodging_notices: list[str] = []
        # 住宿 DP 的"末点→酒店"交通费缓存：键 (末点 poi_id, 经度, 纬度, 酒店 poi_id)
        self._move_cache: dict[tuple[int, float, float, int], float] = {}
        # 用户指定的必去点（Stop 引用），用于排完后的跨天补救
        self._must_stops: list[Stop] = []
        # 必去点全集与按天锁定关系（天序号 1-based）
        self._must_ids, self._must_day = params.resolved_must_visit()

    def _pace_stay(self, minutes: int) -> int:
        """按节奏缩放停留时长（TD-44）：轻松 ×1.2、紧凑 ×0.8。"""
        return int(round(minutes * PACE_STAY_FACTOR.get(self.p.pace, 1.0)))

    # ------------------------------------------------------------------
    # 候选池
    # ------------------------------------------------------------------
    def build_pool(self) -> list[Stop]:
        profile = {
            "pace": self.p.pace,
            "budget_level": self.p.budget_level,
            "companion": self.p.companion,
            # recall 的 budget_amount 是"日预算"口径，这里传已解析的日预算（TD-33 临时覆盖）
            "budget_amount": self.daily_budget,
        }
        # 行程需要足够的同类点，关闭 MMR 多样性，只取相关性排序
        res = recall(self.store, self.p.start_lng, self.p.start_lat, limit=self.p.pool,
                     interests=self.p.interests, profile=profile, max_stay=0,
                     mmr_lambda=1.0, diversity_ratio=1.0,
                     preferred_tags=self.p.preferred_tags,
                     avoid_tags=self.p.avoid_tags,
                     strict_tag_filter=self.p.strict_tag_filter)
        id2pos = {int(v): i for i, v in enumerate(self.store.poi["id"].to_numpy())}
        l2 = self.store.poi["category_l2"].fillna("").to_numpy()
        l3 = self.store.poi["category_l3"].fillna("").to_numpy()
        pool = []
        for c in res["candidates"]:
            pid = int(c["poi_id"])
            pos = id2pos.get(pid, -1)
            pool.append(Stop(
                poi_id=pid, name=c["name"], category_l1=c["category_l1"] or "",
                category_l3=str(l3[pos]) if pos >= 0 else "",
                category_l2=str(l2[pos]) if pos >= 0 else "",
                lng=float(c["lng"]), lat=float(c["lat"]),
                stay=self._pace_stay(int(c["stay_minutes"])), cost=float(c["cost_estimate"]),
                score=float(c["score"]) * (
                    LOW_VALUE_FACTOR if pos >= 0 and str(l3[pos]) in LOW_VALUE_L3 else 1.0),
                pos=pos, rating=c["rating"],
                item_type=_stop_type(c["category_l1"] or ""),
            ))
        return self._inject_must_visit(self._dedup_group(self._supplement(pool)))

    def _inject_must_visit(self, pool: list[Stop]) -> list[Stop]:
        """把用户指定的必去点强制加入候选（即使不在召回 Top-N），并打上标记。

        必去点是硬约束：规划时优先排、ALNS 破坏时不被移除、失败时在 summary 报告。
        """
        ids = [int(x) for x in self._must_ids]
        if not ids:
            return pool
        by_id = {s.poi_id: s for s in pool}
        poi = self.store.poi
        id2pos = {int(v): i for i, v in enumerate(poi["id"].to_numpy())}
        l2 = poi["category_l2"].fillna("").to_numpy()
        l3 = poi["category_l3"].fillna("").to_numpy()
        for pid in ids:
            if pid in by_id:
                by_id[pid].must_visit = True
                self._must_stops.append(by_id[pid])
                continue
            pos = id2pos.get(pid)
            if pos is None:
                continue
            l1 = str(poi["category_l1"].iloc[pos])
            if l1 in ("nan", "None"):
                l1 = ""
            rating = float(poi["rating_filled"].iloc[pos])
            stop = Stop(
                poi_id=pid, name=poi["name"].iloc[pos], category_l1=l1,
                category_l2=str(l2[pos]), category_l3=str(l3[pos]),
                lng=float(poi["lng"].iloc[pos]), lat=float(poi["lat"].iloc[pos]),
                stay=self._pace_stay(int(self.store.stay_estimate[pos])),
                cost=float(self.store.cost_estimate[pos]),
                # 非召回池的必去点没有综合分，用评分/5 作为收益，避免拍一个固定值
                score=min(1.0, rating / 5.0),
                pos=pos, rating=rating,
                item_type=_stop_type(l1), must_visit=True,
            )
            pool.append(stop)
            self._must_stops.append(stop)
        return pool

    def _dedup_group(self, pool: list[Stop]) -> list[Stop]:
        """同一景区（group_key 相同，如断桥残雪/苏堤同属西湖）只留综合分最高的一个。"""
        gk = self.store.poi["group_key"].fillna("").to_numpy()
        best: dict[str, Stop] = {}
        out: list[Stop] = []
        for s in pool:
            key = str(gk[s.pos]) if 0 <= s.pos < len(gk) else ""
            if not key or s.item_type == "lodging":
                out.append(s)
                continue
            cur = best.get(key)
            if cur is None:
                best[key] = s
                out.append(s)
            elif s.score > cur.score:
                out[out.index(cur)] = s
                best[key] = s
        return out

    def _supplement(self, pool: list[Stop]) -> list[Stop]:
        """按类别下限补齐候选：召回 Top-N 常被高分景点占满，行程必须保证每天有饭吃。"""
        from collections import Counter

        have = Counter(s.category_l1 for s in pool)
        seen = {s.poi_id for s in pool}
        poi = self.store.poi
        l1 = poi["category_l1"].fillna("").to_numpy()
        l2 = poi["category_l2"].fillna("").to_numpy()
        l3 = poi["category_l3"].fillna("").to_numpy()
        rating = poi["rating_filled"].to_numpy()
        ids = poi["id"].to_numpy()
        dist = haversine_m(self.p.start_lng, self.p.start_lat,
                           poi["lng"].to_numpy(), poi["lat"].to_numpy())
        for cat, per_day in MIN_POOL_PER_DAY.items():
            need = per_day * self.p.days + 2 - have.get(cat, 0)
            if need <= 0:
                continue
            mask = (l1 == cat) & self.store.tourism_mask
            pick = [
                i for i in np.where(mask)[0]
                if int(ids[i]) not in seen
                and (cat != "餐饮服务"
                     or float(self.store.cost_estimate[i]) <= self.daily_budget * MEAL_BUDGET_RATIO)
            ]
            pick.sort(key=lambda i: float(dist[i]) / 1000.0 - float(rating[i]) * 1.2)
            for i in pick[:need]:
                pid = int(ids[i])
                pos = int(np.where(ids == pid)[0][0])
                pool.append(Stop(
                    poi_id=pid, name=poi["name"].iloc[pos], category_l1=cat,
                    category_l3=str(l3[pos]), category_l2=str(l2[pos]),
                    lng=float(poi["lng"].iloc[pos]),
                    lat=float(poi["lat"].iloc[pos]),
                    stay=self._pace_stay(int(self.store.stay_estimate[pos])),
                    cost=float(self.store.cost_estimate[pos]),
                    # 补充点给中低分，避免挤掉召回高分点主导排序
                    score=0.30 * float(rating[pos]) / 5.0, pos=pos, rating=float(rating[pos]),
                    item_type=_stop_type(cat),
                ))
                seen.add(pid)
        return pool

    def lodging_pool(self) -> list[Stop]:
        """住宿候选：可规划 + 落在预算档位价格区间内的住宿。

        先按档位区间（low 100-240 / medium 200-380 / high 380-900）与日预算上限过滤；
        区间内不足 4 家时放宽到"日预算内"，避免某档无解。
        同区间内按价位分桶，保证便宜/中档都有代表，DP 才有可比选项。
        """
        poi = self.store.poi
        l1 = poi["category_l1"].fillna("").to_numpy()
        keep = (l1 == "住宿服务") & self.store.tourism_mask
        idx = np.where(keep)[0]

        dist = haversine_m(self.p.start_lng, self.p.start_lat,
                           poi["lng"].to_numpy()[idx], poi["lat"].to_numpy()[idx])
        cost = self.store.cost_estimate[idx]
        rating = poi["rating_filled"].to_numpy()[idx]
        lo, hi = LODGING_TIER_RANGE.get(self.p.budget_level, (0.0, 1e9))
        hi = min(hi, self.daily_budget * LODGING_BUDGET_RATIO)
        affordable = (cost >= lo) & (cost <= hi)
        if affordable.sum() < 4:
            affordable = cost <= max(hi, self.daily_budget * LODGING_BUDGET_RATIO)
        if affordable.sum() < 4:
            affordable = np.ones(len(idx), dtype=bool)
        l2 = poi["category_l2"].fillna("").to_numpy()
        l3 = poi["category_l3"].fillna("").to_numpy()

        def score(k: int) -> float:
            # 距离为主，评分次之；档位已由价格区间保证，不再额外惩罚
            return float(dist[k]) / 1000.0 - float(rating[k]) * 0.4

        # 按价位分桶：每档至少保留 4 家最近的
        by_price: dict[float, list[int]] = {}
        for k in range(len(idx)):
            if affordable[k]:
                by_price.setdefault(round(float(cost[k]), 1), []).append(k)
        chosen: list[int] = []
        for price in sorted(by_price):
            chosen.extend(sorted(by_price[price], key=lambda k: float(dist[k]))[:4])
        picked = set(chosen)
        rest = sorted((k for k in range(len(idx)) if affordable[k] and k not in picked),
                      key=score)
        chosen.extend(rest[: max(0, self.p.lodging_pool - len(chosen))])
        order = chosen[: self.p.lodging_pool]
        l3 = poi["category_l3"].fillna("").to_numpy()
        pool = [Stop(
            poi_id=int(poi["id"].iloc[idx[k]]), name=poi["name"].iloc[idx[k]],
            category_l1="住宿服务", category_l3=str(l3[idx[k]]),
            category_l2=str(l2[idx[k]]),
            lng=float(poi["lng"].iloc[idx[k]]), lat=float(poi["lat"].iloc[idx[k]]),
            stay=0, cost=float(cost[k]), score=float(rating[k]),
            pos=int(idx[k]), item_type="lodging", rating=float(rating[k]),
        ) for k in order]

        # 用户按晚指定的酒店：即使超出价格档位也加入候选池，并在对应晚锁定
        self._fixed_hotels = [None] * self.nights
        if not self.nights:
            return pool
        poi_ids = poi["id"].to_numpy()
        id2pos = {int(pid): i for i, pid in enumerate(poi_ids)}
        by_id = {s.poi_id: s for s in pool}
        for night, pid in enumerate(self._fixed_ids):
            if not pid:
                continue
            hotel = by_id.get(pid)
            if hotel is None:
                pos = id2pos.get(pid)
                if pos is not None and str(l1[pos]) == "住宿服务":
                    hotel = Stop(
                        poi_id=pid, name=str(poi["name"].iloc[pos]),
                        category_l1="住宿服务",
                        category_l2=str(poi["category_l2"].fillna("").iloc[pos]),
                        category_l3=str(poi["category_l3"].fillna("").iloc[pos]),
                        lng=float(poi["lng"].iloc[pos]), lat=float(poi["lat"].iloc[pos]),
                        stay=0, cost=float(self.store.cost_estimate[pos]),
                        score=float(poi["rating_filled"].iloc[pos]),
                        pos=pos, item_type="lodging",
                        rating=float(poi["rating_filled"].iloc[pos]),
                    )
                    pool.append(hotel)
                    by_id[pid] = hotel
            if hotel is None:
                self._lodging_notices.append(
                    f"第{night + 1}晚指定酒店 {pid} 不存在或不是可规划住宿，已改为自动选择")
            else:
                self._fixed_hotels[night] = hotel
        return pool

    # ------------------------------------------------------------------
    # 单日排程
    # ------------------------------------------------------------------
    def _leg(self, a_id: int, a_lng: float, a_lat: float,
             b: Stop) -> tuple[int, int, float, str]:
        straight = float(haversine_m(a_lng, a_lat, b.lng, b.lat))
        mode = pick_mode(straight)
        leg = self.estimator.leg(a_id, a_lng, a_lat, b.poi_id, b.lng, b.lat, mode)
        return leg.minutes, leg.distance_m, leg.cost, leg.mode

    def _schedule(self, seq: list[Stop], weekday: int,
                  start_point: tuple[int, float, float],
                  budget_cap: float | None = None) -> DayPlan | None:
        """按给定顺序推演一整天的可行性；任一点不满足时间窗/预算则返回 None。"""
        cap = self.daily_budget if budget_cap is None else budget_cap
        cur_id, cur_lng, cur_lat = start_point
        cur_min = self.day_start
        plan = DayPlan(day_index=0, weekday=weekday)
        meal_slots: set[str] = set()
        for i, s in enumerate(seq, start=1):
            minutes, dist_m, cost, mode = self._leg(cur_id, cur_lng, cur_lat, s)
            arrive = cur_min + minutes
            open_min, close_min, real = _day_hours(self.store, s, weekday)
            visit = max(arrive, open_min)
            if s.category_l1 == "餐饮服务":
                # 餐饮只在午/晚餐时段，且一天各最多一次；过点或重复则当天不排
                night_only = any(w in s.name for w in NIGHT_MEAL_WORDS)
                meal = _meal_start(arrive, night_only)
                if meal is None:
                    return None
                slot = "lunch" if meal < MEAL_WINDOWS[1][0] else "dinner"
                if slot in meal_slots:
                    return None
                lo, hi = MEAL_WINDOWS[0] if slot == "lunch" else MEAL_WINDOWS[1]
                visit = max(meal, open_min)
                # 开门时间可能把饭点推到时段之外（例如 15:00 才营业的餐厅），当天放弃该点
                if not lo <= visit <= hi:
                    return None
                meal_slots.add(slot)
            if visit - arrive > (MAX_WAIT_DINNER_MIN if s.item_type == "meal"
                                 else MAX_WAIT_MIN):
                return None
            leave = visit + s.stay
            if leave > min(close_min, self.day_end):
                return None
            if plan.cost + s.cost + cost > cap:
                return None
            plan.items.append({
                "poi_id": s.poi_id, "name": s.name, "category_l1": s.category_l1,
                "category_l2": s.category_l2, "category_l3": s.category_l3,
                "item_type": s.item_type,
                "seq": i, "from_poi_id": cur_id,
                "arrive_time": _hhmm(visit), "leave_time": _hhmm(leave),
                "stay_minutes": s.stay, "travel_minutes": minutes,
                "travel_distance_m": dist_m, "travel_cost": cost, "travel_mode": mode,
                "cost_estimate": s.cost, "score": s.score,
                "hours_source": "real" if real else "default",
                "lng": s.lng, "lat": s.lat,
                # 必去点标记：前端打标签，Java 落库时映射为 itinerary_item.locked（整体重算时保留）
                "must_visit": s.must_visit,
            })
            plan.travel_minutes += minutes
            plan.distance_m += dist_m
            plan.cost += s.cost + cost
            plan.score += s.score
            cur_id, cur_lng, cur_lat = s.poi_id, s.lng, s.lat
            cur_min = leave
        return plan

    def _best_insertion(self, seq: list[Stop], s: Stop, weekday: int,
                        start_point: tuple[int, float, float],
                        base: DayPlan | None,
                        budget_cap: float | None = None) -> tuple[DayPlan, list[Stop]] | None:
        """把 s 插到当天序列的任意位置，选新增交通时间最小的可行位置。"""
        best = None
        for pos in range(len(seq) + 1):
            cand_seq = seq[:pos] + [s] + seq[pos:]
            cand = self._schedule(cand_seq, weekday, start_point, budget_cap)
            if cand is None:
                continue
            delta = cand.travel_minutes - (base.travel_minutes if base else 0)
            if best is None or delta < best[0]:
                best = (delta, cand, cand_seq)
        if best is None:
            return None
        return best[1], best[2]

    # ------------------------------------------------------------------
    # 初始解
    # ------------------------------------------------------------------
    def _balance_meals(self, buckets: list[list[Stop]]) -> None:
        """按簇补餐饮：聚类后某些天可能一个餐馆都没有，从全城餐饮里取离簇心最近的。

        召回池的餐饮集中在起点附近，不分簇会全落到同一天。
        """
        poi = self.store.poi
        l1 = poi["category_l1"].fillna("").to_numpy()
        l3 = poi["category_l3"].fillna("").to_numpy()
        rating = poi["rating_filled"].to_numpy()
        ids = poi["id"].to_numpy()
        lngs = poi["lng"].to_numpy()
        lats = poi["lat"].to_numpy()
        cap = self.daily_budget * MEAL_BUDGET_RATIO
        food = np.where(
            (l1 == "餐饮服务") & self.store.tourism_mask
            & (self.store.cost_estimate <= cap)
        )[0]
        if food.size == 0:
            return
        for bucket in buckets:
            have = sum(1 for s in bucket if s.item_type == "meal")
            # 补到 4 个：午餐 + 晚餐各留备选，避免某天只够排一顿
            if have >= 4 or not bucket:
                continue
            clng = float(np.mean([s.lng for s in bucket]))
            clat = float(np.mean([s.lat for s in bucket]))
            dist = haversine_m(clng, clat, lngs[food], lats[food])
            seen = {s.poi_id for s in bucket}
            added = 0
            for k in np.argsort(dist):
                i = int(food[k])
                pid = int(ids[i])
                if pid in seen:
                    continue
                bucket.append(Stop(
                    poi_id=pid, name=poi["name"].iloc[i], category_l1="餐饮服务",
                    category_l3=str(l3[i]), lng=float(lngs[i]), lat=float(lats[i]),
                    stay=self._pace_stay(int(self.store.stay_estimate[i])),
                    cost=float(self.store.cost_estimate[i]),
                    score=0.30 * float(rating[i]) / 5.0, pos=i,
                    item_type="meal", rating=float(rating[i]),
                ))
                seen.add(pid)
                added += 1
                if have + added >= 4:
                    break

    def _split_days(self, pool: list[Stop]) -> list[list[Stop]]:
        """按经纬度把候选分成 days 簇；候选不足时按经度均分。"""
        days = self.p.days
        if len(pool) < days * 2:
            ordered = sorted(pool, key=lambda s: s.lng)
            size = max(1, math.ceil(len(ordered) / days))
            return self._pin_must_days(
                [ordered[i * size:(i + 1) * size] for i in range(days)])

        from scipy.cluster.vq import kmeans2
        xy = np.array([[s.lng, s.lat] for s in pool], dtype=np.float64)
        # 经度权重放大，避免杭州市域南北窄导致聚类只按纬度切
        xy[:, 0] *= math.cos(math.radians(float(xy[:, 1].mean())))
        try:
            _, labels = kmeans2(xy, days, minit="++", seed=self.p.seed)
        except Exception:
            ordered = sorted(pool, key=lambda s: s.lng)
            size = max(1, math.ceil(len(ordered) / days))
            return self._pin_must_days(
                [ordered[i * size:(i + 1) * size] for i in range(days)])
        buckets: list[list[Stop]] = [[] for _ in range(days)]
        for s, lab in zip(pool, labels):
            buckets[int(lab)].append(s)
        # 空簇用最大簇的后半段补齐，保证每天都有点可排
        for i in range(days):
            if buckets[i]:
                continue
            bi = max(range(days), key=lambda k: len(buckets[k]))
            half = len(buckets[bi]) // 2
            buckets[i], buckets[bi] = buckets[bi][half:], buckets[bi][:half]
        return self._pin_must_days(buckets)

    def _pin_must_days(self, buckets: list[list[Stop]]) -> list[list[Stop]]:
        """按天指定的必去点强制归入对应天，避免聚类把它们分到别的天。"""
        if not self._must_day:
            return buckets
        pinned = {s.poi_id: s for bucket in buckets for s in bucket
                  if s.poi_id in self._must_day}
        for bucket in buckets:
            bucket[:] = [s for s in bucket if s.poi_id not in self._must_day]
        for pid, day in self._must_day.items():
            stop = pinned.get(pid)
            if stop is not None and 1 <= day <= len(buckets):
                buckets[day - 1].append(stop)
        return buckets

    def _plan_day(self, stops: list[Stop], weekday: int,
                  start_point: tuple[int, float, float],
                  budget_cap: float | None = None) -> tuple[DayPlan, list[Stop]]:
        """先排景点（受 max_pois 约束），再插餐饮（午/晚各最多 1 个）。

        max_pois 只统计游玩点：吃饭是刚需，不该占用"今天玩几个"的名额。
        budget_cap 由调用方传入：当晚要住宿时先扣掉最低房价，避免玩到没钱住。
        """
        must = sorted((s for s in stops if s.must_visit), key=lambda x: -x.score)
        visits = sorted((s for s in stops if not s.must_visit and s.category_l1 != "餐饮服务"),
                        key=lambda x: -x.score)
        meals = sorted((s for s in stops if s.category_l1 == "餐饮服务"),
                       key=lambda x: -x.score)[:2]
        seq: list[Stop] = []
        plan = self._schedule(seq, weekday, start_point, budget_cap)
        l3_count: dict[str, int] = {}

        def add(stop: Stop) -> bool:
            nonlocal plan
            got = self._best_insertion(seq, stop, weekday, start_point, plan, budget_cap)
            if got is None:
                return False
            plan, new_seq = got
            seq[:] = new_seq
            cap = DAY_L3_CAP.get(stop.category_l3)
            if cap is not None:
                l3_count[stop.category_l3] = l3_count.get(stop.category_l3, 0) + 1
            return True

        # 顺序：必去点（硬约束，不占 max_pois 名额）→ 上午保底 → 午餐 → 其余景点 → 晚餐
        for s in must:
            add(s)
        morning = 0
        if not any(x.item_type != "meal" for x in seq) and visits and add(visits[0]):
            morning = 1
        for m in meals:
            if add(m):
                break
        for s in visits[morning:]:
            if sum(1 for x in seq if x.item_type != "meal") >= self.max_pois:
                break
            cap = DAY_L3_CAP.get(s.category_l3)
            if cap is not None and l3_count.get(s.category_l3, 0) >= cap:
                continue
            add(s)
        for m in meals:
            if m in seq:
                continue
            if add(m):
                break
        return plan, seq

    # ------------------------------------------------------------------
    # 住宿锚点（TD-34）
    # ------------------------------------------------------------------
    def _pick_lodging(self, end_point: tuple[int, float, float],
                      pool: list[Stop], used: set[int],
                      remaining: float) -> Stop | None:
        """就近 + 高分优先，且住宿费不能把当天预算顶穿；都不符合时退最便宜一家。"""
        if not pool:
            return None
        _, lng, lat = end_point
        ranked = sorted(
            pool,
            key=lambda s: float(haversine_m(lng, lat, s.lng, s.lat)) / 1000.0
            - float(s.rating or 4.0) * 0.6,
        )
        for s in ranked:
            if s.poi_id not in used and s.cost <= remaining:
                return s
        for s in ranked:
            if s.poi_id not in used:
                return s
        return ranked[0] if ranked else None

    def _lodging_for_day(self, day: DayPlan, prev: Stop | None,
                         pool: list[Stop], used: set[int]) -> Stop | None:
        """当晚住宿：沿用前一晚（顺路）> 就近 + 预算内 > 最便宜。"""
        end = day.end_point or (0, self.p.start_lng, self.p.start_lat)
        if prev is not None:
            gap = float(haversine_m(end[1], end[2], prev.lng, prev.lat))
            if gap <= LODGING_REUSE_M:
                return prev
        remaining = max(0.0, self.daily_budget - day.cost)
        return self._pick_lodging(end, pool, used, remaining)

    def _lodging_item(self, day: DayPlan, hotel: Stop, seq: int) -> dict:
        end_id, lng, lat = day.end_point or (0, self.p.start_lng, self.p.start_lat)
        minutes, dist_m, cost, mode = self._leg(end_id, lng, lat, hotel)
        # 到店时间 = 当天最后一个游玩点的离开时间 + 交通，且不早于 17:30
        arrive = self.day_start
        if day.items:
            arrive = _to_min(day.items[-1]["leave_time"]) + minutes
        arrive = max(arrive, LODGING_EARLIEST)
        return {
            "poi_id": hotel.poi_id, "name": hotel.name, "category_l1": "住宿服务",
            "category_l2": hotel.category_l2, "category_l3": hotel.category_l3,
            "item_type": "lodging",
            "seq": seq, "from_poi_id": end_id,
            "arrive_time": _hhmm(arrive), "leave_time": _hhmm(arrive),
            "stay_minutes": 0, "travel_minutes": minutes,
            "travel_distance_m": dist_m, "travel_cost": cost, "travel_mode": mode,
            "cost_estimate": hotel.cost, "score": hotel.score,
            "hours_source": "real", "lng": hotel.lng, "lat": hotel.lat,
        }

    # ------------------------------------------------------------------
    def _select_lodging_dp(self, end_points: list[tuple[int, float, float]],
                           nights: int, pool: list[Stop],
                           fixed: list[Stop | None] | None = None) -> tuple[list[Stop | None], float]:
        """每晚选一家酒店：最小化 房价 + 到店交通费 + 换店惩罚（TD-48）。

        某晚被用户指定时，该晚的候选只剩这一家；未指定仍由 DP 选择。
        返回 (每晚酒店, 总代价)。总代价包含虚拟的换店惩罚，用于 ALNS 目标函数，
        不等于真实花费。
        """
        if nights <= 0 or not pool:
            return [], 0.0
        nights = min(nights, len(end_points))
        if nights <= 0:
            return [], 0.0
        pref = self.p.lodging_preference
        if pref not in LODGING_SWITCH_PENALTY:
            pref = "auto"
        penalty = LODGING_SWITCH_PENALTY[pref]
        n = len(pool)
        inf = float("inf")
        index = {s.poi_id: h for h, s in enumerate(pool)}

        allowed: list[list[int]] = []
        for d in range(nights):
            hotel = fixed[d] if fixed and d < len(fixed) else None
            forced = index.get(hotel.poi_id) if hotel else None
            allowed.append([forced] if forced is not None else list(range(n)))

        def move_fee(point: tuple[int, float, float], hotel: Stop) -> float:
            # 键含坐标：虚拟起点 poi_id=0 会被多处复用，只用 id 会撞键
            key = (point[0], round(point[1], 4), round(point[2], 4), hotel.poi_id)
            cached = self._move_cache.get(key)
            if cached is not None:
                return cached
            _, lng, lat = point
            straight = float(haversine_m(lng, lat, hotel.lng, hotel.lat))
            fee = estimate_leg(lng, lat, hotel.lng, hotel.lat, pick_mode(straight)).cost
            self._move_cache[key] = fee
            return fee

        prev = [inf] * n
        paths: list[list[int] | None] = [None] * n
        for h in allowed[0]:
            prev[h] = pool[h].cost + move_fee(end_points[0], pool[h])
            paths[h] = [h]
        for d in range(1, nights):
            fees = [move_fee(end_points[d], pool[h]) for h in range(n)]
            cur = [inf] * n
            cur_paths: list[list[int] | None] = [None] * n
            for h in allowed[d]:
                best_k, best_val = -1, inf
                for k in allowed[d - 1]:
                    if prev[k] == inf:
                        continue
                    val = prev[k] + (0.0 if k == h else penalty)
                    if val < best_val:
                        best_k, best_val = k, val
                if best_k < 0:
                    continue
                cur[h] = best_val + pool[h].cost + fees[h]
                cur_paths[h] = paths[best_k] + [h]
            prev, paths = cur, cur_paths
        valid = [h for h in allowed[nights - 1] if prev[h] < inf]
        if not valid:
            return [], 0.0
        best = min(valid, key=lambda h: prev[h])
        chosen_path = paths[best] or []
        return [pool[i] for i in chosen_path], prev[best]

    # ------------------------------------------------------------------
    def run(self) -> dict:
        pool = self.build_pool()
        lodging = self.lodging_pool()
        if not pool:
            return {"days": [], "summary": {"feasible": False, "reason": "候选池为空"}, "params": self._param_snapshot()}

        buckets = self._split_days(pool)
        self._balance_meals(buckets)
        # 住宿预算下限：指定酒店用其真实房价，自动晚先按候选池最低价预留
        fallback_lodging = min((s.cost for s in lodging), default=0.0)
        user_start = (0, self.p.start_lng, self.p.start_lat)

        # 交替收敛：排程得到每天末点 → DP 选酒店 → 以酒店为次日起点重排
        hotels: list[Stop | None] = []
        days: list[DayPlan] = []
        seqs: list[list[Stop]] = []
        for _ in range(3):
            days, seqs = self._plan_all(
                buckets, self._starts_from(hotels),
                self._lodging_costs(hotels, fallback_lodging))
            if self.nights <= 0:
                break
            ends = [(p.end_point or user_start) for p in days[: self.nights]]
            new_hotels, _ = self._select_lodging_dp(
                ends, self.nights, lodging, self._fixed_hotels)
            same = ([h.poi_id if h else -1 for h in new_hotels]
                    == [h.poi_id if h else -1 for h in hotels])
            hotels = new_hotels
            if same:
                break
        # 最终以所选酒店为次日起点再排一次，保证"次日从酒店出发"成立
        if self.nights > 0:
            days, seqs = self._plan_all(
                buckets, self._starts_from(hotels),
                self._lodging_costs(hotels, fallback_lodging))

        # 必去点跨天补救：聚类把它们分到某天但排不进时，尝试挪到其他天
        if self._must_stops:
            days = self._rescue_must_visit(
                days, seqs, self._starts_from(hotels),
                self._lodging_costs(hotels, fallback_lodging))

        for d, plan in enumerate(days):
            if d < len(hotels) and hotels[d] is not None:
                plan.lodging = hotels[d]

        for day in days:
            if day.lodging is not None:
                item = self._lodging_item(day, day.lodging, len(day.items) + 1)
                day.items.append(item)
                day.travel_minutes += item["travel_minutes"]
                day.distance_m += item["travel_distance_m"]
                day.cost += day.lodging.cost + item["travel_cost"]

        return self._output(days)

    def _starts_from(self, hotels: list[Stop | None]) -> list[tuple[int, float, float]]:
        user_start = (0, self.p.start_lng, self.p.start_lat)
        starts = [user_start]
        for d in range(1, self.p.days):
            hotel = hotels[d - 1] if d - 1 < len(hotels) else None
            starts.append((hotel.poi_id, hotel.lng, hotel.lat) if hotel else user_start)
        return starts

    def _plan_all(self, buckets: list[list[Stop]],
                  starts: list[tuple[int, float, float]],
                  lodging_costs: list[float]) -> tuple[list[DayPlan], list[list[Stop]]]:
        days: list[DayPlan] = []
        seqs: list[list[Stop]] = []
        for d in range(1, self.p.days + 1):
            day_date = self.start_date + timedelta(days=d - 1)
            weekday = day_date.isoweekday() - 1
            plan, seq = self._plan_day(buckets[d - 1], weekday, starts[d - 1],
                                       self._day_cap(d, lodging_costs))
            plan.day_index = d
            plan.weekday = weekday
            days.append(plan)
            seqs.append(seq)
        return days, seqs

    def _lodging_costs(self, hotels: list[Stop | None], fallback: float) -> list[float]:
        """每晚用于预留的住宿费：指定酒店 > 上轮选中酒店 > 候选池最低价。"""
        costs: list[float] = []
        for d in range(self.nights):
            hotel = self._fixed_hotels[d] if d < len(self._fixed_hotels) else None
            if hotel is None and d < len(hotels):
                hotel = hotels[d]
            costs.append(hotel.cost if hotel is not None else fallback)
        return costs

    def _day_cap(self, day_index: int, lodging_costs: list[float]) -> float:
        """当天白天可花的钱：有住宿的天先扣掉当晚住宿费 + 交通缓冲。"""
        if day_index <= self.nights and day_index - 1 < len(lodging_costs):
            cost = lodging_costs[day_index - 1]
            if cost > 0:
                return max(self.daily_budget * 0.4,
                           self.daily_budget - cost - TRAVEL_RESERVE)
        return self.daily_budget

    def _rescue_must_visit(self, days: list[DayPlan], seqs: list[list[Stop]],
                           starts: list[tuple[int, float, float]],
                           lodging_costs: list[float]) -> list[DayPlan]:
        """把未排入的必去点挪到其他天：逐天尝试插入，取收益增量最大的位置。

        聚类会把必去点分到某一天，若那天时间不够，之前只能报 unmet；
        这里允许跨天重试，仍失败才真正标记未满足。
        """
        for stop in self._must_stops:
            if stop.poi_id in self._must_day:
                # 用户锁定了当天，不允许跨天挪动；排不下就如实报告 unmet
                continue
            if any(x["poi_id"] == stop.poi_id for d in days for x in d.items):
                continue
            best = None
            for d in range(len(days)):
                got = self._best_insertion(seqs[d], stop, days[d].weekday,
                                           starts[d], days[d],
                                           self._day_cap(d + 1, lodging_costs))
                if got is None:
                    continue
                plan, new_seq = got
                delta = plan.score - days[d].score
                if best is None or delta > best[0]:
                    best = (delta, d, plan, new_seq)
            if best is None:
                continue
            _, d, plan, new_seq = best
            plan.day_index = d + 1
            plan.weekday = days[d].weekday
            days[d] = plan
            seqs[d] = new_seq
        return days

    def _param_snapshot(self) -> dict:
        return {
            "days": self.p.days,
            "nights": self.nights,
            "pace": self.p.pace,
            "budget_level": self.p.budget_level,
            "budget_amount": self.p.budget_amount,
            "daily_budget": round(self.daily_budget, 1),
            "companion": self.p.companion,
            "day_start": _hhmm(self.day_start),
            "day_end": _hhmm(self.day_end),
            "max_pois": self.max_pois,
            "lodging_preference": self.p.lodging_preference,
            "must_visit_ids": list(self._must_ids),
            "must_visit_by_day": [
                [pid for pid, day in self._must_day.items() if day == d]
                for d in range(1, self.p.days + 1)
            ],
            "lodging_poi_ids": list(self._fixed_ids),
            "lodging_poi_id": self.p.lodging_poi_id,
            "start_date": self.start_date.isoformat(),
        }

    def _output(self, days: list[DayPlan]) -> dict:
        total_travel = sum(d.travel_minutes for d in days)
        total_dist = sum(d.distance_m for d in days)
        total_cost = sum(d.cost for d in days)
        total_score = sum(d.score for d in days)
        total_stay = sum(int(x["stay_minutes"]) for d in days for x in d.items)
        window = self.day_end - self.day_start
        util = total_stay / (window * len(days)) if window > 0 and days else 0.0
        over_budget_days = [d.day_index for d in days if d.cost > self.daily_budget + 1e-6]
        placed = {int(x["poi_id"]) for d in days for x in d.items
                  if x["item_type"] != "lodging"}
        unmet = [int(pid) for pid in self._must_ids if int(pid) not in placed]
        # 指定酒店超预算不阻止使用（用户明确指定），但要在 summary 里说明
        notices: list[str] = []
        if self._window_fallback:
            notices.append("自定义时间窗结束早于开始，已回退为按节奏的默认时段")
        notices.extend(self._lodging_notices)
        # 指定酒店超预算不阻止使用（用户明确指定），但要在 summary 里说明
        for d in days:
            if d.lodging is None or d.day_index > self.nights:
                continue
            if not self._fixed_ids[d.day_index - 1]:
                continue
            if (d.day_index - 1 >= len(self._fixed_hotels)
                    or self._fixed_hotels[d.day_index - 1] is None):
                continue
            if d.lodging.cost > self.daily_budget:
                notices.append(
                    f"第{d.day_index}晚指定酒店 {d.lodging.cost:.0f} 元超出日预算 "
                    f"{self.daily_budget:.0f} 元")
        objective = (total_score
                     - self.p.travel_penalty_per_min * total_travel
                     - self.p.cost_penalty_per_yuan * total_cost
                     + self.p.util_weight * util)
        return {
            "days": [{
                "day_index": d.day_index,
                "date": (self.start_date + timedelta(days=d.day_index - 1)).isoformat(),
                "items": d.items,
                "travel_minutes": d.travel_minutes,
                "distance_m": d.distance_m,
                "cost": round(d.cost, 1),
                "score": round(d.score, 3),
                "lodging_poi_id": d.lodging.poi_id if d.lodging else None,
            } for d in days],
            "summary": {
                "feasible": not over_budget_days and not unmet and all(d.items for d in days),
                "days": len(days),
                "nights": self.nights,
                "total_pois": sum(1 for d in days for x in d.items if x["item_type"] != "lodging"),
                "total_travel_minutes": total_travel,
                "total_distance_m": total_dist,
                "total_cost": round(total_cost, 1),
                "total_score": round(total_score, 3),
                "time_utilization": round(util, 3),
                "objective": round(objective, 3),
                "over_budget_days": over_budget_days,
                "budget_per_day": round(self.daily_budget, 1),
                "must_visit_total": len(self.p.must_visit_ids),
                "unmet_must_visit": unmet,
                "lodging_notices": notices,
            },
            "params": self._param_snapshot(),
        }


def plan(store: FeatureStore, params: PlanParams) -> dict:
    """行程规划入口。store 需已 load（uvicorn 启动时加载）。"""
    if not store.ready():
        store.load()
    return Planner(store, params).run()
