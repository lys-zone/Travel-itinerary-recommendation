"""交通估算冒烟测试（TD-35）。

用法：
    cd algo
    python smoke_travel.py
"""

from __future__ import annotations

import sys

import pymysql

from config import db_conf
from travel import (DEFAULT_MODE, MODE_LABEL, MODE_PARAMS, SAME_SPOT_M, WALK_MAX_M,
                    Leg, TravelEstimator, estimate_leg, pick_mode)

WESTLAKE = (120.1450, 30.2450)      # 西湖
WULIN = (120.1636, 30.2767)         # 武林广场
LINPING = (120.2997, 30.4197)       # 临平
FUTURE_TECH = (119.9900, 30.2800)   # 未来科技城
SHANGHAI = (121.4737, 31.2304)      # 上海人民广场，用于跨城边界
FAILS: list[str] = []


def check(name: str, cond: bool, detail: str = "") -> None:
    print(f"  [{'OK' if cond else 'FAIL'}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        FAILS.append(name)


def sample_pois(limit: int = 3) -> list[tuple[int, str, float, float]]:
    conn = pymysql.connect(**db_conf())
    try:
        cur = conn.cursor()
        cur.execute(
            "SELECT id, name, lng, lat FROM poi WHERE plannable=1 AND category_l1=%s "
            "ORDER BY rating DESC LIMIT %s",
            ("风景名胜", limit),
        )
        return [(int(r[0]), r[1], float(r[2]), float(r[3])) for r in cur.fetchall()]
    finally:
        conn.close()


def main() -> None:
    print("场景 1：先验参数与公式")
    for mode, p in MODE_PARAMS.items():
        print(f"  {MODE_LABEL[mode]:6s} 绕路 {p['detour']:.2f} 速度 {p['speed']:.1f}km/h "
              f"固定 {p['fixed_min']}min 起步 {p['base_fare']:.1f}元")
    leg = estimate_leg(*WESTLAKE, *WULIN, mode="driving")
    print(f"  西湖→武林广场 打车：路网 {leg.distance_m}m，{leg.minutes} 分钟，{leg.cost} 元")
    check("打车距离含绕路系数", 4000 < leg.distance_m < 8000, f"{leg.distance_m}m")
    check("打车费用符合起步价+里程", 15.0 <= leg.cost <= 25.0, f"{leg.cost} 元")
    check("打车耗时含等车固定值", leg.minutes >= 6, f"{leg.minutes} 分钟")

    print("\n场景 2：同一地点与边界")
    same = estimate_leg(*WESTLAKE, *WESTLAKE)
    check("同一点不计交通", same == Leg(0, 0, 0.0, DEFAULT_MODE), str(same))
    near = estimate_leg(WESTLAKE[0], WESTLAKE[1], WESTLAKE[0] + 0.0001, WESTLAKE[1])
    check(f"小于 {SAME_SPOT_M:.0f}m 视为同一地点", near.distance_m == 0 and near.cost == 0.0,
          f"{near.distance_m}m / {near.cost} 元")
    try:
        estimate_leg(*WESTLAKE, *WULIN, mode="flight")
        check("非法出行方式抛错", False)
    except ValueError:
        check("非法出行方式抛错", True)

    print("\n场景 3：出行方式选择")
    check(f"≤{WALK_MAX_M:.0f}m 选步行", pick_mode(800) == "walk")
    check(f">{WALK_MAX_M:.0f}m 选打车", pick_mode(5000) == "driving")

    print("\n场景 4：三种方式对比（西湖→武林广场）")
    legs = {m: estimate_leg(*WESTLAKE, *WULIN, mode=m) for m in MODE_PARAMS}
    for m, x in legs.items():
        print(f"  {MODE_LABEL[m]:6s} {x.minutes:>3d} 分钟  {x.cost:>6.1f} 元")
    check("步行最便宜", legs["walk"].cost < legs["transit"].cost < legs["driving"].cost)
    check("打车最快", legs["driving"].minutes < legs["walk"].minutes)

    print("\n场景 5：单调性（距离越远，不更便宜也不更快）")
    points = [WESTLAKE, WULIN, (120.20, 30.30), (120.30, 30.40), (120.50, 30.60)]
    pairs = [(a, b) for i, a in enumerate(points) for b in points[i + 1:]]
    pairs.sort(key=lambda ab: estimate_leg(*ab[0], *ab[1]).distance_m)
    last_m = last_c = 0
    ok = True
    for a, b in pairs:
        x = estimate_leg(*a, *b)
        if x.minutes < last_m or x.cost < last_c:
            ok = False
            break
        last_m, last_c = x.minutes, x.cost
    check("时间与费用随距离单调不减", ok, f"{len(pairs)} 对")

    print("\n场景 6：长距离边界（模型按城区通勤标定，>30km 仅验不崩）")
    far = estimate_leg(*LINPING, *FUTURE_TECH, mode="driving")
    print(f"  临平→未来科技城 打车：{far.distance_m / 1000:.1f}km，{far.minutes} 分钟，{far.cost} 元")
    check("同城远距离在 30~60km", 30_000 < far.distance_m < 60_000, f"{far.distance_m}m")
    check("同城远距离耗时不溢出", 60 < far.minutes < 200, f"{far.minutes} 分钟")
    out = estimate_leg(*WESTLAKE, *SHANGHAI, mode="driving")
    print(f"  杭州→上海 打车：{out.distance_m / 1000:.0f}km，{out.minutes} 分钟（超出适用区间）")
    check("跨城输入不抛错且数值有限", out.distance_m > 0 and 0 < out.minutes < 2000,
          f"{out.minutes} 分钟")

    print("\n场景 7：估算器缓存")
    est = TravelEstimator()
    a = est.leg(1, *WESTLAKE, 2, *WULIN)
    b = est.leg(1, *WESTLAKE, 2, *WULIN)
    st = est.stats()
    check("重复请求命中缓存", st["hits"] == 1 and st["misses"] == 1 and a is b, str(st))
    rev = est.leg(2, *WULIN, 1, *WESTLAKE)
    check("反向边独立计算", est.stats()["misses"] == 2, str(est.stats()))
    check("反向距离与正向一致（球面估算对称）", rev.distance_m == a.distance_m,
          f"{rev.distance_m}m")
    check("缓存命中率可统计", est.stats()["hit_rate"] == round(1 / 3, 3), str(est.stats()))

    print("\n场景 8：真实 POI 两两配对")
    pois = sample_pois(3)
    for pid, name, lng, lat in pois:
        print(f"  #{pid} {name[:18]}")
    est2 = TravelEstimator()
    legs2 = []
    for i, (pid_a, _, lng_a, lat_a) in enumerate(pois):
        for pid_b, _, lng_b, lat_b in pois[i + 1:]:
            x = est2.leg(pid_a, lng_a, lat_a, pid_b, lng_b, lat_b)
            legs2.append(x)
            print(f"    {pid_a}->{pid_b}: {x.distance_m}m / {x.minutes}min / {x.cost}元")
    check("真实 POI 均产生有效路段", all(x.distance_m > 0 and x.minutes > 0 for x in legs2),
          f"{len(legs2)} 段")
    check("路段费用非负", all(x.cost >= 0 for x in legs2))
    check("估算规模可接受", est2.stats()["misses"] == len(legs2), str(est2.stats()))

    print()
    if FAILS:
        print(f"失败 {len(FAILS)} 项：{FAILS}")
        sys.exit(1)
    print("全部通过")


if __name__ == "__main__":
    main()
