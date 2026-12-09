"""公开签到数据集导入：Gowalla（SNAP）→ 统一 user–POI–timestamp 结构。

用法：
    python scripts/ingest_checkin.py                 # 解析 + 落 parquet + 导入 MySQL
    python scripts/ingest_checkin.py --no-db         # 只解析，不写库
    python scripts/ingest_checkin.py --stats         # 只查看库内状况

输入：
    data/raw/checkin/loc-gowalla_totalCheckins.txt.gz
    （SNAP 原始格式：user \t timestamp \t lat \t lng \t location_id）

输出：
    data/processed/checkin_gowalla.parquet   离线训练与评测读取
    MySQL 表 checkin / dataset_meta          数据库留档（可复现统计）

过滤口径（写进论文，勿随意改）：
    1) 用户至少 10 条签到；
    2) 地点至少 10 条签到；
    3) 去掉完全重复的 (user, poi, ts)。
"""

from __future__ import annotations

import argparse
import gzip
import sys
from datetime import datetime, timezone
from pathlib import Path

import pandas as pd

ROOT = Path(__file__).resolve().parent.parent
RAW_GZ = ROOT / "data" / "raw" / "checkin" / "loc-gowalla_totalCheckins.txt.gz"
OUT_DIR = ROOT / "data" / "processed"
OUT_PARQUET = OUT_DIR / "checkin_gowalla.parquet"
OUT_TSV = OUT_DIR / "checkin_gowalla.tsv"

DATASET = "gowalla"
SOURCE = "https://snap.stanford.edu/data/loc-gowalla_totalCheckins.txt.gz"
LICENSE = "SNAP 公开数据集，仅限学术研究，引用 Cho et al., 2011 (WWW)"
MIN_USER = 10
MIN_POI = 10


def load_env() -> dict:
    env = {}
    env_file = ROOT / ".env"
    if env_file.exists():
        for raw in env_file.read_text(encoding="utf-8").splitlines():
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            env[k.strip()] = v.strip().strip('"').strip("'")
    return env


def parse_raw() -> pd.DataFrame:
    if not RAW_GZ.exists():
        sys.exit(f"原始文件不存在：{RAW_GZ}")

    print(f"读取 {RAW_GZ.name} ...")
    df = pd.read_csv(
        RAW_GZ,
        sep="\t",
        header=None,
        names=["user_key", "ts", "lat", "lng", "poi_key"],
        dtype={"user_key": "string", "poi_key": "string"},
        compression="gzip",
        engine="c",
    )
    raw_rows = len(df)
    print(f"原始行数：{raw_rows:,}")

    # 时间统一转 UTC naive（原始形如 2010-10-19T23:55:27Z）
    ts = pd.to_datetime(df["ts"], utc=True, errors="coerce", format="mixed")
    bad_ts = int(ts.isna().sum())
    df["ts"] = ts.dt.tz_localize(None)

    # 坐标合法性粗筛
    lat_ok = df["lat"].between(-90, 90)
    lng_ok = df["lng"].between(-180, 180)
    bad_coord = int((~(lat_ok & lng_ok)).sum())

    df = df[ts.notna() & lat_ok & lng_ok].copy()
    print(f"剔除时间非法 {bad_ts:,} 行、坐标非法 {bad_coord:,} 行")

    # 过滤前先去掉完全重复的 (user, poi, ts)，避免重复计数
    before = len(df)
    df = df.drop_duplicates(subset=["user_key", "poi_key", "ts"])
    print(f"去重 (user,poi,ts)：{before - len(df):,} 行")

    # 迭代过滤至收敛：过滤用户会让部分地点跌破阈值，反之亦然
    prev = -1
    while len(df) != prev:
        prev = len(df)
        u_cnt = df["user_key"].value_counts()
        p_cnt = df["poi_key"].value_counts()
        df = df[df["user_key"].isin(u_cnt[u_cnt >= MIN_USER].index)]
        df = df[df["poi_key"].isin(p_cnt[p_cnt >= MIN_POI].index)]
    df = df.sort_values(["user_key", "ts"], kind="mergesort").reset_index(drop=True)

    print(
        f"过滤后：{len(df):,} 条签到，"
        f"{df['user_key'].nunique():,} 用户，{df['poi_key'].nunique():,} 地点"
    )
    df.attrs["raw_rows"] = raw_rows
    return df


def write_parquet(df: pd.DataFrame) -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    df.to_parquet(OUT_PARQUET, index=False)
    print(f"已写出 {OUT_PARQUET.relative_to(ROOT)}")


