"""ALNS 行程求解冒烟测试（TD-45）。

用法：
    cd algo
    python smoke_alns.py
"""

from __future__ import annotations

import sys
from datetime import date

from alns import alns_plan
from features import FeatureStore
from planner import MEAL_WINDOWS, LODGING_EARLIEST, PlanParams, plan

START = (120.1550, 30.2740)
FAILS: list[str] = []


def check(name: str, cond: bool, detail: str = "") -> None:
    print(f"  [{'OK' if cond else 'FAIL'}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        FAILS.append(name)


def to_min(hhmm: str) -> int:
    h, m = hhmm.split(":")
    return int(h) * 60 + int(m)


def base(**kw) -> PlanParams:
    opts = dict(start_lng=START[0], start_lat=START[1], days=3, pace="moderate",
                budget_level="medium", interests={"风景名胜": 1.0, "餐饮服务": 0.8},
                companion="couple", start_date=date(2026, 12, 1))
    opts.update(kw)
    return PlanParams(**opts)


def main() -> None:
    store = FeatureStore()
    store.load()
    p = base()

    print("场景 1：ALNS 与贪心基线对比（300 迭代）")
    greedy = plan(store, p)
    alns = alns_plan(store, p, iterations=300)
    info = alns["alns"]
    print(f"  贪心：score={greedy['summary']['total_score']} "
          f"util={greedy['summary']['time_utilization']} obj={greedy['summary']['objective']}")
    print(f"  ALNS：score={alns['summary']['total_score']} "
          f"util={alns['summary']['time_utilization']} obj={alns['summary']['objective']} "
          f"耗时 {info['seconds']}s")
    check("ALNS 目标不低于贪心",
          alns["summary"]["objective"] >= greedy["summary"]["objective"] - 1e-6,
          f"{greedy['summary']['objective']} -> {alns['summary']['objective']}")
    check("ALNS 内部优于初始解", info["best_objective"] > info["init_objective"],
          f"{info['init_objective']} -> {info['best_objective']}")
    check("求解耗时 < 60s", info["seconds"] < 60, f"{info['seconds']}s")

    print("\n场景 2：可行性")
    s = alns["summary"]
    check("三天的都有行程", all(d["items"] for d in alns["days"]))
    check("无超预算日", s["over_budget_days"] == [], str(s["over_budget_days"]))
    check("总花费不超总预算", s["total_cost"] <= s["budget_per_day"] * s["days"] + 1e-6,
          f"{s['total_cost']} / {s['budget_per_day'] * s['days']}")
    ok_window = True
    for d in alns["days"]:
        for x in d["items"]:
            if x["item_type"] == "lodging":
                continue
            if to_min(x["arrive_time"]) < 540 or to_min(x["leave_time"]) > 1260:
                ok_window = False
    check("游玩时间落在 09:00-21:00", ok_window)
    # 住宿允许跨天复用同一酒店（TD-34），只校验游玩/餐饮点位不重复
    all_ids = [x["poi_id"] for d in alns["days"] for x in d["items"]
               if x["item_type"] != "lodging"]
    check("无重复 POI（修复算子不重复插入）", len(all_ids) == len(set(all_ids)),
          f"{len(all_ids)} 条 / {len(set(all_ids))} 个点位")

    print("\n场景 3：餐饮与住宿规则不被搜索破坏")
    meals = [x for d in alns["days"] for x in d["items"] if x["item_type"] == "meal"]
    check("每天至少一顿饭",
          all(any(x["item_type"] == "meal" for x in d["items"]) for d in alns["days"]),
          f"{len(meals)} 顿")
    check("午餐在 11-14", all(600 <= to_min(x["arrive_time"]) <= 840
                              for x in meals if to_min(x["arrive_time"]) < MEAL_WINDOWS[1][0]))
    check("晚餐在 17-20:30", all(1020 <= to_min(x["arrive_time"]) <= 1230
                                 for x in meals if to_min(x["arrive_time"]) >= MEAL_WINDOWS[1][0]))
    hotels = [x for d in alns["days"] for x in d["items"] if x["item_type"] == "lodging"]
    check("每晚 1 个住宿点", len(hotels) == s["nights"], f"{len(hotels)} 条")
    check("住宿不早于 17:30", all(to_min(x["arrive_time"]) >= LODGING_EARLIEST for x in hotels))
    check("次日从酒店出发",
          alns["days"][1]["items"][0]["from_poi_id"] == hotels[0]["poi_id"])

    print("\n场景 4：可复现性与迭代收益")
    again = alns_plan(store, p, iterations=300, seed=42)
    check("同 seed 结果一致",
          abs(again["summary"]["objective"] - alns["summary"]["objective"]) < 1e-6,
          f"{again['summary']['objective']} / {alns['summary']['objective']}")
    short = alns_plan(store, p, iterations=30)
    check("更多迭代不劣于少量迭代",
          alns["alns"]["best_objective"] >= short["alns"]["best_objective"] - 0.05,
          f"30->{short['alns']['best_objective']}, 300->{alns['alns']['best_objective']}")

    print("\n场景 5：算子覆盖")
    check("4 个破坏算子均被使用", all(v > 0 for v in info["destroy_use"].values()),
          str(info["destroy_use"]))
    check("4 个修复算子均被使用", all(v > 0 for v in info["repair_use"].values()),
          str(info["repair_use"]))

    print("\n场景 6：其他规模")
    one = alns_plan(store, base(days=1), iterations=100)
    check("1 天行程可行", one["summary"]["feasible"] and one["days"][0]["items"])
    check("1 天不安排住宿", one["summary"]["nights"] == 0)

    low = alns_plan(store, base(budget_level="low", daily_budget=300), iterations=100)
    check("低预算下仍可行", low["summary"]["feasible"], str(low["summary"]["over_budget_days"]))

    five = alns_plan(store, base(days=5), iterations=100)
    check("5 天行程可行", five["summary"]["feasible"] and five["summary"]["days"] == 5,
          f"点位 {five['summary']['total_pois']}")
    check("5 天安排 4 晚住宿", five["summary"]["nights"] == 4)

    print("\n场景 7：必去点在 ALNS 中不被破坏")
    poi = store.poi
    cand = poi[(poi["category_l1"] == "风景名胜") & (poi["plannable"] == 1)]
    must = [int(x) for x in cand.nlargest(3, "rating")["id"]]
    keep = alns_plan(store, base(must_visit_ids=must), iterations=150)
    placed = {x["poi_id"] for d in keep["days"] for x in d["items"]}
    print(f"  指定 {must}，unmet={keep['summary']['unmet_must_visit']}")
    check("ALNS 后必去点全部保留", all(m in placed for m in must))
    check("ALNS 报告 unmet 为空", keep["summary"]["unmet_must_visit"] == [])

    print()
    if FAILS:
        print(f"失败 {len(FAILS)} 项：{FAILS}")
        sys.exit(1)
    print("全部通过")


if __name__ == "__main__":
    main()
