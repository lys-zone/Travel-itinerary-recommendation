"""行程规划算法对比实验（TD-45）。

用法：
    python scripts/eval_itinerary.py
    python scripts/eval_itinerary.py --iters 300 --seeds 5

对比方法：
    Baseline-1  贪心：地理聚类 + 最便宜插入（planner.py）
    Baseline-2  纯 TSP：只看交通，每天最近邻取点，不考虑收益与时间窗
    Ours        ALNS：4 破坏 + 3 修复 + 模拟退火（alns.py，多 seed 取均值±标准差）

指标：
    收益 score：可行天的综合分合计（不可行天计 0）
    可行率：整条行程所有天均通过时间窗/营业时间/预算校验的比例
    利用率：有效游玩时长 / 可用时间
    日交通：可行天的平均城内交通分钟
    耗时：单次求解秒数

输出：data/eval/itinerary_eval_{timestamp}.json 与控制台表格（可直接进论文）。
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
import time
from datetime import date, datetime, timedelta
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "algo"))

from alns import alns_plan  # noqa: E402
from features import FeatureStore  # noqa: E402
from geo import haversine_m  # noqa: E402
from planner import PlanParams, Planner, plan as greedy_plan  # noqa: E402

OUT_DIR = ROOT / "data" / "eval"
START = (120.1550, 30.2740)

SCENARIOS = [
    ("3天-适中-medium", dict(days=3, pace="moderate", budget_level="medium")),
    ("5天-适中-medium", dict(days=5, pace="moderate", budget_level="medium")),
    ("3天-轻松-medium", dict(days=3, pace="relaxed", budget_level="medium")),
    ("3天-紧凑-medium", dict(days=3, pace="packed", budget_level="medium")),
    ("3天-适中-low", dict(days=3, pace="moderate", budget_level="low", daily_budget=300)),
]


def params_of(opts: dict) -> PlanParams:
    base = dict(start_lng=START[0], start_lat=START[1],
                interests={"风景名胜": 1.0, "餐饮服务": 0.8},
                companion="couple", start_date=date(2026, 12, 1))
    base.update(opts)
    return PlanParams(**base)


def summarise(days: list[dict], seconds: float, window: int,
              weights: tuple[float, float, float]) -> dict:
    """把逐天结果压成指标；不可行的天不计收益。

    目标值与算法内部口径一致：score − λ·Σ交通 − μ·Σ花费 + ν·利用率，
    三种方法用同一组权重计算，避免"ALNS 收益低但目标高"的误读。
    """
    lam, mu, nu = weights
    play_days = [d for d in days if d.get("items")]
    score = sum(d.get("score", 0.0) for d in play_days)
    travel = sum(d.get("travel_minutes", 0) for d in play_days)
    cost = sum(d.get("cost", 0.0) for d in play_days)
    stay = sum(x["stay_minutes"] for d in play_days for x in d["items"])
    util = stay / (window * len(play_days)) if play_days else 0.0
    return {
        "feasible": len(play_days) == len(days) and bool(play_days),
        "score": round(score, 3),
        "util": round(util, 3),
        "travel_per_day": round(travel / len(play_days), 1) if play_days else 0.0,
        "cost": round(cost, 1),
        "objective": round(score - lam * travel - mu * cost + nu * util, 3),
        "seconds": round(seconds, 2),
    }


def run_tsp(store: FeatureStore, p: PlanParams) -> dict:
    """Baseline-2：每天从起点做最近邻，取满上限；不校验时间窗。"""
    t0 = time.time()
    pl = Planner(store, p)
    pool = pl.build_pool()
    buckets = pl._split_days(pool)
    days = []
    start, end = p.resolved_window()
    for d, bucket in enumerate(buckets):
        day_date = pl.start_date + timedelta(days=d)
        weekday = day_date.isoweekday() - 1
        cur = (0, p.start_lng, p.start_lat)
        seq, remain = [], list(bucket)
        while len(seq) < pl.max_pois and remain:
            nxt = min(remain, key=lambda s: float(
                haversine_m(cur[1], cur[2], s.lng, s.lat)))
            seq.append(nxt)
            remain.remove(nxt)
            cur = (nxt.poi_id, nxt.lng, nxt.lat)
        plan = pl._schedule(seq, weekday, (0, p.start_lng, p.start_lat), pl.daily_budget)
        days.append({
            "items": [] if plan is None else plan.items,
            "score": 0.0 if plan is None else plan.score,
            "travel_minutes": 0 if plan is None else plan.travel_minutes,
            "cost": 0.0 if plan is None else plan.cost,
        })
    return summarise(days, time.time() - t0, end - start, weights_of(p))


def weights_of(p: PlanParams) -> tuple[float, float, float]:
    return (p.travel_penalty_per_min, p.cost_penalty_per_yuan, p.util_weight)


def run_greedy(store: FeatureStore, p: PlanParams) -> dict:
    t0 = time.time()
    res = greedy_plan(store, p)
    start, end = p.resolved_window()
    return summarise(res["days"], time.time() - t0, end - start, weights_of(p))


def run_alns(store: FeatureStore, p: PlanParams, iters: int, seed: int) -> dict:
    t0 = time.time()
    res = alns_plan(store, p, iterations=iters, seed=seed)
    start, end = p.resolved_window()
    return summarise(res["days"], time.time() - t0, end - start, weights_of(p))


def agg(runs: list[dict]) -> dict:
    def mean(key):
        vals = [r[key] for r in runs]
        return round(statistics.fmean(vals), 3)

    def std(key):
        vals = [r[key] for r in runs]
        return round(statistics.pstdev(vals), 3) if len(vals) > 1 else 0.0

    return {
        "feasible_rate": round(sum(1 for r in runs if r["feasible"]) / len(runs), 3),
        "score_mean": mean("score"), "score_std": std("score"),
        "util_mean": mean("util"), "util_std": std("util"),
        "travel_mean": mean("travel_per_day"),
        "cost_mean": mean("cost"),
        "seconds_mean": mean("seconds"),
        "objective_mean": mean("objective"),
    }


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--iters", type=int, default=300)
    ap.add_argument("--seeds", type=int, default=5)
    args = ap.parse_args()

    store = FeatureStore()
    store.load()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    report = {"generated_at": datetime.now().isoformat(timespec="seconds"),
              "iterations": args.iters, "seeds": args.seeds, "scenarios": []}

    print(f"ALNS 迭代 {args.iters}，{args.seeds} 个随机种子\n")
    header = ("场景", "方法", "可行率", "收益", "目标值", "利用率", "日交通", "花费", "耗时s")
    for name, opts in SCENARIOS:
        p = params_of(opts)
        print(f"== {name} ==")
        print("  " + " | ".join(f"{h:>8}" if i else f"{h:>12}" for i, h in enumerate(header)))

        rows = []
        g = run_greedy(store, p)
        rows.append(("贪心", g))
        t = run_tsp(store, p)
        rows.append(("纯TSP", t))
        alns_runs = [run_alns(store, p, args.iters, seed=42 + i) for i in range(args.seeds)]
        a = agg(alns_runs)
        rows.append(("ALNS", a))

        for method, r in rows:
            if method == "ALNS":
                cell = (f"{r['feasible_rate']:>8.2f} | {r['score_mean']:>8.3f} | "
                        f"{r['objective_mean']:>8.3f} | {r['util_mean']:>8.3f} | "
                        f"{r['travel_mean']:>8.1f} | {r['cost_mean']:>8.0f} | "
                        f"{r['seconds_mean']:>8.2f}")
            else:
                cell = (f"{('1.00' if r['feasible'] else '0.00'):>8} | {r['score']:>8.3f} | "
                        f"{r['objective']:>8.3f} | {r['util']:>8.3f} | "
                        f"{r['travel_per_day']:>8.1f} | {r['cost']:>8.0f} | "
                        f"{r['seconds']:>8.2f}")
            print(f"  {method:>12} | {cell}")

        report["scenarios"].append({
            "name": name,
            "opts": opts,
            "greedy": g,
            "tsp": t,
            "alns": {
                "agg": a,
                "score_std": a["score_std"],
                "util_std": a["util_std"],
                "runs": alns_runs,
            },
        })
        print()

    path = OUT_DIR / f"itinerary_eval_{datetime.now().strftime('%Y%m%d_%H%M%S')}.json"
    path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"已保存：{path.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
