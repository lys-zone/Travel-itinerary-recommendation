"""推荐召回离线评测：时间切分 + Recall@K / NDCG@K / 覆盖率 / 多样性。

用法：
    python scripts/eval_offline.py                     # 热度 + ItemCF + BPR
    python scripts/eval_offline.py --model popular
    python scripts/eval_offline.py --model bpr --factors 32 --epochs 20
    python scripts/eval_offline.py --k 20 --max-users 5000

口径（写进论文，固定下来）：
    1) 每个用户按时间排序，最后 20% 行为作测试集，其余作训练集；
    2) 采用严格口径：屏蔽训练集已交互地点，且只评测训练集中未出现过的测试地点
       （Gowalla 含大量家/公司/机场类高频重访，若允许重访命中，指标会虚高到 0.4+，
        失去区分度；重访率单独作为数据集特征输出）；
    3) ground truth 按地点去重（同一地点多次签到只算一次）；
    4) 指标：Recall@K、NDCG@K（二元相关）、Coverage（推荐覆盖的候选集比例）、
       ILD（列表内多样性，1 - 平均 Jaccard 相似度）。

模型：popular（热度）、itemcf（共现相似度）、bpr（隐式反馈矩阵分解，BPR-MF）。
说明：协同模型只在 Gowalla 上验证，杭州侧无真实行为序列，在线不启用（TD-28/TD-38）。

输出：data/eval/offline_{model}_{timestamp}.json，并打印可直接进论文的表格。
"""

from __future__ import annotations

import argparse
import json
import time
from datetime import datetime
from pathlib import Path

import numpy as np
import pandas as pd
from scipy import sparse

ROOT = Path(__file__).resolve().parent.parent
PARQUET = ROOT / "data" / "processed" / "checkin_gowalla.parquet"
OUT_DIR = ROOT / "data" / "eval"

TEST_RATIO = 0.2


def load_data(max_users: int | None) -> tuple[sparse.csr_matrix, dict, dict, dict[int, set[int]]]:
    """返回训练矩阵、用户映射、地点映射、测试集 ground truth。"""
    df = pd.read_parquet(PARQUET, columns=["user_key", "poi_key", "ts"])
    df = df.sort_values(["user_key", "ts"], kind="mergesort").reset_index(drop=True)

    if max_users:
        users = df["user_key"].drop_duplicates().head(max_users)
        df = df[df["user_key"].isin(users)].reset_index(drop=True)

    users = df["user_key"].unique()
    items = df["poi_key"].unique()
    u_map = {u: i for i, u in enumerate(users)}
    i_map = {p: i for i, p in enumerate(items)}
    df["u"] = df["user_key"].map(u_map).astype("int32")
    df["i"] = df["poi_key"].map(i_map).astype("int32")

    # 每个用户最后 20% 作测试
    n = df.groupby("u")["i"].transform("size")
    rank_from_end = df.groupby("u").cumcount(ascending=False)
    is_test = rank_from_end < np.maximum(1, (n * TEST_RATIO).astype(int))

    train = df[~is_test]
    test = df[is_test]

    rows = train["u"].to_numpy()
    cols = train["i"].to_numpy()
    X = sparse.csr_matrix(
        (np.ones(len(train), dtype=np.float32), (rows, cols)),
        shape=(len(users), len(items)),
    )
    X.sum_duplicates()
    X.data[:] = 1.0  # 隐式反馈按二元处理

    # ground truth：测试集中训练集未出现过的地点（去重）；同时统计重访率
    seen = [set(X.indices[X.indptr[u]:X.indptr[u + 1]].tolist()) for u in range(X.shape[0])]
    gt: dict[int, set[int]] = {}
    test_rows = 0
    revisit_rows = 0
    for u, i in zip(test["u"].to_numpy(), test["i"].to_numpy()):
        test_rows += 1
        if int(i) in seen[int(u)]:
            revisit_rows += 1
            continue
        gt.setdefault(int(u), set()).add(int(i))

    stats = {
        "test_rows": test_rows,
        "revisit_ratio": round(revisit_rows / test_rows, 4) if test_rows else 0.0,
    }
    return X, gt, stats


