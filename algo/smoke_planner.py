"""行程规划冒烟测试（S5-4：初始解 + 时间轴 + 住宿锚点）。

用法：
    cd algo
    python smoke_planner.py
"""

from __future__ import annotations

import sys
from datetime import date

from features import FeatureStore
from planner import (DAY_START_MIN, LODGING_EARLIEST, MAX_WAIT_MIN, MEAL_WINDOWS,
                     PACE_MAX_POIS, PlanParams, Planner, Stop, plan)

START = (120.1550, 30.2740)  # 武林广场
FAILS: list[str] = []


def check(name: str, cond: bool, detail: str = "") -> None:
    print(f"  [{'OK' if cond else 'FAIL'}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        FAILS.append(name)


def to_min(hhmm: str) -> int:
    h, m = hhmm.split(":")
    return int(h) * 60 + int(m)


def base_params(**kw) -> PlanParams:
    opts = dict(start_lng=START[0], start_lat=START[1], days=3, pace="moderate",
                budget_level="medium", interests={"风景名胜": 1.0, "餐饮服务": 0.8},
                companion="couple", start_date=date(2026, 12, 1))
    opts.update(kw)
    return PlanParams(**opts)


def show(res: dict) -> None:
    s = res["summary"]
    print(f"  可行={s['feasible']} 点位={s['total_pois']} 花费={s['total_cost']}元 "
          f"交通={s['total_travel_minutes']}min 目标={s['objective']}")
    for d in res["days"]:
        names = " → ".join(x["name"][:10] for x in d["items"])
        print(f"    D{d['day_index']} 花费 {d['cost']:.0f}：{names}")


def main() -> None:
    store = FeatureStore()
    store.load()

    print("场景 1：3 天 2 晚标准行程")
    res = plan(store, base_params())
    show(res)
    s = res["summary"]
    check("每天都有行程", all(d["items"] for d in res["days"]))
    check("天数与晚数正确", s["days"] == 3 and s["nights"] == 2)
    lodging = [x for d in res["days"] for x in d["items"] if x["item_type"] == "lodging"]
    check("每晚 1 个住宿点", len(lodging) == 2, f"{len(lodging)} 条")
    check("住宿挂在对应天末尾",
          all(d["items"][-1]["item_type"] == "lodging" for d in res["days"][:2]))
    check("相邻日复用同一酒店（距离近）",
          lodging[0]["poi_id"] == lodging[1]["poi_id"],
          f"{lodging[0]['poi_id']} / {lodging[1]['poi_id']}")

    print("\n场景 2：时间轴与时间窗")
    p = base_params()
    day_start, day_end = p.resolved_window()
    ok_window = True
    ok_order = True
    for d in res["days"]:
        play = [x for x in d["items"] if x["item_type"] != "lodging"]
        times = [to_min(x["arrive_time"]) for x in play]
        if times != sorted(times):
            ok_order = False
        for x in play:
            if to_min(x["arrive_time"]) < day_start or to_min(x["leave_time"]) > day_end:
                ok_window = False
    check("同一天到达时间单调递增", ok_order)
    check(f"游玩时间落在 {day_start//60:02d}:00-{day_end//60:02d}:00", ok_window)
    check("住宿不早于 17:30 入住",
          all(to_min(x["arrive_time"]) >= LODGING_EARLIEST for x in lodging))

    print("\n场景 3：餐饮时段")
    meals = [x for d in res["days"] for x in d["items"] if x["item_type"] == "meal"]
    lunch = [x for x in meals if to_min(x["arrive_time"]) < MEAL_WINDOWS[1][0]]
    dinner = [x for x in meals if to_min(x["arrive_time"]) >= MEAL_WINDOWS[1][0]]
    print(f"  午餐 {len(lunch)} 个、晚餐 {len(dinner)} 个")
    check("每天至少一顿饭", len(meals) >= len(res["days"]), f"{len(meals)} 顿")
    check("午餐落在 11:00-14:00",
          all(600 <= to_min(x["arrive_time"]) <= 840 for x in lunch))
    check("晚餐落在 17:00-20:30",
          all(1020 <= to_min(x["arrive_time"]) <= 1230 for x in dinner))
    check("一天内不重复同一时段", all(
        len([to_min(x["arrive_time"]) < MEAL_WINDOWS[1][0] for x in d["items"]
             if x["item_type"] == "meal"])
        == len({to_min(x["arrive_time"]) < MEAL_WINDOWS[1][0] for x in d["items"]
                if x["item_type"] == "meal"})
        for d in res["days"]))

    print("\n场景 4：每日上限与预算")
    counts = [sum(1 for x in d["items"] if x["item_type"] != "meal"
                  and x["item_type"] != "lodging") for d in res["days"]]
    check(f"景点数 ≤ {PACE_MAX_POIS['moderate']}",
          all(c <= PACE_MAX_POIS["moderate"] for c in counts), str(counts))
    check("每天花费不超日预算",
          all(d["cost"] <= p.resolved_daily_budget() + 1e-6 for d in res["days"]),
          f"日预算 {p.resolved_daily_budget():.0f}")

    print("\n场景 5：自定义时间窗")
    custom = plan(store, base_params(day_start=8 * 60, day_end=19 * 60))
    first = min(to_min(x["arrive_time"]) for x in custom["days"][0]["items"])
    last = max(to_min(x["leave_time"]) for d in custom["days"] for x in d["items"]
               if x["item_type"] != "lodging")
    print(f"  首条 {first} 分、末条 {last} 分（自定义 480-1140）")
    check("自定义开始时间生效", first >= 480 and first < DAY_START_MIN)
    check("自定义结束时间生效", last <= 1140)

    print("\n场景 6：预算三种口径")
    r1 = plan(store, base_params(daily_budget=800))
    check("日预算优先", r1["params"]["daily_budget"] == 800.0, str(r1["params"]["daily_budget"]))
    r2 = plan(store, base_params(budget_amount=3000))
    check("总预算按天均摊", r2["params"]["daily_budget"] == 1000.0, str(r2["params"]["daily_budget"]))
    r3 = plan(store, base_params(budget_level="low", daily_budget=300))
    check("低日预算下不超支",
          all(d["cost"] <= 300 + 1e-6 for d in r3["days"]),
          f"各天 {[round(d['cost']) for d in r3['days']]}")

    print("\n场景 7：节奏影响点位上限")
    relaxed = plan(store, base_params(pace="relaxed"))
    packed = plan(store, base_params(pace="packed"))
    n_relaxed = sum(1 for d in relaxed["days"] for x in d["items"]
                    if x["item_type"] not in ("meal", "lodging"))
    n_packed = sum(1 for d in packed["days"] for x in d["items"]
                   if x["item_type"] not in ("meal", "lodging"))
    print(f"  轻松 {n_relaxed} 个景点、紧凑 {n_packed} 个景点")
    check("紧凑节奏景点数不少于轻松", n_packed >= n_relaxed)
    check(f"轻松节奏单日不超 {PACE_MAX_POIS['relaxed']} 个",
          all(sum(1 for x in d["items"] if x["item_type"] not in ("meal", "lodging"))
              <= PACE_MAX_POIS["relaxed"] for d in relaxed["days"]))

    def avg_stay(result: dict) -> float:
        values = [x["stay_minutes"] for d in result["days"] for x in d["items"]
                  if x["item_type"] not in ("meal", "lodging")]
        return sum(values) / len(values) if values else 0.0

    stay_relaxed, stay_packed = avg_stay(relaxed), avg_stay(packed)
    print(f"  平均停留：轻松 {stay_relaxed:.0f} 分、紧凑 {stay_packed:.0f} 分")
    check("轻松节奏停留更长（TD-44）", stay_relaxed > stay_packed,
          f"{stay_relaxed:.0f} vs {stay_packed:.0f}")

    print("\n场景 8：单日行程")
    one = plan(store, base_params(days=1, pace="moderate"))
    check("1 天行程可行", one["summary"]["feasible"] and one["days"][0]["items"])
    check("1 天不安排住宿", one["summary"]["nights"] == 0
          and not any(x["item_type"] == "lodging" for x in one["days"][0]["items"]))

    print("\n场景 9：次日起点衔接")
    day2 = res["days"][1]
    first_item = day2["items"][0]
    hotel1 = res["days"][0]["items"][-1]["poi_id"]
    check("第 2 天从第 1 晚酒店出发", first_item["from_poi_id"] == hotel1,
          f"from={first_item['from_poi_id']} hotel={hotel1}")
    check("首段交通时间与距离非负",
          all(x["travel_minutes"] >= 0 and x["travel_distance_m"] >= 0
              for d in res["days"] for x in d["items"]))

    print("\n场景 10：住宿偏好（人工酒店池，验证 DP 逻辑）")
    pool = [
        Stop(1, "近贵", "住宿服务", "宾馆酒店", 120.150, 30.270, 0, 300.0, 4.5, item_type="lodging"),
        Stop(2, "近便宜", "住宿服务", "宾馆酒店", 120.151, 30.271, 0, 150.0, 4.5, item_type="lodging"),
        Stop(3, "远便宜", "住宿服务", "宾馆酒店", 120.350, 30.270, 0, 150.0, 4.5, item_type="lodging"),
    ]
    ends = [(0, 120.150, 30.270), (0, 120.350, 30.270)]  # 两晚末点相距 20km
    picks = {}
    for pref in ("reuse", "auto", "cheap"):
        pl = Planner(store, base_params(lodging_preference=pref, days=2))
        picks[pref] = [h.name for h in pl._select_lodging_dp(ends, 2, pool)[0]]
    print(f"  reuse={picks['reuse']} auto={picks['auto']} cheap={picks['cheap']}")
    check("少搬行李优先不换店", picks["reuse"][0] == picks["reuse"][1])
    check("价格优先愿意换店", picks["cheap"][0] != picks["cheap"][1])
    check("偏好参数进入快照", plan(store, base_params(lodging_preference="cheap"))
          ["params"]["lodging_preference"] == "cheap")

    print("\n场景 11：必去点位（硬约束）")
    poi = store.poi
    cand = poi[(poi["category_l1"] == "风景名胜") & (poi["plannable"] == 1)]
    must = [int(x) for x in cand.nlargest(3, "rating")["id"]]
    r = plan(store, base_params(must_visit_ids=must))
    placed = {x["poi_id"] for d in r["days"] for x in d["items"]}
    print(f"  指定 {must}，unmet={r['summary']['unmet_must_visit']}")
    check("必去点全部排入", all(m in placed for m in must))
    check("必去点未满足时 summary 为空", r["summary"]["unmet_must_visit"] == [])

    narrow = plan(store, base_params(
        days=1, pace="relaxed", budget_level="low", max_pois=1,
        must_visit_ids=must, day_start=9 * 60, day_end=11 * 60))
    print(f"  短时间窗 + 3 个必去点：unmet={narrow['summary']['unmet_must_visit']}")
    check("无法满足时明确报告 unmet", len(narrow["summary"]["unmet_must_visit"]) > 0)
    check("无法满足时 feasible=False", narrow["summary"]["feasible"] is False)

    must5 = [int(x) for x in cand.nlargest(5, "rating")["id"]]
    multi = plan(store, base_params(days=2, pace="relaxed", max_pois=2,
                                    must_visit_ids=must5))
    placed5 = {x["poi_id"] for d in multi["days"] for x in d["items"]}
    print(f"  2 天 5 个必去点：unmet={multi['summary']['unmet_must_visit']}")
    check("跨天补救让分散必去点全部排入", all(m in placed5 for m in must5))

    print("\n场景 11b：按天指定必去点")
    pin = [int(x) for x in cand.nlargest(2, "rating")["id"]]
    pinned = plan(store, base_params(days=3, must_visit_by_day=[[pin[0]], [pin[1]]]))
    day_of = {x["poi_id"]: d["day_index"] for d in pinned["days"] for x in d["items"]}
    print(f"  锁定 D1={pin[0]} D2={pin[1]}，实际 {day_of.get(pin[0])}/{day_of.get(pin[1])}")
    check("按天必去点落在指定天",
          day_of.get(pin[0]) == 1 and day_of.get(pin[1]) == 2)
    check("按天必去点进入参数快照",
          pinned["params"]["must_visit_by_day"][0] == [pin[0]]
          and pinned["params"]["must_visit_by_day"][1] == [pin[1]])

    print("\n场景 12：指定酒店")
    hotel_row = poi[(poi["category_l1"] == "住宿服务") & (poi["plannable"] == 1)].nlargest(
        1, "rating_filled")
    hid = int(hotel_row["id"].iloc[0])
    r2 = plan(store, base_params(lodging_poi_id=hid))
    hotels = [x for d in r2["days"] for x in d["items"] if x["item_type"] == "lodging"]
    print(f"  指定酒店 {hid}，实际 {[h['poi_id'] for h in hotels]}")
    check("每晚固定用户指定酒店", all(h["poi_id"] == hid for h in hotels))
    check("次日起点 = 指定酒店", r2["days"][1]["items"][0]["from_poi_id"] == hid)
    check("指定酒店进入快照", r2["params"]["lodging_poi_id"] == hid)

    print()
    if FAILS:
        print(f"失败 {len(FAILS)} 项：{FAILS}")
        sys.exit(1)
    print("全部通过")


if __name__ == "__main__":
    main()
