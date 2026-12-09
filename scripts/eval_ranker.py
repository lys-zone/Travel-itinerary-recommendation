"""LightGBM 学习排序离线实验（A-02 / TD-36）。

口径：两阶段（与线上架构一致）
    1) 召回：ItemCF 共现余弦，为每个用户取 top-R（默认 200）候选，屏蔽训练集已交互；
    2) 排序：LightGBM LambdaRank 在召回候选上重排，评估 top-10。
    对照：同一召回候选集上，按 popularity / ItemCF 分数 / LightGBM 排序。

数据切分与 eval_offline.py 一致：用户最后 20% 行为作测试，严格口径（只评新地点）。

特征（Gowalla 无类别/语义，只能用可得信号，TD-25）：
    pop_log      POI 训练集签到频次（log1p）
    users_log    POI 独立用户数（log1p）
    act_log      用户训练集活跃度（log1p）
    dist_km      用户历史中心到 POI 的球面距离
    cf_score     ItemCF 召回分数
    poi_lat/lng  POI 原始坐标

用法：
    python scripts/eval_ranker.py
    python scripts/eval_ranker.py --max-users 20000 --recall 200
输出：data/eval/ranker_{timestamp}.json
"""

from __future__ import annotations

import argparse
import json
import time
from datetime import datetime
from pathlib import Path

import lightgbm as lgb
import numpy as np
import pandas as pd
from scipy import sparse

ROOT = Path(__file__).resolve().parent.parent
PARQUET = ROOT / "data" / "processed" / "checkin_gowalla.parquet"
OUT_DIR = ROOT / "data" / "eval"
TEST_RATIO = 0.2
FEATURES = ["pop_log", "users_log", "act_log", "dist_km", "cf_score", "poi_lat", "poi_lng"]


def load_data(max_users: int | None):
    """时间切分，返回训练矩阵、ground truth、坐标与签到频次。"""
    df = pd.read_parquet(PARQUET, columns=["user_key", "poi_key", "ts", "lat", "lng"])
    df = df.sort_values(["user_key", "ts"], kind="mergesort").reset_index(drop=True)
    if max_users:
        head = df["user_key"].drop_duplicates().head(max_users)
        df = df[df["user_key"].isin(head)].reset_index(drop=True)

    users = df["user_key"].unique()
    items = df["poi_key"].unique()
    u_map = {u: i for i, u in enumerate(users)}
    i_map = {p: i for i, p in enumerate(items)}
    df["u"] = df["user_key"].map(u_map).astype("int32")
    df["i"] = df["poi_key"].map(i_map).astype("int32")

    n = df.groupby("u")["i"].transform("size")
    rank_from_end = df.groupby("u").cumcount(ascending=False)
    is_test = rank_from_end < np.maximum(1, (n * TEST_RATIO).astype(int))
    train, test = df[~is_test], df[is_test]

    X = sparse.csr_matrix(
        (np.ones(len(train), dtype=np.float32), (train["u"].to_numpy(), train["i"].to_numpy())),
        shape=(len(users), len(items)),
    )
    X.sum_duplicates()
    X.data[:] = 1.0

    coords = df.groupby("i")[["lng", "lat"]].mean().reindex(range(len(items)))
    poi_lng = coords["lng"].to_numpy()
    poi_lat = coords["lat"].to_numpy()

    seen = [set(X.indices[X.indptr[u]:X.indptr[u + 1]].tolist()) for u in range(X.shape[0])]
    gt: dict[int, set[int]] = {}
    for u, i in zip(test["u"].to_numpy(), test["i"].to_numpy()):
        if int(i) not in seen[int(u)]:
            gt.setdefault(int(u), set()).add(int(i))

    freq = (train.groupby("i").size().reindex(range(len(items))).fillna(0)
            .to_numpy(dtype=np.float32))
    return X, gt, poi_lng, poi_lat, freq


def haversine_km(lng1, lat1, lng2, lat2):
    r = 6371.0
    dlon = np.radians(lng2 - lng1)
    dlat = np.radians(lat2 - lat1)
    a = np.sin(dlat / 2) ** 2 + np.cos(np.radians(lat1)) * np.cos(np.radians(lat2)) * np.sin(dlon / 2) ** 2
    return 2 * r * np.arcsin(np.sqrt(np.clip(a, 0, 1)))


