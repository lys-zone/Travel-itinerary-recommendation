"""四路召回 + 加权融合。

四路：
    内容：用户兴趣类别（问卷/行为）与 POI 三级类别匹配
    地理：到用户坐标的球面距离，指数衰减
    热度：评分 + 收藏数 + 行为数
    规则：硬约束过滤（排除已看、距离上限、同行人禁忌、餐饮单次预算、住宿配额），
          并输出连续的"适配分"（预算 / 同行人 / 节奏 / 营业状态）参与排序，
          不再是恒为 1 的占位路。
          预算适配分用 features 侧的 cost_estimate：餐饮取真实人均（截断），
          住宿/门票取类别先验，不回填数据库。
          每个候选同时返回 stay_minutes（类别先验停留时长），供 S5 行程规划做时间预算。

融合：各路分数对候选集做 min-max 归一化后加权求和；权重按"该路是否有信号"动态归一，
      避免冷启动用户兴趣为空时内容路恒为 0 拉低整体分数。

说明：协同召回需要用户行为序列，杭州侧当前无真实行为，暂不启用；
      Gowalla 上的协同过滤验证见 scripts/eval_offline.py。
"""

from __future__ import annotations

import math

import numpy as np
import pandas as pd

from features import FeatureStore
from geo import haversine_m

DEFAULT_WEIGHTS = {"content": 0.30, "geo": 0.25, "hot": 0.25, "rule": 0.20}
PREFERENCE_WEIGHT = 0.35
GEO_SCALE_M = 3000.0
DEFAULT_MAX_DISTANCE_M = 20000
# 餐饮单次硬过滤上限（元）：超过即从候选剔除；high 档不设限
BUDGET_CAP = {"low": 80.0, "medium": 200.0, "high": None}
# 日预算（元/人）：用于预算适配分，单次成本占日预算比例越低越从容
DAILY_BUDGET = {"low": 300.0, "medium": 600.0, "high": 1200.0}
FAMILY_BLOCK_WORDS = ("酒吧", "夜总会", "KTV", "洗浴", "足疗", "网吧")

# 规则适配分的四个分量权重（人工先验，后续可用点击数据回归校准）
RULE_WEIGHTS = {"budget": 0.35, "companion": 0.25, "pace": 0.20, "open": 0.20}

# 节奏 × 一级类别先验：轻松偏"慢体验"，紧凑偏"信息密度高、可快速浏览"。
# 发现页只把它当软信号调节排序；真正的"每天几个点/停留多久"在 S5 行程规划生效。
PACE_BASE = {
    "relaxed": {"风景名胜": 0.90, "餐饮服务": 0.80, "住宿服务": 0.80, "购物服务": 0.55, "科教文化服务": 0.60},
    "moderate": {"风景名胜": 0.72, "餐饮服务": 0.72, "住宿服务": 0.70, "购物服务": 0.70, "科教文化服务": 0.72},
    "packed": {"风景名胜": 0.70, "餐饮服务": 0.60, "住宿服务": 0.50, "购物服务": 0.82, "科教文化服务": 0.88},
}
PACE_LABEL = {"relaxed": "轻松节奏", "moderate": "适中节奏", "packed": "紧凑节奏"}

# 同行人 × 一级类别的先验适配度，标签命中再加 0.15
COMPANION_BASE = {
    "family": {"风景名胜": 0.85, "科教文化服务": 0.85, "餐饮服务": 0.70, "购物服务": 0.65, "住宿服务": 0.75},
    "couple": {"风景名胜": 0.90, "餐饮服务": 0.85, "科教文化服务": 0.65, "购物服务": 0.70, "住宿服务": 0.75},
    "solo": {"风景名胜": 0.85, "科教文化服务": 0.90, "餐饮服务": 0.60, "购物服务": 0.60, "住宿服务": 0.45},
    "friends": {"餐饮服务": 0.90, "风景名胜": 0.70, "购物服务": 0.70, "科教文化服务": 0.55, "住宿服务": 0.35},
}
COMPANION_LABEL = {"family": "家庭出行", "couple": "情侣出行", "solo": "独自出行", "friends": "朋友出行"}


