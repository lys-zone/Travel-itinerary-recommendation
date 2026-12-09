"""修复历史遗留的「标签整串入库」问题（一次性数据修复，可重复执行）

背景：高德 `business.keytag` / `rectag` 本身是「逗号 + 竖线」分隔的多标签字符串，
早期采集把它当成单个标签写入，于是 `poi_tag.tag` 出现
"风景名胜,风景名胜,风景名胜" 这种整串记录，详情页会显示成重复标签。

修复策略：
  1. 优先从 `poi.raw_json` 的 `business.keytag` / `rectag` 还原完整标签（避开 32 字截断）；
  2. raw_json 缺失时退化为拆解现有整串（尾段可能被截断，属可接受降级）；
  3. 按 [,，;；|] 切分、去空白、去重、截断 32 字后写入，再删除原整串行；
  4. 依赖 uk_poi_tag(poi_id, tag) 幂等，可重复执行。

用法：
    python scripts/fix_poi_tags.py --dry-run   # 只统计不提交
    python scripts/fix_poi_tags.py             # 正式修复
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from collect_pois import connect, load_env  # noqa: E402

# 顿号「、」和斜杠「/」不作为分隔符：实际数据里它们是标签内部的合法字符
TAG_SEPARATORS = re.compile(r"[,，;；|]")
BAD_TAG_SQL = "tag REGEXP '[,，;；|]'"


def split_tags(*parts: str | None) -> list[str]:
    """把高德的多标签字符串拆成单标签，去空白、去重、截断 32 字。"""
    collected: list[str] = []
    for part in parts:
        if not part:
            continue
        for piece in TAG_SEPARATORS.split(str(part)):
            tag = piece.strip()
            if tag:
                collected.append(tag[:32])
    return list(dict.fromkeys(collected))


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true", help="只统计，不提交事务")
    args = parser.parse_args()

    conn = connect(load_env())
    scanned = inserted = deleted = fallback = 0
    try:
        with conn.cursor() as cur:
            cur.execute(f"SELECT COUNT(*) FROM poi_tag WHERE {BAD_TAG_SQL}")
            before = cur.fetchone()[0]
            print(f"待修复的整串标签行：{before}")

            cur.execute(f"SELECT DISTINCT poi_id FROM poi_tag WHERE {BAD_TAG_SQL}")
            poi_ids = [row[0] for row in cur.fetchall()]
            print(f"涉及 POI：{len(poi_ids)} 个")

            for index, poi_id in enumerate(poi_ids, start=1):
                tags: list[str] = []
                cur.execute("SELECT raw_json FROM poi WHERE id = %s", (poi_id,))
                row = cur.fetchone()
                if row and row[0]:
                    try:
                        raw = json.loads(row[0])
                        business = raw.get("business") or {}
                        tags = split_tags(business.get("keytag"), business.get("rectag"))
                    except (json.JSONDecodeError, TypeError):
                        tags = []
                if not tags:
                    # raw_json 缺失或没有 business，退化为拆解现有整串
                    cur.execute(
                        f"SELECT tag FROM poi_tag WHERE poi_id = %s AND {BAD_TAG_SQL}", (poi_id,)
                    )
                    tags = split_tags(*[r[0] for r in cur.fetchall()])
                    fallback += 1
                if not tags:
                    continue

                cur.executemany(
                    "INSERT IGNORE INTO poi_tag (poi_id, tag, weight, source)"
                    " VALUES (%s, %s, %s, %s)",
                    [(poi_id, tag, 1.0, "amap") for tag in tags],
                )
                inserted += cur.rowcount
                cur.execute(
                    f"DELETE FROM poi_tag WHERE poi_id = %s AND {BAD_TAG_SQL}", (poi_id,)
                )
                deleted += cur.rowcount
                scanned += 1

                if index % 500 == 0:
                    print(f"  已处理 {index}/{len(poi_ids)}")

            cur.execute(f"SELECT COUNT(*) FROM poi_tag WHERE {BAD_TAG_SQL}")
            after = cur.fetchone()[0]
            cur.execute("SELECT COUNT(*) FROM poi_tag")
            total = cur.fetchone()[0]

        if args.dry_run:
            conn.rollback()
            print("dry-run：事务已回滚")
        else:
            conn.commit()

        print(
            f"处理 POI {scanned} 个，新增标签 {inserted} 条，删除整串 {deleted} 行，"
            f"raw_json 降级 {fallback} 个"
        )
        print(f"剩余整串标签行：{after}，当前标签总数：{total}")
    finally:
        conn.close()


if __name__ == "__main__":
    main()
