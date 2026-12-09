"""POI 特征、标签、热度与营业时段的进程内缓存。

2.4 万条 POI，启动时全量加载约 1 秒；默认 10 分钟自动刷新，也可调用 /reload 手动刷新。
算法服务只读数据库，不写业务表。
"""

from __future__ import annotations

import threading
import time
import warnings
from datetime import datetime, timedelta

import numpy as np
import pandas as pd
import pymysql

from config import db_conf

REFRESH_SECONDS = 600

# pandas 对原生 pymysql 连接只给"未测试"提示，不影响结果
warnings.filterwarnings("ignore", message="pandas only supports SQLAlchemy connectable")

POI_SQL = """
SELECT id, name, category_l1, category_l2, category_l3, adname, address,
       lng, lat, rating, avg_cost, ticket_price, fee_type, plannable, group_key
FROM poi
WHERE status = 1
"""

TAG_SQL = "SELECT poi_id, tag FROM poi_tag"

HOURS_SQL = "SELECT poi_id, weekday, open_time, close_time, is_closed FROM poi_hours"

FAV_SQL = "SELECT poi_id, COUNT(*) AS cnt FROM user_favorite GROUP BY poi_id"

ACT_SQL = """
SELECT poi_id,
       SUM(CASE type
             WHEN 'pay_success' THEN 3
             WHEN 'refund' THEN -1
             ELSE 1
           END) AS cnt
FROM interaction
WHERE type IN ('click', 'favorite', 'plan_add', 'detail', 'detail_view', 'pay_success', 'refund')
  AND poi_id IS NOT NULL
GROUP BY poi_id
"""

# 45.9% 的 POI 没有营业时间，用类别默认时段兜底（分钟数）。
# 住宿按 24 小时，避免"晚上到店反而被判定关门"。
DEFAULT_HOURS = {
    "住宿服务": (0, 1440),
    "餐饮服务": (600, 1320),
    "风景名胜": (480, 1080),
    "科教文化服务": (540, 1020),
    "购物服务": (600, 1320),
}
DEFAULT_HOURS_FALLBACK = (480, 1320)

# 门票先验：高德不提供票价，ticket_price 全表为 NULL，这里只用于成本估算，不回填数据库。
# 键按 category_l3 前缀匹配，兼容 "水族馆|购物服务" 这类复合值。
TICKET_PRIOR = {
    "公园": 0, "城市广场": 0, "公园广场": 0,
    "纪念馆": 0, "教堂": 0, "回教寺": 0, "风景名胜": 0,
    "观景点": 0, "海滩": 0,
    "寺庙道观": 30, "旅游景点": 60,
    "动物园": 20, "植物园": 10, "水族馆": 130,
    "国家级景点": 60, "省级景点": 40,
}
TICKET_DEFAULT = 0

# 住宿每晚先验：真实 avg_cost 仅 0.2% 覆盖，按二级类别兜底、三级类别（星级/连锁/青旅）覆盖。
# 不按星级分档，三档住宿偏好（便宜/复用）在数学上没有区分空间。
LODGING_L2_PRIOR = {"旅馆招待所": 150, "住宿服务相关": 200, "宾馆酒店": 300}
LODGING_L3_PRIOR = {
    "五星级宾馆": 600, "四星级宾馆": 480, "三星级宾馆": 320,
    "经济型连锁酒店": 220, "青年旅舍": 120,
}
LODGING_DEFAULT = 200

# 餐饮缺失时的兜底人均，以及真实值的截断区间（压掉 3,150 这类极值）
MEAL_DEFAULT = 40
MEAL_MIN, MEAL_MAX = 10, 300

# 停留时长先验（分钟）：高德不提供，TOP-TW 需要每个 POI 的时间消耗（TD-40）。
# 键按 category_l3 前缀匹配（长键优先）；未命中按一级类别兜底；都未命中用 STAY_DEFAULT。
# 住宿记 0：住宿由行程规划的独立规则挂到当天末尾，不占白天游玩时长。
STAY_PRIOR = {
    # 风景名胜 2,860
    "旅游景点": 90, "风景名胜": 90, "公园": 60, "寺庙道观": 45,
    "城市广场": 30, "纪念馆": 45, "教堂": 30, "公园广场": 45,
    "国家级景点": 120, "省级景点": 90, "动物园": 150, "植物园": 90,
    "观景点": 30, "海滩": 90,
    # 餐饮服务 6,027
    "中餐厅": 75, "餐饮相关": 60, "快餐厅": 45, "咖啡厅": 45,
    "茶艺馆": 60, "特色/地方风味餐厅": 75, "冷饮店": 30, "糕饼店": 30,
    "清真菜馆": 75, "火锅店": 75, "浙江菜": 75, "星巴克咖啡": 45,
    # 科教文化服务 319
    "展览馆": 90, "图书馆": 60, "科教文化场所": 75, "美术馆": 90,
    "博物馆": 120, "文化宫": 45, "科技馆": 120,
    # 购物服务 67
    "特色商业街": 120, "购物中心": 90, "普通商场": 90, "商场": 90,
    "购物相关场所": 60, "步行街": 120, "市场": 45, "超市": 40,
}
STAY_L1 = {"风景名胜": 90, "餐饮服务": 60, "科教文化服务": 75, "购物服务": 45, "住宿服务": 0}
STAY_DEFAULT = 60
# 长键优先，避免 "公园" 抢先匹配 "公园广场"、"商场" 抢先匹配 "普通商场"
STAY_KEYS = tuple(sorted(STAY_PRIOR, key=len, reverse=True))