def _normalize(x: np.ndarray) -> np.ndarray:
    hi = float(np.max(x)) if x.size else 0.0
    return x / hi if hi > 0 else np.zeros_like(x)


def _content_scores(poi: pd.DataFrame, interests: dict[str, float]) -> np.ndarray:
    """兴趣类别与 POI 三级类别取最大匹配权重。"""
    aff = np.zeros(len(poi), dtype=np.float32)
    if not interests:
        return aff
    l1 = poi["category_l1"].fillna("").to_numpy()
    l2 = poi["category_l2"].fillna("").to_numpy()
    l3 = poi["category_l3"].fillna("").to_numpy()
    for key, weight in interests.items():
        hit = (l1 == key) | (l2 == key) | (l3 == key)
        aff = np.maximum(aff, hit.astype(np.float32) * float(weight))
    return aff


def _preference_scores(store: FeatureStore, positions: np.ndarray,
                       preferred_tags: list[str]) -> np.ndarray:
    """标签偏好只作用于景点类，命中数/偏好数；无偏好时返回全零。"""
    scores = np.zeros(len(positions), dtype=np.float32)
    if not preferred_tags:
        return scores
    wanted = set(preferred_tags)
    sight = store.poi.iloc[positions]["category_l1"].fillna("").to_numpy() == "风景名胜"
    for i, pos in enumerate(positions):
        if sight[i]:
            scores[i] = len(set(store.tags.get(int(store.poi.iloc[pos]["id"]), ())) & wanted) / len(wanted)
    return scores


def _hot_scores(poi: pd.DataFrame, store: FeatureStore) -> np.ndarray:
    fav, act = store.popularity_series()
    rating = poi["rating_filled"].to_numpy(dtype=np.float32) / 5.0
    return 0.70 * rating + 0.15 * _normalize(fav) + 0.15 * _normalize(act)


def _rule_mask(poi: pd.DataFrame, dist: np.ndarray, exclude: set[int],
               companion: str, budget_level: str, max_distance: int,
               tourism: np.ndarray) -> np.ndarray:
    mask = tourism.copy()
    if exclude:
        mask &= ~poi["id"].isin(exclude).to_numpy()
    mask &= dist <= max_distance

    if companion == "family":
        l2 = poi["category_l2"].fillna("").to_numpy()
        l3 = poi["category_l3"].fillna("").to_numpy()
        l2_hit = np.zeros(len(poi), dtype=bool)
        l3_hit = np.zeros(len(poi), dtype=bool)
        for word in FAMILY_BLOCK_WORDS:
            l2_hit |= np.array([word in v for v in l2])
            l3_hit |= np.array([word in v for v in l3])
        mask &= ~(l2_hit | l3_hit)

    cap = BUDGET_CAP.get(budget_level)
    if cap:
        cost = poi["avg_cost"].to_numpy(dtype=np.float32)
        is_food = poi["category_l1"].fillna("").to_numpy() == "餐饮服务"
        over = is_food & (np.nan_to_num(cost, nan=0.0) > cap)
        mask &= ~over
    return mask


# ----------------------------------------------------------------------
# 规则适配分：0/1 过滤之外，让"规则路"真正贡献排序差异
# ----------------------------------------------------------------------
def _budget_fit(cost: np.ndarray, budget_level: str,
                budget_amount: float | None = None) -> np.ndarray:
    """预算占用度：单次成本占日预算的比例越低越从容，用满降到 0.5。

    budget_amount 优先于档位映射，用于"这一次我的预算是 X 元"的临时覆盖。
    """
    daily = float(budget_amount) if budget_amount and budget_amount > 0 else DAILY_BUDGET.get(budget_level)
    if not daily:
        return np.full(len(cost), 0.5, dtype=np.float32)
    ratio = np.clip(np.nan_to_num(cost, nan=0.0) / daily, 0.0, 1.0)
    return (1.0 - 0.5 * ratio).astype(np.float32)


def _daily_budget(budget_level: str, budget_amount: float | None = None) -> float:
    """实际生效的日预算：金额参数优先，其次档位映射，最后 600 兜底。"""
    if budget_amount and budget_amount > 0:
        return float(budget_amount)
    return float(DAILY_BUDGET.get(budget_level) or 600.0)