def build_itemcf(X: sparse.csr_matrix, topn: int = 50) -> sparse.csr_matrix:
    deg = np.asarray(X.sum(axis=0)).ravel()
    inv = np.zeros_like(deg, dtype=np.float32)
    nz = deg > 0
    inv[nz] = 1.0 / np.sqrt(deg[nz])
    D = sparse.diags(inv)
    C = (X.T @ X).tocsr()
    C = D @ C @ D
    C.setdiag(0)
    C.eliminate_zeros()
    indptr, indices, data = [0], [], []
    for row in range(C.shape[0]):
        s, e = C.indptr[row], C.indptr[row + 1]
        d, idx = C.data[s:e], C.indices[s:e]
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


def recall_candidates(X, S, users, k, hot_order):
    """ItemCF 召回 top-k，屏蔽训练集已交互；不足 k 时用热门补。"""
    out: dict[int, tuple[np.ndarray, np.ndarray]] = {}
    for u in users:
        row = X[u] @ S
        idx, val = row.indices, row.data
        seen = X.indices[X.indptr[u]:X.indptr[u + 1]]
        keep = ~np.isin(idx, seen)
        idx, val = idx[keep], val[keep]
        if len(idx) < k:
            extra = hot_order[~np.isin(hot_order, np.concatenate([idx, seen]))][:k - len(idx)]
            idx = np.concatenate([idx, extra])
            val = np.concatenate([val, np.zeros(len(extra), dtype=np.float32)])
        order = np.argsort(-val)[:k]
        out[u] = (idx[order], val[order])
    return out


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--max-users", type=int, default=None)
    parser.add_argument("--recall", type=int, default=200, help="ItemCF 召回候选数")
    parser.add_argument("--rounds", type=int, default=200)
    args = parser.parse_args()

    t0 = time.time()
    rng = np.random.default_rng(42)
    X, gt, poi_lng, poi_lat, poi_freq = load_data(args.max_users)
    n_users, n_items = X.shape
    print(f"训练矩阵 {n_users:,} 用户 × {n_items:,} 地点，可评测用户 {len(gt):,}")

    pop = np.log1p(poi_freq)
    users_cnt = np.log1p(np.asarray(X.sum(axis=0)).ravel())
    act = np.log1p(np.asarray(X.sum(axis=1)).ravel())
    cnt = np.maximum(np.asarray(X.sum(axis=1)).ravel(), 1)
    c_lng = np.asarray(X @ np.nan_to_num(poi_lng)).ravel() / cnt
    c_lat = np.asarray(X @ np.nan_to_num(poi_lat)).ravel() / cnt
    hot_order = np.argsort(-poi_freq)

    print("构建 ItemCF 相似度 ...")
    S = build_itemcf(X)
    print(f"  非零项 {S.nnz:,}")

    eval_users = sorted(gt)
    print(f"召回 top-{args.recall} 候选 ...")
    cand = recall_candidates(X, S, eval_users, args.recall, hot_order)

    rows_u, rows_i, rows_cf, labels = [], [], [], []
    for u in eval_users:
        idx, val = cand[u]
        for i, v in zip(idx.tolist(), val.tolist()):
            rows_u.append(u)
            rows_i.append(i)
            rows_cf.append(v)
            labels.append(1 if i in gt[u] else 0)

    rows_u = np.array(rows_u)
    rows_i = np.array(rows_i)
    rows_cf = np.array(rows_cf, dtype=np.float32)
    labels = np.array(labels, dtype=np.int8)
    print(f"候选样本 {len(labels):,}，正样本 {int(labels.sum()):,}"
          f"（{labels.sum() / len(labels):.2%}）")

    dist = haversine_km(c_lng[rows_u], c_lat[rows_u], poi_lng[rows_i], poi_lat[rows_i])
    feats = pd.DataFrame({
        "pop_log": pop[rows_i],
        "users_log": users_cnt[rows_i],
        "act_log": act[rows_u],
        "dist_km": dist.astype(np.float32),
        "cf_score": rows_cf,
        "poi_lat": np.nan_to_num(poi_lat)[rows_i],
        "poi_lng": np.nan_to_num(poi_lng)[rows_i],
    })

    # 按用户 8:2 切分训练/验证
    user_ids = np.unique(rows_u)
    rng.shuffle(user_ids)
    cut = int(len(user_ids) * 0.8)
    train_users = set(user_ids[:cut].tolist())
    is_train = np.array([u in train_users for u in rows_u])

    def group_sizes(mask):
        return np.unique(rows_u[mask], return_counts=True)[1]

    F_train, y_train = feats[is_train].to_numpy(), labels[is_train]
    F_valid, y_valid = feats[~is_train].to_numpy(), labels[~is_train]
    print(f"样本（训练 {int(is_train.sum()):,} / 验证 {int((~is_train).sum()):,}），"
          f"特征 {len(FEATURES)} 维")

    params = {
        "objective": "lambdarank",
        "metric": "ndcg",
        "ndcg_eval_at": [10],
        "learning_rate": 0.05,
        "num_leaves": 31,
        "min_data_in_leaf": 20,
        "feature_fraction": 0.8,
        "bagging_fraction": 0.8,
        "bagging_freq": 1,
        "verbose": -1,
        "seed": 42,
    }
    d_train = lgb.Dataset(F_train, label=y_train, group=group_sizes(is_train), feature_name=FEATURES)
    d_valid = lgb.Dataset(F_valid, label=y_valid, group=group_sizes(~is_train),
                          feature_name=FEATURES, reference=d_train)
    print("训练 LightGBM LambdaRank ...")
    model = lgb.train(params, d_train, num_boost_round=args.rounds,
                      valid_sets=[d_valid], callbacks=[lgb.early_stopping(30, verbose=False)])

    valid_df = pd.DataFrame(F_valid, columns=FEATURES)
    valid_df["user"] = rows_u[~is_train]
    valid_df["label"] = y_valid
    valid_df["lgbm"] = model.predict(F_valid)
    valid_df["popularity"] = valid_df["pop_log"]
    valid_df["itemcf"] = valid_df["cf_score"]

    def evaluate(score_col: str, k: int = 10) -> tuple[float, float]:
        recalls, ndcgs = [], []
        for _, g in valid_df.groupby("user", sort=False):
            ranked = g.sort_values(score_col, ascending=False)["label"].to_numpy()
            hit = np.flatnonzero(ranked == 1)
            pos = int(hit[0]) if len(hit) else 10 ** 6
            recalls.append(1.0 if pos < k else 0.0)
            ndcgs.append(1.0 / np.log2(pos + 2) if pos < k else 0.0)
        return round(float(np.mean(recalls)), 4), round(float(np.mean(ndcgs)), 4)

    results = {"users": int(n_users), "items": int(n_items), "eval_users": int(len(gt)),
               "recall_k": args.recall, "samples": int(len(labels)),
               "positives": int(labels.sum()),
               "best_iter": int(model.best_iteration or args.rounds), "models": {}}
    for name in ("popularity", "itemcf", "lgbm"):
        r, n = evaluate(name)
        results["models"][name] = {"recall@10": r, "ndcg@10": n}
    results["gain_importance"] = dict(
        zip(FEATURES, model.feature_importance("gain").round(1).tolist()))
    results["elapsed_sec"] = round(time.time() - t0, 1)

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out = OUT_DIR / f"ranker_{datetime.now():%Y%m%d_%H%M%S}.json"
    out.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n| 模型 | Recall@10 | NDCG@10 |")
    print("| --- | --- | --- |")
    for name, r in results["models"].items():
        print(f"| {name} | {r['recall@10']} | {r['ndcg@10']} |")
    print("\n特征增益（gain）：")
    for k, v in sorted(results["gain_importance"].items(), key=lambda x: -x[1]):
        print(f"  {k}: {v}")
    print(f"\n结果已写入 {out.relative_to(ROOT)}（耗时 {results['elapsed_sec']}s）")


if __name__ == "__main__":
    main()
