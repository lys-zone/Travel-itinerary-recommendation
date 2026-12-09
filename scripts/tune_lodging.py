"""住宿换店惩罚扫描（TD-48 不足修正）。

用法：
    python scripts/tune_lodging.py

口径：
    固定预算档位与天数，只改"换店惩罚"（元），观察换店次数与总花费的变化，
    用来判断 300/120/30 这组人工值是否合理，并给论文一张可解释的曲线表。

输出：控制台表格 + data/eval/lodging_tune_{timestamp}.json
"""

from __future__ import annotations

import json
import sys
from datetime import date, datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "algo"))

import planner as P  # noqa: E402
from features import FeatureStore  # noqa: E402
from planner import PlanParams, plan  # noqa: E402

OUT_DIR = ROOT / "data" / "eval"
START = (120.1550, 30.2740)
PENALTIES = (30, 60, 120, 240, 480)
SCENARIOS = [
    ("4天-medium", dict(days=4, budget_level="medium")),
    ("6天-medium", dict(days=6, budget_level="medium")),
    ("4天-high", dict(days=4, budget_level="high")),
]


def params_of(opts: dict) -> PlanParams:
    base = dict(start_lng=START[0], start_lat=START[1], pace="moderate",
                interests={"风景名胜": 1.0, "餐饮服务": 0.8},
                companion="couple", start_date=date(2026, 12, 1),
                lodging_preference="auto")
    base.update(opts)
    return PlanParams(**base)


def main() -> None:
    store = FeatureStore()
    store.load()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    report = {"generated_at": datetime.now().isoformat(timespec="seconds"), "rows": []}

    print(f"{'场景':<12} {'惩罚':>6} {'换店次数':>8} {'住宿总费':>9} {'总花费':>8} {'可行':>6}")
    for name, opts in SCENARIOS:
        p = params_of(opts)
        for pen in PENALTIES:
            P.LODGING_SWITCH_PENALTY["auto"] = float(pen)
            res = plan(store, p)
            hotels = [x for d in res["days"] for x in d["items"]
                      if x["item_type"] == "lodging"]
            switches = len({h["poi_id"] for h in hotels}) - 1 if hotels else 0
            hcost = sum(h["cost_estimate"] for h in hotels)
            row = {
                "scenario": name, "penalty": pen, "nights": len(hotels),
                "switches": switches, "hotel_cost": round(hcost, 0),
                "total_cost": res["summary"]["total_cost"],
                "feasible": res["summary"]["feasible"],
            }
            report["rows"].append(row)
            print(f"{name:<12} {pen:>6} {switches:>8} {hcost:>9.0f} "
                  f"{res['summary']['total_cost']:>8.0f} {str(row['feasible']):>6}")

    P.LODGING_SWITCH_PENALTY["auto"] = 120.0
    path = OUT_DIR / f"lodging_tune_{datetime.now().strftime('%Y%m%d_%H%M%S')}.json"
    path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n已保存：{path.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