def _companion_fit(sub: pd.DataFrame, companion: str,
                   tag_flags: dict[str, np.ndarray], positions: np.ndarray) -> np.ndarray:
    base = COMPANION_BASE.get(companion, {})
    l1 = sub["category_l1"].fillna("").to_numpy()
    fit = np.full(len(sub), 0.5, dtype=np.float32)
    for category, value in base.items():
        fit[l1 == category] = value
    flags = tag_flags.get(companion)
    if flags is not None:
        hit = flags[positions]
        fit[hit] = np.minimum(1.0, fit[hit] + 0.15)
    return fit


def _pace_fit(sub: pd.DataFrame, pace: str) -> np.ndarray:
    """节奏适配度：轻松偏慢体验类目，紧凑偏可快速浏览的类目；未覆盖类别给中性 0.5。"""
    base = PACE_BASE.get(pace, {})
    l1 = sub["category_l1"].fillna("").to_numpy()
    fit = np.full(len(sub), 0.5, dtype=np.float32)
    for category, value in base.items():
        fit[l1 == category] = value
    return fit


def _open_fit(open_now: np.ndarray, known: np.ndarray) -> np.ndarray:
    """真实时段：营业 1.0 / 关店 0.1；默认时段（数据缺失）给中性 0.6，避免误杀。"""
    return np.where(known, np.where(open_now, 1.0, 0.1), 0.6).astype(np.float32)


def _rule_fit(sub: pd.DataFrame, profile: dict[str, str],
              open_now: np.ndarray, known: np.ndarray,
              tag_flags: dict[str, np.ndarray], positions: np.ndarray,
              cost: np.ndarray) -> tuple[np.ndarray, dict]:
    parts = {
        "budget": _budget_fit(cost, profile.get("budget_level", "medium"),
                              profile.get("budget_amount")),
        "companion": _companion_fit(sub, profile.get("companion", "solo"), tag_flags, positions),
        "pace": _pace_fit(sub, profile.get("pace", "moderate")),
        "open": _open_fit(open_now, known),
    }
    fit = sum(parts[key] * weight for key, weight in RULE_WEIGHTS.items()).astype(np.float32)
    return fit, parts