# 非旅游类目/微设施的过滤规则统一在 scripts/clean_pois.py 计算并写入 poi.plannable，
# 算法侧只读 plannable，避免 Python 与 Java 兜底查询出现两套口径（TD-32）。

# 同行人场景的标签关键词，用于给"规则适配分"加区分度
TAG_KEYWORDS = {
    "family": ("亲子", "公园", "动物园", "博物馆", "科技馆", "植物园", "游乐"),
    "couple": ("咖啡", "茶座", "美术馆", "西餐", "夜景"),
    "solo": ("博物馆", "书店", "文物古迹", "公园"),
    "friends": ("火锅", "烧烤", "小吃", "酒吧", "夜市", "桌游"),
}


def _minutes(value) -> int:
    """TIME 字段统一转成当日分钟数。pymysql 返回 timedelta，兼容字符串。"""
    if value is None:
        return 0
    if isinstance(value, timedelta):
        return int(value.total_seconds() // 60)
    if isinstance(value, str) and ":" in value:
        parts = value.split(":")
        return int(parts[0]) * 60 + int(parts[1])
    return 0


class FeatureStore:
    """POI 特征、标签、热度与营业时段的内存快照。"""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.poi = pd.DataFrame()
        self.tags: dict[int, list[str]] = {}
        self.pop = pd.DataFrame()
        # 按同行人维度预计算的标签命中，避免每次请求扫字符串
        self.tag_flags: dict[str, np.ndarray] = {}
        # 非旅游类目过滤，与 poi 行对齐，True 表示可推荐
        self.tourism_mask = np.zeros(0, dtype=bool)
        # 单次消费估算（元），与 poi 行对齐；门票/住宿按类别先验，仅用于预算计算
        self.cost_estimate = np.zeros(0, dtype=np.float32)
        # 停留时长估算（分钟），与 poi 行对齐；按类别先验，用于行程规划的时间预算
        self.stay_estimate = np.zeros(0, dtype=np.float32)
        # 营业时段按 weekday(0=周一) 对齐到 poi 行；默认值打底后再用真实行覆盖
        self.hours_open: list[np.ndarray] = []
        self.hours_close: list[np.ndarray] = []
        self.hours_real: list[np.ndarray] = []
        self.loaded_at = 0.0
        self.version = "recall-v2"
        self.refresh_seconds = REFRESH_SECONDS

    # ------------------------------------------------------------------
    def ready(self) -> bool:
        return not self.poi.empty

    def stale(self) -> bool:
        return time.time() - self.loaded_at > self.refresh_seconds

    def ensure(self) -> None:
        if not self.ready() or self.stale():
            self.load()

    # ------------------------------------------------------------------
    def load(self) -> None:
        with self._lock:
            t0 = time.time()
            conn = pymysql.connect(**db_conf())
            try:
                poi = pd.read_sql_query(POI_SQL, conn)
                tags_df = pd.read_sql_query(TAG_SQL, conn)
                hours_df = pd.read_sql_query(HOURS_SQL, conn)
                fav = pd.read_sql_query(FAV_SQL, conn)
                act = pd.read_sql_query(ACT_SQL, conn)
            finally:
                conn.close()

            poi["lng"] = poi["lng"].astype(float)
            poi["lat"] = poi["lat"].astype(float)
            poi["rating"] = pd.to_numeric(poi["rating"], errors="coerce")
            poi["avg_cost"] = pd.to_numeric(poi["avg_cost"], errors="coerce")
            # 评分缺失用中位数补，避免"无评分"被当成 0 分而系统性压掉整类 POI
            self.rating_median = float(poi["rating"].median() or 4.0)
            poi["rating_filled"] = poi["rating"].fillna(self.rating_median)

            tags: dict[int, list[str]] = {}
            for pid, tag in zip(tags_df["poi_id"], tags_df["tag"]):
                parts = [p.strip() for p in str(tag).split(",") if p.strip()]
                if parts:
                    tags[int(pid)] = parts[:5]

            pop = fav.rename(columns={"cnt": "fav_cnt"}).merge(
                act.rename(columns={"cnt": "act_cnt"}), on="poi_id", how="outer"
            ).fillna(0)
            if pop.empty:
                pop = pd.DataFrame(columns=["poi_id", "fav_cnt", "act_cnt"])

            self.poi = poi.reset_index(drop=True)
            self.tags = tags
            self.pop = pop
            self.tourism_mask = self._tourism_mask(self.poi)
            self.cost_estimate = self._estimate_cost(self.poi)
            self.stay_estimate = self._estimate_stay(self.poi)

            n = len(self.poi)
            id2idx = {int(v): i for i, v in enumerate(self.poi["id"].to_numpy())}

            self._load_tag_flags(tags, id2idx, n)
            self._load_hours(hours_df, id2idx, n)

            self.loaded_at = time.time()
            print(
                f"[features] 加载 {n:,} 个上架 POI、{len(self.tags):,} 条标签、"
                f"{len(self.pop):,} 条热度记录、{len(hours_df):,} 条营业时段、"
                f"过滤不可规划 {int((~self.tourism_mask).sum()):,} 个、"
                f"成本估算均值 {float(self.cost_estimate.mean()) if n else 0:.1f} 元，"
                f"停留均值 {float(self.stay_estimate.mean()) if n else 0:.0f} 分钟，"
                f"耗时 {time.time() - t0:.2f}s"
            )

    def _tourism_mask(self, poi: pd.DataFrame) -> np.ndarray:
        """可推荐掩码：直接读 poi.plannable（1 可规划，0 微设施/非旅游类目）。

        规则由 scripts/clean_pois.py 统一计算写入，算法侧不再维护本地黑名单，
        Python 与 Java 兜底查询因此共用同一份事实来源（TD-32）。
        风景名胜/餐饮被过滤说明清洗规则写错了，加载时告警。
        """
        plannable = pd.to_numeric(poi["plannable"], errors="coerce").fillna(1).to_numpy()
        keep = plannable == 1

        # 微设施（景点内亭桥像碑）本就该过滤，且有 group_key；无 group_key 的风景名胜/餐饮
        # 被过滤才说明类目规则写错了。
        l1 = poi["category_l1"].fillna("").to_numpy()
        group_key = poi["group_key"].fillna("").to_numpy()
        suspect = ~keep & np.isin(l1, ["风景名胜", "餐饮服务"]) & (group_key == "")
        if suspect.any():
            print(f"[features] 警告：{int(suspect.sum())} 个风景名胜/餐饮 POI 被类目规则误伤，请检查清洗脚本")
        return keep

    def _estimate_cost(self, poi: pd.DataFrame) -> np.ndarray:
        """按类别先验估算单次消费（元），用于预算过滤与适配分，不回填 ticket_price。

        餐饮用真实 avg_cost（截断 10~300），缺失给 40；
        住宿按二级类别分档；风景名胜按三级类别门票先验；购物/科教不计必需消费。
        """
        n = len(poi)
        l1 = poi["category_l1"].fillna("").to_numpy()
        l2 = poi["category_l2"].fillna("").to_numpy()
        l3 = poi["category_l3"].fillna("").to_numpy()
        cost = np.zeros(n, dtype=np.float32)

        food = l1 == "餐饮服务"
        raw = pd.to_numeric(poi["avg_cost"], errors="coerce").to_numpy(dtype=np.float32)
        meal = np.where(np.isfinite(raw) & (raw > 0), np.clip(raw, MEAL_MIN, MEAL_MAX), MEAL_DEFAULT)
        cost[food] = meal[food]

        stay = l1 == "住宿服务"
        lodging = np.full(n, float(LODGING_DEFAULT), dtype=np.float32)
        for key, value in LODGING_L2_PRIOR.items():
            lodging[l2 == key] = value
        for key, value in LODGING_L3_PRIOR.items():
            hit = np.array([x.startswith(key) for x in l3], dtype=bool)
            lodging[hit] = value
        cost[stay] = lodging[stay]

        sight = l1 == "风景名胜"
        ticket = np.full(n, float(TICKET_DEFAULT), dtype=np.float32)
        for key, value in TICKET_PRIOR.items():
            hit = np.array([x.startswith(key) for x in l3], dtype=bool)
            ticket[hit] = value
        cost[sight] = ticket[sight]
        return cost

    def _estimate_stay(self, poi: pd.DataFrame) -> np.ndarray:
        """按类别先验估算停留时长（分钟），供行程规划做时间预算（TD-40）。

        一级类别兜底，三级类别前缀覆盖（长键优先）；住宿记 0，由住宿规则单独挂到当天末尾。
        """
        n = len(poi)
        l1 = poi["category_l1"].fillna("").to_numpy()
        l3 = poi["category_l3"].fillna("").to_numpy()
        stay = np.full(n, float(STAY_DEFAULT), dtype=np.float32)
        for i, key in enumerate(l1):
            stay[i] = STAY_L1.get(key, STAY_DEFAULT)
        for i, key in enumerate(l3):
            for prefix in STAY_KEYS:
                if key.startswith(prefix):
                    stay[i] = STAY_PRIOR[prefix]
                    break
        return stay

    def _load_tag_flags(self, tags: dict[int, list[str]], id2idx: dict[int, int], n: int) -> None:
        flags = {key: np.zeros(n, dtype=bool) for key in TAG_KEYWORDS}
        for pid, parts in tags.items():
            pos = id2idx.get(pid)
            if pos is None:
                continue
            text = ",".join(parts)
            for key, words in TAG_KEYWORDS.items():
                if any(word in text for word in words):
                    flags[key][pos] = True
        self.tag_flags = flags

    def _load_hours(self, hours_df: pd.DataFrame, id2idx: dict[int, int], n: int) -> None:
        category = self.poi["category_l1"].fillna("").to_numpy()
        self.hours_open, self.hours_close, self.hours_real = [], [], []
        for _ in range(7):
            opens = np.full(n, DEFAULT_HOURS_FALLBACK[0], dtype=np.float32)
            closes = np.full(n, DEFAULT_HOURS_FALLBACK[1], dtype=np.float32)
            for cat, (open_min, close_min) in DEFAULT_HOURS.items():
                hit = category == cat
                opens[hit] = open_min
                closes[hit] = close_min
            self.hours_open.append(opens)
            self.hours_close.append(closes)
            self.hours_real.append(np.zeros(n, dtype=bool))

        for row in hours_df.itertuples(index=False):
            pos = id2idx.get(int(row.poi_id))
            weekday = int(row.weekday) - 1
            if pos is None or weekday < 0 or weekday > 6:
                continue
            if int(row.is_closed) == 1:
                open_min = close_min = 0
            else:
                open_min = _minutes(row.open_time)
                close_min = _minutes(row.close_time)
            self.hours_open[weekday][pos] = open_min
            self.hours_close[weekday][pos] = close_min
            self.hours_real[weekday][pos] = True

    # ------------------------------------------------------------------
    def open_status(self, now: datetime | None = None) -> tuple[np.ndarray, np.ndarray]:
        """返回 (现在是否营业, 当天时段是否来自真实数据)。

        规则：
          1) close <= open 视为跨天（如 20:00-02:00）；
          2) 凌晨时段还要看前一天是否有跨天窗口；
          3) 缺真实营业时间的 POI 用类别默认时段，known=False，上游只作软信号、不硬过滤。
        """
        now = now or datetime.now()
        minutes = now.hour * 60 + now.minute
        today = now.isoweekday() - 1
        open_today = self.hours_open[today]
        close_today = self.hours_close[today]
        real_today = self.hours_real[today]

        opened = (minutes >= open_today) & (minutes < close_today)
        cross_today = close_today <= open_today
        opened = opened | (cross_today & (minutes < close_today))

        prev = (today - 1) % 7
        still_open = (
            self.hours_real[prev]
            & (self.hours_close[prev] <= self.hours_open[prev])
            & (minutes < self.hours_close[prev])
        )
        return opened | still_open, real_today | still_open

    def popularity_series(self) -> tuple[np.ndarray, np.ndarray]:
        """返回与 poi 行对齐的 (收藏次数, 行为次数) 数组。"""
        idx = self.poi["id"]
        fav = self.pop.set_index("poi_id")["fav_cnt"].reindex(idx).fillna(0).to_numpy(dtype=np.float32)
        act = self.pop.set_index("poi_id")["act_cnt"].reindex(idx).fillna(0).to_numpy(dtype=np.float32)
        return fav, act

    def stats(self) -> dict:
        if not self.ready():
            return {"ready": False}
        have_hours = int(self.hours_real[0].sum())
        return {
            "ready": True,
            "poi_count": int(len(self.poi)),
            "tourism_poi": int(self.tourism_mask.sum()),
            "tagged_poi": int(len(self.tags)),
            "hours_poi": have_hours,
            "hours_coverage": round(have_hours / len(self.poi), 3),
            "cost_mean": round(float(self.cost_estimate.mean()), 1) if len(self.poi) else 0.0,
            "stay_mean": round(float(self.stay_estimate.mean()), 1) if len(self.poi) else 0.0,
            "loaded_at": time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(self.loaded_at)),
            "model_version": self.version,
        }
