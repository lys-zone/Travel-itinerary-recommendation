"""MMR 重排参数调优与对照实验（S4-10 补充）。

对比四种设置：
    pure     纯分数排序（无类别配额、无 MMR）
    quota    类别配额（无 MMR，旧逻辑）
    mmr_λ    类别配额 + MMR，λ 网格
    mmr_tag  MMR + 标签 Jaccard 相似度

指标：ILD（越大越多样）、avg_score（选中候选平均融合分，作相关性代理）、
      类别数、同景点组重复数。没有真实点击，avg_score 只是相关性近似，论文需注明。

用法：
    python scripts/tune_mmr.py
输出：data/eval/mmr_tune_{timestamp}.json，并打印可直接进论文的表格。
"""

from __future__ import annotations

import json
import sys
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "algo"))

from features import FeatureStore  # noqa: E402
from recall import recall  # noqa: E402

OUT_DIR = ROOT / "data" / "eval"

# 覆盖城区与郊区的代表坐标
SCENARIOS = [
    ("西湖", 120.1450, 30.2450),
    ("武林广场", 120.1630, 30.2740),
    ("钱江新城", 120.2110, 30.2470),
    ("西溪", 120.0700, 30.2700),
    ("临平", 120.2990, 30.4190),
]
PROFILES = [
    ("游客", {}, None),
    ("家庭低预算", {"风景名胜": 0.8, "科教文化服务": 0.6},
     {"pace": "relaxed", "budget_level": "low", "companion": "family"}),
]

VARIANTS = [
    ("pure", {"diversity_ratio": 1.0, "mmr_lambda": 1.0}),
    ("quota", {"diversity_ratio": 0.4, "mmr_lambda": 1.0}),
]
for lam in (0.5, 0.6, 0.7, 0.75, 0.8, 0.9):
    VARIANTS.append((f"mmr_{lam}", {"diversity_ratio": 0.4, "mmr_lambda": lam}))
VARIANTS.append(("mmr_tag_0.75", {"diversity_ratio": 0.4, "mmr_lambda": 0.75,
                                  "mmr_use_tags": True}))


def main() -> None:
    store = FeatureStore()
    store.load()

    results = {"k": 10, "scenarios": [s[0] for s in SCENARIOS],
               "profiles": [p[0] for p in PROFILES], "variants": {}}

    for name, kwargs in VARIANTS:
        ilds, scores, cats, dups = [], [], [], 0
        for _, lng, lat in SCENARIOS:
            for _, interests, profile in PROFILES:
                res = recall(store, lng, lat, limit=10, interests=interests,
                             profile=profile, **kwargs)
                stats = res["route_stats"]
                div = stats["diversity"]
                ilds.append(div["ild"])
                cats.append(div["category_count"])
                dups += div["group_dup"]
                scores.append(stats.get("avg_score", 0.0))
        results["variants"][name] = {
            "ild": round(sum(ilds) / len(ilds), 4),
            "avg_score": round(sum(scores) / len(scores), 4),
            "avg_categories": round(sum(cats) / len(cats), 2),
            "group_dup": int(dups),
        }

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out = OUT_DIR / f"mmr_tune_{datetime.now():%Y%m%d_%H%M%S}.json"
    out.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n| 变体 | 平均 ILD | 平均相关性分 | 平均类别数 | 同组重复 |")
    print("| --- | --- | --- | --- | --- |")
    for name, r in results["variants"].items():
        print(f"| {name} | {r['ild']} | {r['avg_score']} | "
              f"{r['avg_categories']} | {r['group_dup']} |")
    print(f"\n结果已写入 {out.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