def recall(store: FeatureStore, lng: float, lat: float, limit: int = 20,
           interests: dict[str, float] | None = None,
           profile: dict[str, str] | None = None,
           exclude_poi_ids: list[int] | None = None,
           max_distance_m: int = DEFAULT_MAX_DISTANCE_M,
           weights: dict[str, float] | None = None,
           open_now_filter: bool = False,
           max_stay: int = 1,
           category: str | None = None,
           mmr_lambda: float = 0.75,
           mmr_use_tags: bool = False,
           diversity_ratio: float = 0.4,
           seed: int | None = None,
           explore_temp: float = 0.08,
           preferred_tags: list[str] | None = None,
           avoid_tags: list[str] | None = None,
           strict_tag_filter: bool = False) -> dict:
    interest = {k: float(v) for k, v in (interests or {}).items() if float(v) > 0}
    preferred = list(dict.fromkeys(str(tag).strip() for tag in (preferred_tags or []) if str(tag).strip()))
    avoided = list(dict.fromkeys(str(tag).strip() for tag in (avoid_tags or []) if str(tag).strip()))
    profile = profile or {}
    weights = {**DEFAULT_WEIGHTS, **(weights or {})}
    exclude = set(exclude_poi_ids or [])
    companion = profile.get("companion", "solo")
    budget_level = profile.get("budget_level", "medium")
    category = (category or "").strip() or None

    poi = store.poi
    if poi.empty:
        return {"candidates": [], "route_stats": {"error": "no poi loaded"}}

    dist = haversine_m(lng, lat, poi["lng"].to_numpy(), poi["lat"].to_numpy())
    hot_full = _hot_scores(poi, store)
    now_open, hours_known = store.open_status()
    category_l1 = poi["category_l1"].fillna("").to_numpy()

    def build_mask(max_distance: int, use_open_filter: bool, strict_tags: bool = False,
                   use_avoid: bool = True) -> np.ndarray:
        mask = _rule_mask(poi, dist, exclude, companion, budget_level, max_distance,
                          store.tourism_mask)
        if strict_tags and preferred:
            hit = _preference_scores(store, np.arange(len(poi)), preferred) > 0
            mask &= (category_l1 != "风景名胜") | hit
        if use_avoid and avoided:
            # 用户明确说「别爬山」之类的避开项：景点类硬过滤，非景点保留
            hit = _preference_scores(store, np.arange(len(poi)), avoided) > 0
            mask &= (category_l1 != "风景名胜") | ~hit
        if category:
            # 首页分类 tab：只在一级类别内召回，排序仍由其余三路 + 规则适配分决定
            mask &= category_l1 == category
        if max_stay <= 0:
            mask &= category_l1 != "住宿服务"
        if use_open_filter:
            # 只排除"真实时段且已关门"，默认时段不硬过滤
            mask &= ~(hours_known & ~now_open)
        return mask

    idx = np.where(build_mask(max_distance_m, open_now_filter, strict_tag_filter))[0]
    strict_relaxed = False
    avoid_relaxed = False
    fallback = False
    open_relaxed = False
    if idx.size == 0 and strict_tag_filter and preferred:
        # 硬过滤不能把整页清空：放开标签约束并明确告知，仍保留软加权
        idx = np.where(build_mask(max_distance_m, open_now_filter, False))[0]
        strict_relaxed = True
    if idx.size == 0 and avoided:
        # 避开项同样不能清空候选：放开并标记，前端/后端可提示
        idx = np.where(build_mask(max_distance_m, open_now_filter, False, use_avoid=False))[0]
        avoid_relaxed = True
    if idx.size == 0:
        # 用户位置超出覆盖范围：放开距离限制，降级为城市热门，地理分置零
        idx = np.where(build_mask(10 ** 9, open_now_filter))[0]
        fallback = True
    if idx.size == 0 and open_now_filter:
        # 深夜全城都关门时，宁可展示"已打烊"也不要返回空
        idx = np.where(build_mask(10 ** 9, False))[0]
        open_relaxed = True
    if idx.size == 0:
        return {
            "candidates": [],
            "route_stats": {"eligible": 0, "fallback": fallback, "open_relaxed": open_relaxed,
                            "avoid_relaxed": avoid_relaxed},
        }

    sub = poi.iloc[idx].reset_index(drop=True)
    d = dist[idx]
    cost = store.cost_estimate[idx]
    stay = store.stay_estimate[idx]
    fit, fit_parts = _rule_fit(sub, profile, now_open[idx], hours_known[idx],
                               store.tag_flags, idx, cost)

    routes = {
        "content": _content_scores(sub, interest),
        "preference": _preference_scores(store, idx, preferred),
        "geo": np.zeros(len(sub), dtype=np.float32) if fallback else np.exp(-d / GEO_SCALE_M).astype(np.float32),
        "hot": hot_full[idx].astype(np.float32),
        "rule": fit,
    }

    active = {k: v for k, v in weights.items() if float(np.max(routes[k])) > 0}
    if np.max(routes["preference"]) > 0:
        active["preference"] = PREFERENCE_WEIGHT
    total_w = sum(active.values()) or 1.0
    score = np.zeros(len(sub), dtype=np.float32)
    contributions: dict[str, np.ndarray] = {}
    for key, w in active.items():
        norm = _normalize(routes[key])
        contributions[key] = norm * (w / total_w)
        score += contributions[key]

    # 同一一级类别最多占 diversity_ratio（默认 40%），住宿另行限额。
    # 配额内用 MMR 重排，惩罚与已选项相似的候选（同景点组 > 同 l2 > 同 l1）。
    cat_cap = limit if diversity_ratio >= 1 else max(2, math.ceil(limit * diversity_ratio))
    tag_sets = None
    if mmr_use_tags:
        tag_sets = [set(store.tags.get(int(pid), ())) for pid in sub["id"].to_numpy()]
    picked, diversity = _diversify(sub, score, limit, cat_cap, max_stay,
                                   lam=mmr_lambda, tag_sets=tag_sets,
                                   rng=np.random.default_rng(seed) if (seed is not None and explore_temp > 0) else None,
                                   explore_temp=explore_temp)

    candidates = []
    for pos in picked:
        row = sub.iloc[pos]
        contrib = {k: float(v[pos]) for k, v in contributions.items()}
        dominant = max(contrib, key=contrib.get) if contrib else "rule"
        rule_part = max(fit_parts, key=lambda k: fit_parts[k][pos]) if dominant == "rule" else None
        rating = row["rating"]
        candidates.append({
            "poi_id": int(row["id"]),
            "name": row["name"],
            "category_l1": row["category_l1"],
            "category_l2": row["category_l2"],
            "adname": row["adname"],
            "lng": float(row["lng"]),
            "lat": float(row["lat"]),
            "rating": None if pd.isna(rating) else float(rating),
            "avg_cost": None if pd.isna(row["avg_cost"]) else float(row["avg_cost"]),
            "cost_estimate": round(float(cost[pos]), 1),
            "stay_minutes": int(round(float(stay[pos]))),
            "distance_m": int(round(d[pos])),
            "score": round(float(score[pos]), 4),
            "routes": {k: round(float(routes[k][pos]), 4) for k in routes},
            "open_now": bool(now_open[idx][pos]),
            "hours_source": "real" if bool(hours_known[idx][pos]) else "default",
            "reason": _reason(dominant, rule_part, companion, profile.get("pace", "moderate"),
                              row, d[pos], fallback, bool(now_open[idx][pos])),
        })

    return {
        "candidates": candidates,
        "route_stats": {
            "eligible": int(len(sub)),
            "active_routes": list(active.keys()),
            "weights": {k: round(v / total_w, 3) for k, v in active.items()},
            "interest_categories": list(interest.keys()),
            "preferred_tags": preferred,
            "avoid_tags": avoided,
            "strict_tag_filter": bool(strict_tag_filter),
            "strict_tag_relaxed": strict_relaxed,
            "avoid_relaxed": avoid_relaxed,
            "fallback": fallback,
            "open_now_filter": bool(open_now_filter),
            "open_relaxed": open_relaxed,
            "category": category,
            "max_stay": int(max_stay),
            "daily_budget": round(_daily_budget(budget_level, profile.get("budget_amount")), 1),
            "diversity": diversity,
            "explore_temp": float(explore_temp) if seed is not None else 0.0,
            "seed": seed,
            "avg_score": round(float(np.mean(score[picked])) if picked else 0.0, 4),
        },
    }