def build_itemcf(X: sparse.csr_matrix, topn: int = 50) -> sparse.csr_matrix:
    """余弦相似度 + 每物品保留 top-N 邻居。"""
    deg = np.asarray(X.sum(axis=0)).ravel()
    inv = np.zeros_like(deg, dtype=np.float32)
    nz = deg > 0
    inv[nz] = 1.0 / np.sqrt(deg[nz])
    D = sparse.diags(inv)
    C = (X.T @ X).tocsr()  # 共现
    C = D @ C @ D
    C.setdiag(0)
    C.eliminate_zeros()

    # 逐行截断 top-N
    indptr, indices, data = [0], [], []
    for row in range(C.shape[0]):
        s, e = C.indptr[row], C.indptr[row + 1]
        d = C.data[s:e]
        idx = C.indices[s:e]
        if d.size > topn:
            keep = np.argpartition(-d, topn)[:topn]
            d, idx = d[keep], idx[keep]
        order = np.argsort(-d)
        data.extend(d[order])
        indices.extend(idx[order])
        indptr.append(len(data))
    return sparse.csr_matrix(
        (np.array(data, dtype=np.float32), np.array(indices, dtype=np.int32), np.array(indptr)),
        shape=C.shape,
    )


def recommend_topk(X: sparse.csr_matrix, S: sparse.csr_matrix | None, items: int,
                   popular_order: np.ndarray | None, k: int, batch: int = 512) -> list[np.ndarray]:
    """分块打分，屏蔽训练集已交互地点，返回每个用户 top-k。"""
    out = []
    for start in range(0, X.shape[0], batch):
        end = min(start + batch, X.shape[0])
        Xb = X[start:end]
        if S is None:
            scores = np.tile(popular_order[None, :], (end - start, 1)).astype(np.float32)
        else:
            scores = (Xb @ S).toarray()
        for r in range(end - start):
            u = start + r
            seen = X.indices[X.indptr[u]:X.indptr[u + 1]]
            scores[r, seen] = -np.inf
            row = scores[r]
            if k < row.size:
                idx = np.argpartition(-row, k)[:k]
                idx = idx[np.argsort(-row[idx])]
            else:
                idx = np.argsort(-row)
            out.append(idx[:k])
        if (start // batch) % 10 == 0:
            print(f"  打分进度 {end}/{X.shape[0]}")
    return out


def train_bpr(X: sparse.csr_matrix, factors: int = 32, epochs: int = 50,
              lr: float = 0.1, reg: float = 0.001, batch: int = 4096,
              seed: int = 42) -> tuple[np.ndarray, np.ndarray]:
    """BPR-MF（隐式反馈矩阵分解），逐批向量化 SGD。

    负样本均匀采样；为控制耗时未剔除恰好命中正样本的负例（概率约 1/地点数，可忽略）。
    """
    rng = np.random.default_rng(seed)
    n_users, n_items = X.shape
    U = rng.normal(0, 0.1, (n_users, factors)).astype(np.float32)
    V = rng.normal(0, 0.1, (n_items, factors)).astype(np.float32)

    rows, cols = X.nonzero()
    n_pos = len(rows)
    for epoch in range(epochs):
        perm = rng.permutation(n_pos)
        loss = 0.0
        for start in range(0, n_pos, batch):
            idx = perm[start:start + batch]
            us, pos = rows[idx], cols[idx]
            neg = rng.integers(0, n_items, size=len(idx))

            xu, xi, xj = U[us], V[pos], V[neg]
            x_uij = np.einsum("bf,bf->b", xu, xi - xj)
            sig = 1.0 / (1.0 + np.exp(-x_uij))
            g = (1.0 - sig).astype(np.float32)[:, None]

            np.add.at(U, us, lr * (g * (xi - xj) - reg * xu))
            np.add.at(V, pos, lr * (g * xu - reg * xi))
            np.add.at(V, neg, lr * (-g * xu + reg * xj))
            loss += float(-np.log(sig + 1e-9).sum())
        print(f"  BPR epoch {epoch + 1}/{epochs} loss={loss / max(n_pos, 1):.4f}")
    return U, V


def recommend_topk_bpr(U: np.ndarray, V: np.ndarray, X: sparse.csr_matrix,
                       k: int, batch: int = 512) -> list[np.ndarray]:
    """用稠密矩阵分解打分，屏蔽训练集已交互地点，返回每个用户 top-k。"""
    out = []
    for start in range(0, X.shape[0], batch):
        end = min(start + batch, X.shape[0])
        scores = U[start:end] @ V.T
        for r in range(end - start):
            u = start + r
            seen = X.indices[X.indptr[u]:X.indptr[u + 1]]
            row = scores[r]
            row[seen] = -np.inf
            if k < row.size:
                idx = np.argpartition(-row, k)[:k]
                idx = idx[np.argsort(-row[idx])]
            else:
                idx = np.argsort(-row)
            out.append(idx[:k])
    return out


def evaluate(recs: list[np.ndarray], gt: dict[int, set[int]], X: sparse.csr_matrix,
             k: int, items: int) -> dict:
    recalls, ndcgs = [], []
    recommended: set[int] = set()
    ilds = []

    # 物品的用户集合，用于 ILD 的 Jaccard（转 CSC，按列取一次）
    Xt = X.tocsc()
    user_sets = [set(Xt.indices[Xt.indptr[i]:Xt.indptr[i + 1]].tolist()) for i in range(items)]

    for u, rec in enumerate(recs):
        truth = gt.get(u, set())
        if not truth:
            continue
        hits = [1 if i in truth else 0 for i in rec]
        recalls.append(sum(hits) / len(truth))
        dcg = sum(h / np.log2(pos + 2) for pos, h in enumerate(hits))
        idcg = sum(1 / np.log2(pos + 2) for pos in range(min(len(truth), k)))
        ndcgs.append(dcg / idcg if idcg else 0.0)
        recommended.update(int(i) for i in rec)

        if len(rec) > 1:
            sims = []
            for a in range(len(rec)):
                for b in range(a + 1, len(rec)):
                    sa, sb = user_sets[int(rec[a])], user_sets[int(rec[b])]
                    union = len(sa | sb)
                    sims.append(len(sa & sb) / union if union else 0.0)
            ilds.append(1 - float(np.mean(sims)))

    return {
        "users_evaluated": len(recalls),
        "recall@k": round(float(np.mean(recalls)), 4) if recalls else 0.0,
        "ndcg@k": round(float(np.mean(ndcgs)), 4) if ndcgs else 0.0,
        "coverage": round(len(recommended) / items, 4),
        "ild": round(float(np.mean(ilds)), 4) if ilds else 0.0,
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", default="all", choices=["popular", "itemcf", "bpr", "all"])
    parser.add_argument("--k", type=int, default=10)
    parser.add_argument("--max-users", type=int, default=None)
    parser.add_argument("--topn", type=int, default=50, help="ItemCF 邻居截断数")
    parser.add_argument("--factors", type=int, default=32, help="BPR 隐向量维度")
    parser.add_argument("--epochs", type=int, default=50, help="BPR 训练轮数")
    args = parser.parse_args()

    t0 = time.time()
    X, gt, stats = load_data(args.max_users)
    items = X.shape[1]
    print(f"训练矩阵：{X.shape[0]:,} 用户 × {items:,} 地点，"
          f"训练集交互 {X.nnz:,} 条，可评测用户 {len(gt):,} 人")
    print(f"测试集 {stats['test_rows']:,} 条签到，其中重访（训练集已出现）占 "
          f"{stats['revisit_ratio']:.1%}，严格口径下不计入 ground truth")

    results = {"k": args.k, "items": items, "users": int(X.shape[0]),
               "train_interactions": int(X.nnz), "eval_users": len(gt),
               "dataset_stats": stats, "models": {}}

    if args.model in ("popular", "all"):
        print("热度 baseline ...")
        order = np.argsort(-np.asarray(X.sum(axis=0)).ravel())
        recs = recommend_topk(X, None, items, order, args.k)
        res = evaluate(recs, gt, X, args.k, items)
        results["models"]["popular"] = res
        print("  ", res)

    if args.model in ("itemcf", "all"):
        print(f"ItemCF（top-{args.topn} 邻居）构建相似度 ...")
        S = build_itemcf(X, args.topn)
        print(f"  相似度矩阵非零项：{S.nnz:,}")
        recs = recommend_topk(X, S, items, None, args.k)
        res = evaluate(recs, gt, X, args.k, items)
        results["models"]["itemcf"] = res
        print("  ", res)

    if args.model in ("bpr", "all"):
        print(f"BPR-MF 训练（factors={args.factors}, epochs={args.epochs}）...")
        U, V = train_bpr(X, factors=args.factors, epochs=args.epochs)
        recs = recommend_topk_bpr(U, V, X, args.k)
        res = evaluate(recs, gt, X, args.k, items)
        results["models"]["bpr"] = res
        print("  ", res)

    results["elapsed_sec"] = round(time.time() - t0, 1)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out = OUT_DIR / f"offline_{args.model}_{datetime.now():%Y%m%d_%H%M%S}.json"
    out.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n结果已写入 {out.relative_to(ROOT)}（耗时 {results['elapsed_sec']}s）")

    print("\n| 模型 | Recall@%d | NDCG@%d | Coverage | ILD |" % (args.k, args.k))
    print("| --- | --- | --- | --- | --- |")
    for name, r in results["models"].items():
        print(f"| {name} | {r['recall@k']} | {r['ndcg@k']} | {r['coverage']} | {r['ild']} |")


if __name__ == "__main__":
    main()
