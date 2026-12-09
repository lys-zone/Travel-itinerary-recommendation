"""四路召回冒烟测试（不依赖 HTTP 服务，直接调用核心函数）。

用法：
    cd algo
    python smoke_recall.py
"""

from __future__ import annotations

import sys

import numpy as np
import pandas as pd

from features import FeatureStore
from recall import recall, _pace_fit, _reason

WESTLAKE = (120.1450, 30.2450)  # 西湖附近
FAILS: list[str] = []


def check(name: str, cond: bool, detail: str = "") -> None:
    print(f"  [{'OK' if cond else 'FAIL'}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        FAILS.append(name)


def show(title: str, res: dict, limit: int = 5) -> None:
    print(f"\n{title}")
    stats = res["route_stats"]
    print(f"  候选池 {stats.get('eligible')}，启用召回 {stats.get('active_routes')}，权重 {stats.get('weights')}")
    for c in res["candidates"][:limit]:
        flag = "营业" if c["open_now"] else ("关门" if c["hours_source"] == "real" else "时段未知")
        print(f"    {c['score']:.4f}  {c['name'][:24]:24s} {c['category_l1'] or '-':6s} "
              f"{c['distance_m']:>6d}m  约{c.get('cost_estimate', 0):.0f}元  [{flag}]  {c['reason']}")


def main() -> None:
    store = FeatureStore()
    store.load()

    base = recall(store, *WESTLAKE, limit=10)
    show("场景 1：游客，无兴趣（纯地理 + 热度 + 适配）", base)
    check("返回数量不超过 limit", len(base["candidates"]) <= 10, f"{len(base['candidates'])} 条")
    check("分数降序", all(a["score"] >= b["score"] for a, b in zip(base["candidates"], base["candidates"][1:])))
    check("游客不走内容召回", "content" not in base["route_stats"]["active_routes"])
    check("距离在 20km 内", all(c["distance_m"] <= 20000 for c in base["candidates"]))
    rule_scores = {round(c["routes"]["rule"], 4) for c in base["candidates"]}
    check("规则路不再是常数（有适配分）", len(rule_scores) > 1, str(sorted(rule_scores)))
    stay_count = sum(1 for c in base["candidates"] if c["category_l1"] == "住宿服务")
    check("住宿每页最多 1 条", stay_count <= 1, f"{stay_count} 条")

    div = base["route_stats"].get("diversity")
    check("输出多样性指标", div is not None, str(div))
    check("ILD 达到多样性下限", div["ild"] >= 0.5, f"ild={div['ild']}")
    check("同景点组不重复", div["group_dup"] == 0, f"重复 {div['group_dup']} 条")
    check("类别数至少 2", div["category_count"] >= 2, f"{div['category_count']} 类")

    blocked = {"培训机构", "学校", "专卖店", "家居建材市场", "家电电子卖场", "驾校"}
    blocked_hit = [c["name"] for c in base["candidates"] if c["category_l2"] in blocked]
    check("不出现非旅游类目", not blocked_hit, "、".join(blocked_hit) or "无")
    check("非旅游类目已被过滤", store.stats()["tourism_poi"] < store.stats()["poi_count"],
          f"{store.stats()['tourism_poi']}/{store.stats()['poi_count']} 可推荐")
    l1 = store.poi["category_l1"].fillna("").to_numpy()
    gk = store.poi["group_key"].fillna("").to_numpy()
    suspect = (~store.tourism_mask) & np.isin(l1, ["风景名胜", "餐饮服务"]) & (gk == "")
    check("风景名胜/餐饮无类目误伤", int(suspect.sum()) == 0, f"误伤 {int(suspect.sum())} 条")
    micro = (~store.tourism_mask) & (gk != "")
    check("景点内微设施已被过滤", int(micro.sum()) > 0, f"{int(micro.sum())} 条")

    interested = recall(
        store, *WESTLAKE, limit=10,
        interests={"风景名胜": 1.0, "餐饮服务": 0.4},
        profile={"pace": "relaxed", "budget_level": "low", "companion": "family"},
    )
    show("场景 2：兴趣=风景名胜，家庭出行，低预算", interested)
    cats = {c["category_l1"] for c in interested["candidates"]}
    check("内容召回已启用", "content" in interested["route_stats"]["active_routes"])
    check("首页以兴趣类别为主", "风景名胜" in cats, str(cats))
    check("低预算过滤高价餐饮",
          all(not (c["category_l1"] == "餐饮服务" and (c["avg_cost"] or 0) > 80) for c in interested["candidates"]))

    pace_df = pd.DataFrame({"category_l1": ["风景名胜", "科教文化服务", "购物服务", "住宿服务", "餐饮服务"]})
    relaxed_fit = _pace_fit(pace_df, "relaxed")
    packed_fit = _pace_fit(pace_df, "packed")
    check("轻松节奏更偏好风景名胜", relaxed_fit[0] > packed_fit[0],
          f"{relaxed_fit[0]:.2f} vs {packed_fit[0]:.2f}")
    check("紧凑节奏更偏好科教文化", packed_fit[1] > relaxed_fit[1],
          f"{packed_fit[1]:.2f} vs {relaxed_fit[1]:.2f}")
    check("紧凑节奏更偏好购物", packed_fit[2] > relaxed_fit[2],
          f"{packed_fit[2]:.2f} vs {relaxed_fit[2]:.2f}")

    relaxed = recall(store, *WESTLAKE, limit=30,
                     profile={"pace": "relaxed", "budget_level": "high", "companion": "solo"})
    packed = recall(store, *WESTLAKE, limit=30,
                    profile={"pace": "packed", "budget_level": "high", "companion": "solo"})
    show("场景 2c：紧凑节奏（规则适配分参与排序）", packed)
    relaxed_rule = {c["poi_id"]: c["routes"]["rule"] for c in relaxed["candidates"]}
    packed_rule = {c["poi_id"]: c["routes"]["rule"] for c in packed["candidates"]}
    common = set(relaxed_rule) & set(packed_rule)
    pace_changed = any(abs(relaxed_rule[p] - packed_rule[p]) > 1e-4 for p in common)
    check("pace 改变规则适配分", pace_changed, f"共同候选 {len(common)} 个")

    l1_arr = store.poi["category_l1"].fillna("").to_numpy()
    l3_arr = store.poi["category_l3"].fillna("").to_numpy()
    ce = store.cost_estimate
    food_mask = l1_arr == "餐饮服务"
    park_mask = (l1_arr == "风景名胜") & np.array([x.startswith("公园") for x in l3_arr])
    stay_mask = l1_arr == "住宿服务"
    free_mask = np.isin(l1_arr, ["购物服务", "科教文化服务"])
    check("餐饮成本均有估算", bool((ce[food_mask] > 0).all()), f"均值 {ce[food_mask].mean():.1f} 元")
    check("公园门票先验为 0", bool((ce[park_mask] == 0).all()), f"{int(park_mask.sum())} 条")
    check("住宿成本按档估算",
          bool((ce[stay_mask] > 0).all() and ce[stay_mask].min() >= 120
               and ce[stay_mask].max() <= 600),
          f"均值 {ce[stay_mask].mean():.1f} 元，区间 {ce[stay_mask].min():.0f}~{ce[stay_mask].max():.0f}")
    check("购物/科教不计必需成本", bool((ce[free_mask] == 0).all()), f"{int(free_mask.sum())} 条")
    check("候选带成本估算", all("cost_estimate" in c for c in base["candidates"]))

    # TD-40 停留时长先验：住宿 0，其余按类别分档
    se = store.stay_estimate
    check("住宿停留时长为 0", bool((se[stay_mask] == 0).all()), f"{int(stay_mask.sum())} 条")
    check("餐饮停留时长在 30~75", bool(se[food_mask].min() >= 30 and se[food_mask].max() <= 75),
          f"{se[food_mask].min():.0f}~{se[food_mask].max():.0f} 分钟")
    park_square = (l1_arr == "风景名胜") & np.array([x.startswith("公园广场") for x in l3_arr])
    check("公园广场长键优先命中 45", bool(park_square.any() and (se[park_square] == 45).all()),
          f"{int(park_square.sum())} 条")
    check("候选带停留时长", all(int(c["stay_minutes"]) >= 0 for c in base["candidates"]))

    low = recall(store, *WESTLAKE, limit=30,
                 profile={"pace": "moderate", "budget_level": "low", "companion": "solo"})
    high = recall(store, *WESTLAKE, limit=30,
                  profile={"pace": "moderate", "budget_level": "high", "companion": "solo"})
    low_rule = {c["poi_id"]: c["routes"]["rule"] for c in low["candidates"]}
    high_rule = {c["poi_id"]: c["routes"]["rule"] for c in high["candidates"]}
    both = set(low_rule) & set(high_rule)
    budget_changed = any(abs(low_rule[p] - high_rule[p]) > 1e-4 for p in both)
    check("预算档位改变规则适配分", budget_changed, f"共同候选 {len(both)} 个")

    custom = recall(store, *WESTLAKE, limit=30,
                    profile={"pace": "moderate", "budget_level": "low", "companion": "solo",
                             "budget_amount": 2000.0})
    check("具体金额覆盖档位映射", custom["route_stats"]["daily_budget"] == 2000.0,
          f"daily_budget={custom['route_stats']['daily_budget']}")
    custom_rule = {c["poi_id"]: c["routes"]["rule"] for c in custom["candidates"]}
    overlap = set(custom_rule) & set(low_rule)
    check("覆盖预算改变适配分", any(abs(custom_rule[p] - low_rule[p]) > 1e-4 for p in overlap),
          f"共同候选 {len(overlap)} 个")

    opened = recall(store, *WESTLAKE, limit=10, open_now_filter=True)
    show("场景 2b：现在出发（只排除真实时段已关门）", opened)
    check("营业过滤已生效", opened["route_stats"].get("open_now_filter") is True)
    # 深夜全城打烊时算法会主动放宽过滤（open_relaxed），此时出现关门店是预期行为
    open_relaxed = opened["route_stats"].get("open_relaxed") is True
    check("不出现真实时段已关门的 POI（全城打烊时允许放宽）",
          open_relaxed or all(not (c["hours_source"] == "real" and not c["open_now"])
                              for c in opened["candidates"]),
          "open_relaxed=True" if open_relaxed else "无")

    no_stay = recall(store, *WESTLAKE, limit=10, max_stay=0)
    check("max_stay=0 时排除住宿",
          all(c["category_l1"] != "住宿服务" for c in no_stay["candidates"]))

    food_only = recall(store, *WESTLAKE, limit=10, category="餐饮服务")
    show("场景 2d：首页分类 tab 只看餐饮", food_only)
    check("category 过滤生效",
          bool(food_only["candidates"])
          and all(c["category_l1"] == "餐饮服务" for c in food_only["candidates"]))
    check("category 写入路由统计", food_only["route_stats"].get("category") == "餐饮服务")

    excluded = [c["poi_id"] for c in base["candidates"][:3]]
    after = recall(store, *WESTLAKE, limit=10, exclude_poi_ids=excluded)
    show("场景 3：排除场景 1 的前 3 个 POI", after)
    check("排除生效", not ({c["poi_id"] for c in after["candidates"]} & set(excluded)))

    far = recall(store, 119.72, 30.23, limit=5)  # 临安方向，远离市区
    show("场景 4：远离市区的坐标（降级城市热门）", far)
    check("超出覆盖范围触发兜底", far["route_stats"].get("fallback") is True)
    check("兜底仍返回结果", len(far["candidates"]) > 0)
    # 规则路权重最低（0.20），能否排到第一取决于当天数据分布，不适合断言「前 N 条里必须出现」。
    # 这里直接覆盖 _reason 的四个规则分支；规则是否真正参与排序由上面的「规则路不再是常数」保证。
    reason_row = pd.Series({"category_l1": "风景名胜", "rating": 4.5})
    rule_reasons = {
        "价格符合你的预算": _reason("rule", "budget", "solo", "moderate", reason_row, 1000, False, True),
        "适合家庭出行": _reason("rule", "companion", "family", "moderate", reason_row, 1000, False, True),
        "适合轻松节奏": _reason("rule", "pace", "solo", "relaxed", reason_row, 1000, False, True),
        "现在营业中": _reason("rule", "open", "solo", "moderate", reason_row, 1000, False, True),
    }
    check("规则适配分能成为主因",
          all(expected == actual for expected, actual in rule_reasons.items()),
          "、".join(rule_reasons.values()))

    empty = recall(store, *WESTLAKE, limit=10, exclude_poi_ids=[c["poi_id"] for c in base["candidates"]],
                   interests={}, profile={"companion": "solo", "budget_level": "high"})
    check("空兴趣 + 排除全部仍能返回", len(empty["candidates"]) > 0)

    tiny = recall(store, *WESTLAKE, limit=1)
    check("limit=1 正确", len(tiny["candidates"]) == 1)

    print()
    if FAILS:
        print(f"失败 {len(FAILS)} 项：{FAILS}")
        sys.exit(1)
    print("全部通过")


if __name__ == "__main__":
    main()