def _diversify(sub: pd.DataFrame, score: np.ndarray, limit: int,
               cat_cap: int, max_stay: int, lam: float = 0.75,
               pool: int = 300, tag_sets: list[set[str]] | None = None,
               tag_weight: float = 0.15,
               rng: np.random.Generator | None = None,
               explore_temp: float = 0.0) -> tuple[list[int], dict]:
    """MMR 重排：在相关性基础上惩罚与已选项的相似度，避免首页同质化。

    相似度：同一 group_key（同景点子设施）1.0 > 同 l2 类别 0.6 > 同 l1 类别 0.3；
    提供 tag_sets 时叠加标签 Jaccard × tag_weight 作为弱相似度。
    类别配额作为硬约束保留；只在排序前 pool 个候选内贪心，保证延迟可控。

    探索：传入 rng 且 explore_temp > 0 时，每一步给候选加 [0, explore_temp] 的随机扰动，
    使近似同分的候选有机会胜出。扰动远小于分数差时结果不变，只在"分差很小"的区间换人，
    用于避免同一请求参数下首页永远推荐同一批地点（详见 explore 设计说明）。
    """
    n = len(score)
    if n == 0:
        return [], {"ild": 0.0, "category_count": 0, "group_dup": 0}

    l1_all = sub["category_l1"].fillna("").to_numpy()
    order_all = np.argsort(-score)
    pool_size = min(max(pool, limit * 15), n)
    base = order_all[:pool_size]
    # 内容路对命中类别给出高分时，全局 top 池可能被单一类别占满；
    # 按类别补足候选，否则类别配额（如 9 × 0.4 = 4）选满后再无其他类别可补，结果条数会不足 limit。
    per_cat = max(limit, 10)
    cat_total = len(np.unique(l1_all))
    base_set = set(base.tolist())
    cat_used: dict[str, int] = {}
    filled = 0
    extra: list[int] = []
    for idx in order_all:
        cat = l1_all[idx]
        used = cat_used.get(cat, 0)
        if used < per_cat:
            cat_used[cat] = used + 1
            if used + 1 == per_cat:
                filled += 1
            if idx not in base_set:
                extra.append(int(idx))
        if filled == cat_total:
            break
    order = np.concatenate([base, np.asarray(extra, dtype=base.dtype)]) if extra else base
    top = float(score[order[0]]) if order.size else 0.0
    rel = (score[order] / top).astype(np.float32) if top > 0 else np.zeros(len(order), dtype=np.float32)

    l1 = l1_all[order]
    l2 = sub["category_l2"].fillna("").to_numpy()[order]
    gk = sub["group_key"].fillna("").to_numpy()[order]
    tags = [tag_sets[o] for o in order] if tag_sets is not None else None

    def sim_of(i: int, j: int) -> float:
        if gk[i] and gk[i] == gk[j]:
            s = 1.0
        elif l2[i] == l2[j]:
            s = 0.6
        elif l1[i] == l1[j]:
            s = 0.3
        else:
            s = 0.0
        if tags is not None:
            union = len(tags[i] | tags[j])
            if union:
                s = max(s, tag_weight * len(tags[i] & tags[j]) / union)
        return s

    picked: list[int] = []
    chosen = np.zeros(len(order), dtype=bool)
    cat_count: dict[str, int] = {}

    while len(picked) < limit:
        best_i, best_val = -1, -1e9
        for i in range(len(order)):
            if chosen[i]:
                continue
            cat = l1[i]
            cap = max_stay if cat == "住宿服务" else cat_cap
            if cap <= 0 or cat_count.get(cat, 0) >= cap:
                continue
            sim = max((sim_of(i, j) for j in picked), default=0.0)
            val = lam * rel[i] - (1 - lam) * sim
            if rng is not None:
                val += float(rng.uniform(0.0, explore_temp))
            if val > best_val:
                best_i, best_val = i, val
        if best_i < 0:
            break
        picked.append(best_i)
        chosen[best_i] = True
        cat_count[l1[best_i]] = cat_count.get(l1[best_i], 0) + 1

    # 多样性指标：ILD = 1 - 平均相似度；group_dup = 同景点组重复条数
    sims = [sim_of(picked[a], picked[b])
            for a in range(len(picked)) for b in range(a + 1, len(picked))]
    ild = 1.0 - (sum(sims) / len(sims) if sims else 0.0)
    groups = [gk[p] for p in picked if gk[p]]
    stats = {
        "ild": round(ild, 3),
        "category_count": len({l1[p] for p in picked}),
        "group_dup": int(len(groups) - len(set(groups))),
    }
    # 集合确定后按相关性排序输出：多样性体现在"选了哪些"，顺序仍按分数
    picked.sort(key=lambda i: score[order[i]], reverse=True)
    return [int(order[i]) for i in picked], stats


def _reason(dominant: str, rule_part: str | None, companion: str, pace: str,
            row: pd.Series, distance: float, fallback: bool, open_now: bool) -> str:
    if dominant == "content":
        return f"符合你对「{row['category_l1']}」的兴趣"
    if dominant == "preference":
        return "符合你描述的自然风光偏好"
    if dominant == "geo":
        return f"距你约 {distance / 1000:.1f} km"
    if dominant == "hot":
        prefix = "杭州人气推荐" if fallback else "本地热门"
        if pd.notna(row["rating"]):
            return f"{prefix}，评分 {float(row['rating']):.1f}"
        return prefix
    if rule_part == "budget":
        return "价格符合你的预算"
    if rule_part == "companion":
        return f"适合{COMPANION_LABEL.get(companion, '你的出行')}"
    if rule_part == "pace":
        return f"适合{PACE_LABEL.get(pace, '你的节奏')}"
    if rule_part == "open":
        return "现在营业中" if open_now else "营业时段合适"
    return "符合你的出行偏好"