def write_tsv(df: pd.DataFrame) -> None:
    out = df.copy()
    out.insert(0, "dataset", DATASET)
    out["ts"] = out["ts"].dt.strftime("%Y-%m-%d %H:%M:%S")
    out[["dataset", "user_key", "poi_key", "ts", "lat", "lng"]].to_csv(
        OUT_TSV, sep="\t", header=False, index=False, encoding="utf-8", lineterminator="\n"
    )
    print(f"已写出 {OUT_TSV.relative_to(ROOT)}（LOAD DATA 用）")


def import_mysql(df: pd.DataFrame, env: dict) -> None:
    import pymysql

    conn = pymysql.connect(
        host=env.get("MYSQL_HOST", "127.0.0.1"),
        port=int(env.get("MYSQL_PORT", 3306)),
        user=env.get("MYSQL_USER", "root"),
        password=env.get("MYSQL_PASSWORD", ""),
        database=env.get("MYSQL_DB", "travel_rec"),
        charset="utf8mb4",
        autocommit=False,
        local_infile=True,
    )
    try:
        with conn.cursor() as cur:
            cur.execute("SET GLOBAL local_infile = 1")
            cur.execute("TRUNCATE TABLE checkin")
            tsv_path = str(OUT_TSV).replace("\\", "/")
            print("LOAD DATA LOCAL INFILE ...")
            cur.execute(
                f"""
                LOAD DATA LOCAL INFILE '{tsv_path}'
                INTO TABLE checkin
                FIELDS TERMINATED BY '\\t'
                LINES TERMINATED BY '\\n'
                (dataset, user_key, poi_key, ts, lat, lng)
                """
            )
            kept = len(df)
            cur.execute(
                """
                INSERT INTO dataset_meta
                    (dataset, source, license, raw_rows, kept_rows, user_cnt, poi_cnt,
                     filter_rule, downloaded_at, remark)
                VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)
                ON DUPLICATE KEY UPDATE
                    source=VALUES(source), license=VALUES(license),
                    raw_rows=VALUES(raw_rows), kept_rows=VALUES(kept_rows),
                    user_cnt=VALUES(user_cnt), poi_cnt=VALUES(poi_cnt),
                    filter_rule=VALUES(filter_rule), downloaded_at=VALUES(downloaded_at),
                    remark=VALUES(remark)
                """,
                (
                    DATASET,
                    SOURCE,
                    LICENSE,
                    df.attrs.get("raw_rows"),
                    kept,
                    int(df["user_key"].nunique()),
                    int(df["poi_key"].nunique()),
                    f"用户>={MIN_USER}条、地点>={MIN_POI}条（迭代至收敛）、去重(user,poi,ts)",
                    datetime.now(timezone.utc).replace(tzinfo=None),
                    "仅用于推荐模型训练与离线评测，不参与国内 POI 展示",
                ),
            )
        conn.commit()

        with conn.cursor() as cur:
            cur.execute("SELECT COUNT(*), COUNT(DISTINCT user_key), COUNT(DISTINCT poi_key) FROM checkin")
            cnt, users, pois = cur.fetchone()
        print(f"库内校验：checkin {cnt:,} 行 / {users:,} 用户 / {pois:,} 地点")
    finally:
        conn.close()


def show_stats(env: dict) -> None:
    import pymysql

    conn = pymysql.connect(
        host=env.get("MYSQL_HOST", "127.0.0.1"),
        port=int(env.get("MYSQL_PORT", 3306)),
        user=env.get("MYSQL_USER", "root"),
        password=env.get("MYSQL_PASSWORD", ""),
        database=env.get("MYSQL_DB", "travel_rec"),
        charset="utf8mb4",
    )
    try:
        with conn.cursor() as cur:
            cur.execute("SELECT COUNT(*), COUNT(DISTINCT user_key), COUNT(DISTINCT poi_key), MIN(ts), MAX(ts) FROM checkin")
            cnt, users, pois, tmin, tmax = cur.fetchone()
            print(f"checkin：{cnt:,} 行 / {users:,} 用户 / {pois:,} 地点 / {tmin} ~ {tmax}")
            cur.execute("SELECT dataset, raw_rows, kept_rows, user_cnt, poi_cnt, filter_rule FROM dataset_meta")
            for row in cur.fetchall():
                print(row)
    finally:
        conn.close()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--no-db", action="store_true", help="只解析不写库")
    parser.add_argument("--stats", action="store_true", help="只查看库内统计")
    args = parser.parse_args()

    env = load_env()
    if args.stats:
        show_stats(env)
        return

    df = parse_raw()
    write_parquet(df)
    write_tsv(df)
    if args.no_db:
        print("已跳过数据库导入")
        return
    import_mysql(df, env)
    show_stats(env)


if __name__ == "__main__":
    main()
