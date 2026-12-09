"""目标函数权重网格搜索（S5-9）。

目标函数（与《任务书》§4.4 一致）：
    f = Σscore − λ·Σtravel_min − μ·Σcost + ν·util

为什么要调：λ/μ/ν 自 S5-4 起是人工先验（0.01 / 0.002 / 1.5），从未验证。
三者量纲不同（score 每点 0~1、交通分钟、元、利用率 0~1），权重直接决定
"多跑 1 分钟 / 多花 1 元 / 多玩 10%"之间的兑换关系：
    λ=0.01 ⇒ 100 分钟交通 ≈ 1 个满分点位；μ=0.002 ⇒ 500 元 ≈ 1 个满分点位。

关键：改权重会改变搜索目标本身，不能拿各自的 objective 互相比。
本实验统一用 5 个与权重无关的指标评价，选择规则固定、可复现：
    1) 可行率 = 100%
    2) 日交通 ≤ 90 分钟（产品约束："一天路上别超过一个半小时"）
    3) 满足 1、2 的配置里取"日均收益"最高，并列取日花费更低

两阶段：
    stage1  粗网格（1 seed × 150 迭代）→ 排序筛前 5
    stage2  精测（5 seed × 200 迭代）→ 定稿并写入 JSON

用法：
    python scripts/tune_weights.py
    python scripts/tune_weights.py --stage2-top 3 --stage2-seeds 3
输出：data/eval/weights_tune_{timestamp}.json
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
import time
from datetime import date, datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "algo"))

from alns import alns_plan  # noqa: E402
from features import FeatureStore  # noqa: E402
from planner import PlanParams  # noqa: E402

OUT_DIR = ROOT / "data" / "eval"
START = (120.1550, 30.2740)

# 粗网格：λ 覆盖"更看重收益→更看重少跑路"，μ 含 0（检验花费惩罚是否必要），ν 含 0
LAMBDAS = (0.005, 0.01, 0.02, 0.04)
MUS = (0.0, 0.001, 0.002, 0.005)
NUS = (0.75, 1.5, 3.0)

SCENARIOS = [
    ("3天-适中", dict(days=3)),
    ("5天-适中", dict(days=5)),
    ("3天-紧凑", dict(days=3, pace="packed")),
]
ITERS_STAGE1 = 150
ITERS_STAGE2 = 200
MAX_DAILY_TRAVEL = 90.0


def params_of(opts: dict, lam: float, mu: float, nu: float) -> PlanParams:
    base = dict(start_lng=START[0], start_lat=START[1],
                interests={"风景名胜": 1.0, "餐饮服务": 0.8},
                companion="couple", start_date=date(2026, 12, 1),
                travel_penalty_per_min=lam, cost_penalty_per_yuan=mu,
                util_weight=nu)
    base.update(opts)
    return PlanParams(**base)


def run_once(store: FeatureStore, opts: dict, lam: float, mu: float, nu: float,
             seed: int, iters: int) -> dict:
    started = time.time()
    res = alns_plan(store, params_of(opts, lam, mu, nu), iterations=iters, seed=seed)
    summary = res["summary"]
    days = max(1, int(summary.get("days") or 1))
    return {
        "feasible": bool(summary.get("feasible")),
        "score": float(summary.get("total_score") or 0.0),
        "travel": float(summary.get("total_travel_minutes") or 0),
        "cost": float(summary.get("total_cost") or 0.0),
        "util": float(summary.get("time_utilization") or 0.0),
        "objective": float(summary.get("objective") or 0.0),
        "days": days,
        "seconds": time.time() - started,
    }


def aggregate(rows: list[dict]) -> dict:
    n = len(rows)
    return {
        "runs": n,
        "feasible_rate": sum(1 for r in rows if r["feasible"]) / n,
        "daily_score": sum(r["score"] / r["days"] for r in rows) / n,
        "daily_travel": sum(r["travel"] / r["days"] for r in rows) / n,
        "daily_cost": sum(r["cost"] / r["days"] for r in rows) / n,
        "util": sum(r["util"] for r in rows) / n,
        "seconds": sum(r["seconds"] for r in rows) / n,
        "score_std": statistics.pstdev([r["score"] / r["days"] for r in rows]) if n > 1 else 0.0,
    }


def rank(configs: list[dict]) -> list[dict]:
    """固定规则排序：可行 100% → 日交通 ≤ 90 → 日均收益高 → 日花费低。"""
    ok = [c for c in configs
          if c["feasible_rate"] >= 1.0 and c["daily_travel"] <= MAX_DAILY_TRAVEL]
    if not ok:
        ok = [c for c in configs if c["feasible_rate"] >= 1.0] or list(configs)
    return sorted(ok, key=lambda c: (-c["daily_score"], c["daily_cost"]))


def fmt_name(cfg: dict) -> str:
    return f"λ={cfg['lambda']} μ={cfg['mu']} ν={cfg['nu']}"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--stage2-top", type=int, default=5)
    ap.add_argument("--stage2-seeds", type=int, default=5)
    args = ap.parse_args()

    store = FeatureStore()
    store.load()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    report = {"generated_at": datetime.now().isoformat(timespec="seconds"),
              "grid": {"lambdas": LAMBDAS, "mus": MUS, "nus": NUS},
              "scenarios": [s[0] for s in SCENARIOS],
              "iters": [ITERS_STAGE1, ITERS_STAGE2],
              "rule": "feasible=100% & daily_travel<=90 → max daily_score → min daily_cost",
              "stage1": [], "stage2": []}

    combos = [(lam, mu, nu) for lam in LAMBDAS for mu in MUS for nu in NUS]
    print(f"stage1：{len(combos)} 组 × {len(SCENARIOS)} 场景 × 1 seed，"
          f"{ITERS_STAGE1} 迭代")

    t0 = time.time()
    for lam, mu, nu in combos:
        rows = []
        for _, opts in SCENARIOS:
            rows.append(run_once(store, opts, lam, mu, nu, seed=42, iters=ITERS_STAGE1))
        agg = aggregate(rows)
        agg.update({"lambda": lam, "mu": mu, "nu": nu})
        report["stage1"].append(agg)
    print(f"stage1 完成，用时 {time.time() - t0:.0f}s")

    stage1_ranked = rank(report["stage1"])
    print(f"\n{'λ':>6} {'μ':>7} {'ν':>5} {'可行率':>7} {'日均收益':>9} "
          f"{'日交通':>7} {'日花费':>8} {'利用率':>7}")
    for c in stage1_ranked:
        print(f"{c['lambda']:>6} {c['mu']:>7} {c['nu']:>5} "
              f"{c['feasible_rate']:>7.0%} {c['daily_score']:>9.3f} "
              f"{c['daily_travel']:>7.1f} {c['daily_cost']:>8.0f} {c['util']:>7.3f}")

    top = stage1_ranked[:args.stage2_top]
    seeds = [42 + i for i in range(args.stage2_seeds)]
    print(f"\nstage2：前 {len(top)} 组 × {len(SCENARIOS)} 场景 × "
          f"{len(seeds)} seed，{ITERS_STAGE2} 迭代")
    t0 = time.time()
    for base in top:
        rows = []
        for _, opts in SCENARIOS:
            for seed in seeds:
                rows.append(run_once(store, opts, base["lambda"], base["mu"],
                                     base["nu"], seed=seed, iters=ITERS_STAGE2))
        agg = aggregate(rows)
        agg.update({"lambda": base["lambda"], "mu": base["mu"], "nu": base["nu"]})
        report["stage2"].append(agg)
    print(f"stage2 完成，用时 {time.time() - t0:.0f}s")

    # 基线（当前默认权重）用于对照：若 stage2 未包含基线，追加一次
    baseline = {"lambda": 0.01, "mu": 0.002, "nu": 1.5}
    if not any(c["lambda"] == baseline["lambda"] and c["mu"] == baseline["mu"]
               and c["nu"] == baseline["nu"] for c in report["stage2"]):
        rows = []
        for _, opts in SCENARIOS:
            for seed in seeds:
                rows.append(run_once(store, opts, baseline["lambda"], baseline["mu"],
                                     baseline["nu"], seed=seed, iters=ITERS_STAGE2))
        agg = aggregate(rows)
        agg.update(baseline)
        agg["note"] = "baseline"
        report["stage2"].append(agg)

    final = rank(report["stage2"])
    print(f"\n{'λ':>6} {'μ':>7} {'ν':>5} {'可行率':>7} {'日均收益':>9} "
          f"{'±std':>6} {'日交通':>7} {'日花费':>8} {'利用率':>7}")
    for c in final:
        print(f"{c['lambda']:>6} {c['mu']:>7} {c['nu']:>5} "
              f"{c['feasible_rate']:>7.0%} {c['daily_score']:>9.3f} "
              f"{c['score_std']:>6.3f} {c['daily_travel']:>7.1f} "
              f"{c['daily_cost']:>8.0f} {c['util']:>7.3f}")

    best = final[0]
    report["recommended"] = {k: best[k] for k in
                             ("lambda", "mu", "nu", "daily_score", "daily_travel",
                              "daily_cost", "util", "feasible_rate")}
    path = OUT_DIR / f"weights_tune_{datetime.now():%Y%m%d_%H%M%S}.json"
    path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"\n推荐：λ={best['lambda']} μ={best['mu']} ν={best['nu']}"
          f"（日均收益 {best['daily_score']:.3f}，日交通 {best['daily_travel']:.1f} 分钟，"
          f"日花费 {best['daily_cost']:.0f} 元，利用率 {best['util']:.3f}）")
    print(f"已保存：{path.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
