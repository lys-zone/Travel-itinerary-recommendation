"""S2.5 POI 数据清洗

解决三类问题：
  1. 子景点颗粒度过细 —— 按「主景点-子景点」命名前缀归并分组；
     只有亭/桥/像/碑/停车场这类「景点内微设施」标记为不可规划（plannable=0），
     花港观鱼、岳王庙这类真实景点仍保留为独立规划对象；
  2. 收费属性缺失 —— 按类别规则标注 fee_type（规则估计，不伪造票价）；
  3. 质量体检 —— 坐标异常、字段缺失、疑似重复，产出报告。

用法：
    python scripts/clean_pois.py --migrate     # 加字段（幂等）
    python scripts/clean_pois.py --group       # 景点分组 + 微设施标记
    python scripts/clean_pois.py --fee         # 收费属性标注
    python scripts/clean_pois.py --report      # 生成/刷新清洗报告
    python scripts/clean_pois.py --all         # 以上全部
"""

from __future__ import annotations

import argparse
import re
import sys
from collections import defaultdict
from datetime import datetime
from pathlib import Path

import pymysql

ROOT = Path(__file__).resolve().parents[1]
REPORT_PATH = ROOT / "docs" / "数据清洗报告.md"

sys.path.insert(0, str(ROOT / "scripts"))
from collect_pois import AmapClient, save_pois  # noqa: E402

# 高德库中缺失或被拆散的核心地标，用关键字搜索补录（真实数据，非人工编造）
LANDMARK_KEYWORDS = (
    # 景点
    "西湖", "雷峰塔", "断桥残雪", "苏堤", "白堤", "灵隐寺", "西溪湿地", "宋城",
    "河坊街", "京杭大运河", "六和塔", "九溪烟树", "龙井村", "湘湖", "良渚古城遗址",
    "浙江省博物馆", "中国丝绸博物馆", "胡雪岩故居", "城隍阁", "武林夜市",
    # 核心购物点：白名单化后购物池偏小，用关键词补录真实商场与商业街
    "湖滨银泰in77", "湖滨步行街", "杭州解百", "国大城市广场", "杭州嘉里中心",
    "杭州来福士", "杭州万象城", "南宋御街", "清河坊", "中国丝绸城", "杭州大厦",
    "吴山夜市",
)

# 参与归并的类别。只用风景名胜，避免把「7-11」「左邻·右舍」这类品牌名误合并
MERGE_CATEGORY = "风景名胜"
SEPARATORS = ("-", "—")

# 景点内微设施关键词：命中则视为不可独立规划的子项
MICRO_KEYWORDS = (
    "亭", "桥", "像", "碑", "井", "廊", "墙", "门", "塔", "墓", "泉", "池",
    "码头", "入口", "出口", "停车场", "游客中心", "售票", "卫生间", "洗手间",
    "商店", "小卖部", "驿站", "广场", "遗址", "洞", "山门", "牌坊", "观景台",
    "雕塑", "石刻", "石阶", "石碑", "石桥", "石塔",
)

# 收费属性规则：按三级类别判断
FREE_CATEGORIES = {"公园", "公园广场", "城市广场", "教堂", "纪念馆"}
PAID_CATEGORIES = {"寺庙道观"}

# 旅游类目白名单：购物/科教只保留明确是"去处"的二级类别，其余默认排除。
# 相比人工枚举黑名单，白名单不会遗漏；规则集中在此处，Python 与 Java 共用 poi.plannable。
KEEP_CATEGORY_L2 = {
    "购物服务": ("商场", "特色商业街"),
    "科教文化服务": ("博物馆", "美术馆", "图书馆", "展览馆", "文化宫", "科技馆"),
}
# 大杂项类别：内部混有真去处与生活服务，按名称救回，减少白名单误伤
RESCUE_CATEGORY_L2 = ("购物相关场所", "科教文化场所")
RESCUE_NAME_WORDS = {
    "购物服务": ("购物中心", "步行街", "商业街", "文创", "书店", "夜市"),
    "科教文化服务": ("文化馆", "非遗", "艺术馆", "博物馆", "美术馆", "展览",
                     "图书馆", "科技馆", "剧院", "剧场", "音乐厅", "纪念馆"),
}
# 救回排除词：教育培训、售楼处、场馆内部设施都不是独立去处
RESCUE_BLOCK_WORDS = (
    "培训", "少儿", "校区", "学堂", "画室", "工作室", "教育", "课程",
    "托育", "幼儿园", "研究院", "咨询", "中介", "办事处",
    "生活艺术馆", "行政楼", "讲解处", "自习室",
)
# 白名单内仍混有批发市场、台球厅、写字楼等噪声，按名称二次剔除
NOISE_NAME_WORDS = (
    "批发", "高炉", "大草坪", "台球", "棋牌", "商贸中心", "商务中心",
    "写字楼", "紫金港", "产业园", "科技园", "展示中心",
)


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


def connect(env: dict):
    return pymysql.connect(
        host=env.get("MYSQL_HOST", "127.0.0.1"),
        port=int(env.get("MYSQL_PORT", 3306)),
        user=env.get("MYSQL_USER", "root"),
        password=env.get("MYSQL_PASSWORD", ""),
        database=env.get("MYSQL_DB", "travel_rec"),
        charset="utf8mb4",
        autocommit=False,
    )


def columns_of(cur, table: str) -> set[str]:
    cur.execute(
        "SELECT column_name FROM information_schema.columns"
        " WHERE table_schema='travel_rec' AND table_name=%s",
        (table,),
    )
    return {row[0] for row in cur.fetchall()}


def fill_landmarks(conn, env: dict) -> None:
    """用关键字搜索补录核心地标。

    背景：网格铺网采集按 typecode 过滤，会漏掉「西湖」「雷峰塔」这类主景点，
    结果只剩一堆子项。这里按关键词定向搜索，取名称最贴近、评分最高的一条补录。
    """
    key = env.get("AMAP_KEY", "")
    if not key:
        print("[跳过] 未配置 AMAP_KEY")
        return
    client = AmapClient(key, 2.0, None)
    inserted = 0
    for keyword in LANDMARK_KEYWORDS:
        try:
            payload = client.get(
                "/v5/place/text",
                {
                    "keywords": keyword,
                    "region": "330100",
                    "city_limit": "true",
                    "page_size": 5,
                    "show_fields": "business,photos",
                },
            )
        except RuntimeError as exc:
            print(f"[失败] {keyword}：{exc}")
            continue

        # 06 购物 / 11 风景 / 14 科教；补录购物地标需要 06
        candidates = [
            p for p in payload.get("pois", [])
            if str(p.get("adcode", "")).startswith("3301")
            and str(p.get("typecode", "")).split("|")[0].startswith(("06", "11", "14"))
        ]
        if not candidates:
            print(f"[未命中] {keyword}")
            continue

        def rank(poi: dict) -> tuple:
            """名称越贴近关键词越优先：完全一致 > 包含且更短 > 其他；同档比评分。"""
            name = poi.get("name", "")
            closeness = 0 if name == keyword else (1 if keyword in name else 2)
            rating = float((poi.get("business") or {}).get("rating") or 0)
            return (closeness, len(name), -rating)

        best = sorted(candidates, key=rank)[0]
        if save_pois(conn, [best], "330100"):
            conn.commit()
            inserted += 1
            print(f"[补录] {keyword:<8} → {best.get('name')}")
    print(f"补录完成，新增/更新 {inserted} 条，调用 {client.calls} 次")


def migrate(conn) -> None:
    """按字段存在性逐条加列/改名，可重复执行。"""
    with conn.cursor() as cur:
        existing = columns_of(cur, "poi")

        if "group_key" not in existing:
            cur.execute(
                "ALTER TABLE poi ADD COLUMN group_key VARCHAR(64) NULL"
                " COMMENT '景点分组键（主景点名）'"
            )
            print("[新增] group_key")

        # 早期版本叫 is_representative，语义已修正为「是否可独立规划」
        if "plannable" not in existing:
            if "is_representative" in existing:
                cur.execute(
                    "ALTER TABLE poi CHANGE COLUMN is_representative plannable TINYINT NOT NULL"
                    " DEFAULT 1 COMMENT '1 可独立规划 0 景点内微设施'"
                )
                print("[改名] is_representative → plannable")
            else:
                cur.execute(
                    "ALTER TABLE poi ADD COLUMN plannable TINYINT NOT NULL DEFAULT 1"
                    " COMMENT '1 可独立规划 0 景点内微设施'"
                )
                print("[新增] plannable")

        if "fee_type" not in existing:
            cur.execute(
                "ALTER TABLE poi ADD COLUMN fee_type TINYINT NOT NULL DEFAULT 2"
                " COMMENT '0 免费 1 收费 2 未知'"
            )
            print("[新增] fee_type")

        if "plannable_reason" not in existing:
            cur.execute(
                "ALTER TABLE poi ADD COLUMN plannable_reason VARCHAR(64) NULL"
                " COMMENT '不可推荐原因：micro 微设施 / category_l2 类目 / category_l3 关键词'"
            )
            print("[新增] plannable_reason")

        cur.execute(
            "SELECT index_name FROM information_schema.statistics"
            " WHERE table_schema='travel_rec' AND table_name='poi'"
            " AND index_name='idx_group_key'"
        )
        if not cur.fetchone():
            cur.execute("ALTER TABLE poi ADD KEY idx_group_key (group_key)")
            print("[新增] 索引 idx_group_key")
    conn.commit()


def split_parent(name: str) -> tuple[str | None, str | None]:
    for sep in SEPARATORS:
        if sep in name:
            head, tail = name.split(sep, 1)
            return head.strip(), tail.strip()
    return None, None


def is_micro(child: str | None) -> bool:
    if not child:
        return False
    return any(child.endswith(keyword) for keyword in MICRO_KEYWORDS)


def build_groups(rows: list[tuple]) -> tuple[dict, list[dict]]:
    """按 (区县, 主景点名) 分组，返回 {poi_id: (group_key, plannable)} 与分组明细。"""
    scenic = [r for r in rows if r[4] == MERGE_CATEGORY]

    parsed = []
    prefixes = set()
    for poi_id, name, adname, rating, _ in scenic:
        parent, child = split_parent(name)
        if parent and len(parent) >= 2 and child:
            parsed.append((poi_id, name, adname, rating, child))
            prefixes.add(parent)

    # 名称恰好等于分组键的「父景点」本身也要纳入组内，作为首选代表
    buckets: dict[tuple[str, str], list] = defaultdict(list)
    for poi_id, name, adname, rating, child in parsed:
        buckets[(adname, split_parent(name)[0])].append((poi_id, name, rating, child))
    for poi_id, name, adname, rating, _ in scenic:
        if name in prefixes and not any(sep in name for sep in SEPARATORS):
            buckets[(adname, name)].append((poi_id, name, rating, None))

    updates: dict[int, tuple[str, int]] = {}
    groups = []
    for (adname, group_key), members in buckets.items():
        if len(members) < 2:
            continue

        exact = [m for m in members if m[1] == group_key]
        plannable_members = [m for m in members if not is_micro(m[3])]
        if exact:
            representative = exact[0][0]
        elif plannable_members:
            representative = sorted(plannable_members, key=lambda m: (-(m[2] or 0), len(m[1])))[0][0]
        else:
            representative = sorted(members, key=lambda m: (-(m[2] or 0), len(m[1])))[0][0]

        for poi_id, _, _, child in members:
            updates[poi_id] = (group_key, 0 if is_micro(child) else 1)

        groups.append(
            {
                "adname": adname,
                "group_key": group_key,
                "count": len(members),
                "micro": sum(1 for m in members if is_micro(m[3])),
                "representative": representative,
                "names": [m[1] for m in members],
            }
        )

    groups.sort(key=lambda g: g["count"], reverse=True)
    return updates, groups


def group_sub_pois(conn) -> list[dict]:
    with conn.cursor() as cur:
        cur.execute(
            "SELECT id, name, adname, rating, category_l1 FROM poi WHERE category_l1=%s",
            (MERGE_CATEGORY,),
        )
        rows = cur.fetchall()

        # 只重置本阶段负责的记录，不影响类目过滤结果，使 --group 可独立幂等重跑
        cur.execute(
            "UPDATE poi SET group_key=NULL, plannable=1, plannable_reason=NULL"
            " WHERE plannable_reason='micro' OR group_key IS NOT NULL"
        )

        updates, groups = build_groups(rows)
        if updates:
            cur.executemany(
                "UPDATE poi SET group_key=%s, plannable=%s, plannable_reason=%s WHERE id=%s",
                [(key, flag, "micro" if flag == 0 else None, poi_id)
                 for poi_id, (key, flag) in updates.items()],
            )
    conn.commit()
    micro = sum(1 for _, (_, flag) in updates.items() if flag == 0)
    print(f"归并 {len(groups)} 个景点组，涉及 {len(updates)} 条 POI，其中微设施 {micro} 条")
    return groups


def _main_name(name: str) -> str:
    """取括号前的主名称，避免分店名（如「XX店(购物中心店)」）参与救回匹配。"""
    return re.split(r"[（(]", str(name))[0].strip()


def tag_categories(conn) -> dict:
    """白名单化：购物/科教只保留明确是"去处"的二级类别，大杂项按名称救回。

    只重置本阶段负责的记录，不影响微设施标记，使 --category 可独立幂等重跑。
    规则只作用于推荐与规划，搜索接口不过滤 plannable，误伤可在搜索中找回。
    """
    with conn.cursor() as cur:
        # 重置本阶段负责的记录（含旧的 category_* 与 whitelist，以及无分组的历史 0）
        cur.execute(
            "UPDATE poi SET plannable=1, plannable_reason=NULL"
            " WHERE plannable_reason IN ('category_l2','category_l3','whitelist')"
            " OR (plannable=0 AND group_key IS NULL)"
        )
        reset = cur.rowcount

        cur.execute(
            "SELECT id, name, category_l1, category_l2 FROM poi WHERE status=1"
            " AND category_l1 IN ('购物服务','科教文化服务')"
        )
        rows = cur.fetchall()

        blocked = []
        for poi_id, name, l1, l2 in rows:
            l2 = l2 or ""
            whitelisted = l2 in KEEP_CATEGORY_L2.get(l1, ())
            keep = whitelisted
            if not keep and l2 in RESCUE_CATEGORY_L2:
                main = _main_name(name)
                keep = (any(w in main for w in RESCUE_NAME_WORDS.get(l1, ()))
                        and not any(w in str(name) for w in RESCUE_BLOCK_WORDS))
            # 白名单内混有批发市场、台球厅、写字楼等噪声；救回记录不再套用，避免误伤文创店
            if keep and whitelisted and any(w in str(name) for w in NOISE_NAME_WORDS):
                keep = False
            if keep:
                continue
            blocked.append(poi_id)

        for i in range(0, len(blocked), 1000):
            chunk = blocked[i:i + 1000]
            placeholders = ",".join(["%s"] * len(chunk))
            cur.execute(
                f"UPDATE poi SET plannable=0, plannable_reason='whitelist'"
                f" WHERE id IN ({placeholders})",
                chunk,
            )

        cur.execute(
            "SELECT plannable_reason, COUNT(*) FROM poi WHERE plannable=0"
            " GROUP BY plannable_reason ORDER BY plannable_reason"
        )
        dist = dict(cur.fetchall())
    conn.commit()
    kept = len(rows) - len(blocked)
    print(f"白名单化：购物/科教 {len(rows)} 条，保留 {kept}、排除 {len(blocked)}，分布 {dist}")
    return {"kept": kept, "blocked": len(blocked), "dist": dist}


def tag_fee_type(conn) -> dict:
    with conn.cursor() as cur:
        cur.execute("UPDATE poi SET fee_type=2")
        free_sql = "UPDATE poi SET fee_type=0 WHERE category_l3 IN (%s)" % ",".join(
            ["%s"] * len(FREE_CATEGORIES)
        )
        cur.execute(free_sql, tuple(FREE_CATEGORIES))
        free_count = cur.rowcount
        paid_sql = "UPDATE poi SET fee_type=1 WHERE category_l3 IN (%s)" % ",".join(
            ["%s"] * len(PAID_CATEGORIES)
        )
        cur.execute(paid_sql, tuple(PAID_CATEGORIES))
        paid_count = cur.rowcount
        cur.execute("SELECT fee_type, COUNT(*) FROM poi GROUP BY fee_type ORDER BY fee_type")
        dist = dict(cur.fetchall())
    conn.commit()
    print(f"收费属性标注：免费 {free_count}，收费 {paid_count}")
    return {"free": free_count, "paid": paid_count, "dist": dist}


def quality_metrics(conn) -> dict:
    with conn.cursor() as cur:
        m = {}
        cur.execute("SELECT COUNT(*) FROM poi")
        m["total"] = cur.fetchone()[0]

        cur.execute(
            "SELECT COUNT(*) FROM poi WHERE lng NOT BETWEEN 118 AND 123"
            " OR lat NOT BETWEEN 29 AND 32"
        )
        m["coord_outlier"] = cur.fetchone()[0]

        cur.execute("SELECT COUNT(*) FROM poi WHERE rating IS NULL")
        m["rating_missing"] = cur.fetchone()[0]

        cur.execute("SELECT COUNT(*) FROM poi WHERE open_time_raw IS NULL")
        m["hours_missing"] = cur.fetchone()[0]

        cur.execute(
            """SELECT COUNT(*) FROM (
                   SELECT name, ROUND(lng,5) lng5, ROUND(lat,5) lat5, COUNT(*) c
                   FROM poi GROUP BY name, lng5, lat5 HAVING c > 1
               ) t"""
        )
        m["dup_groups"] = cur.fetchone()[0]

        cur.execute("SELECT COUNT(*) FROM poi WHERE plannable_reason='micro'")
        m["micro"] = cur.fetchone()[0]

        cur.execute(
            "SELECT COUNT(*) FROM poi WHERE plannable=0"
            " AND COALESCE(plannable_reason,'') <> 'micro'"
        )
        m["category_blocked"] = cur.fetchone()[0]

        cur.execute(
            "SELECT plannable_reason, COUNT(*) FROM poi WHERE plannable=0"
            " GROUP BY plannable_reason ORDER BY plannable_reason"
        )
        m["plannable_dist"] = cur.fetchall()

        cur.execute("SELECT COUNT(DISTINCT group_key) FROM poi WHERE group_key IS NOT NULL")
        m["group_count"] = cur.fetchone()[0]

        cur.execute(
            """SELECT category_l3, COUNT(*) c FROM poi
               WHERE category_l1='风景名胜' GROUP BY category_l3 ORDER BY c DESC"""
        )
        m["scenic_l3"] = cur.fetchall()

        cur.execute(
            """SELECT group_key, adname, COUNT(*) c,
                      SUM(plannable=0) micro FROM poi
               WHERE group_key IS NOT NULL GROUP BY group_key, adname
               ORDER BY c DESC LIMIT 10"""
        )
        m["top_groups"] = cur.fetchall()
    return m


def sample_groups(conn, limit: int = 4) -> list[tuple]:
    with conn.cursor() as cur:
        cur.execute(
            """SELECT group_key, adname FROM poi WHERE group_key IS NOT NULL
               GROUP BY group_key, adname ORDER BY COUNT(*) DESC LIMIT %s""",
            (limit,),
        )
        samples = []
        for group_key, adname in cur.fetchall():
            cur.execute(
                """SELECT name, rating, plannable FROM poi
                   WHERE group_key=%s AND adname=%s
                   ORDER BY plannable DESC, rating DESC LIMIT 6""",
                (group_key, adname),
            )
            samples.append((group_key, adname, cur.fetchall()))
    return samples


def write_report(conn, fee_stats: dict | None) -> None:
    m = quality_metrics(conn)
    samples = sample_groups(conn)
    now = datetime.now().strftime("%Y-%m-%d %H:%M")

    def pct(value: int) -> str:
        return f"{value / m['total'] * 100:.1f}%" if m["total"] else "0.0%"

    lines = [
        "# POI 数据清洗报告",
        "",
        f"> 生成时间：{now}　脚本：`scripts/clean_pois.py`",
        "",
        "## 1. 规模与质量体检",
        "",
        "| 指标 | 数值 | 说明 |",
        "| --- | --- | --- |",
        f"| POI 总数 | {m['total']} | — |",
        f"| 坐标越界 | {m['coord_outlier']} | 经纬度超出杭州合理范围 |",
        f"| 缺评分 | {m['rating_missing']}（{pct(m['rating_missing'])}） | 景点类天然缺失 |",
        f"| 缺营业时间 | {m['hours_missing']}（{pct(m['hours_missing'])}） | 规划时按类别默认值处理 |",
        f"| 疑似重复组 | {m['dup_groups']} | 同名且坐标一致，未自动删除 |",
        f"| 景点分组数 | {m['group_count']} | 按「主景点-子景点」前缀归并 |",
        f"| 微设施（不可独立规划） | {m['micro']}（{pct(m['micro'])}） | 亭/桥/像/碑/停车场等 |",
        f"| 非旅游类目（不可推荐） | {m['category_blocked']}（{pct(m['category_blocked'])}） | 培训机构/专卖店/建材市场等 |",
        "",
        "### 1.1 不可推荐原因分布",
        "",
        "| plannable_reason | 数量 | 说明 |",
        "| --- | --- | --- |",
    ]
    reason_label = {"micro": "景点内微设施", "whitelist": "非白名单类目",
                    "category_l2": "旧版类目规则", "category_l3": "旧版关键词规则"}
    for reason, count in m["plannable_dist"]:
        lines.append(f"| {reason} | {count} | {reason_label.get(reason, '-')} |")

    lines += [
        "",
        "## 2. 景点子类别分布",
        "",
        "| 三级类别 | 数量 |",
        "| --- | --- |",
    ]
    for name, count in m["scenic_l3"]:
        if "|" in name:
            continue  # 合并 typecode 的残留，单独统计意义不大
        lines.append(f"| {name} | {count} |")

    lines += [
        "",
        "## 3. 分组规模 Top 10",
        "",
        "| 主景点 | 区县 | 组内 POI | 其中微设施 |",
        "| --- | --- | --- | --- |",
    ]
    for group_key, adname, count, micro in m["top_groups"]:
        lines.append(f"| {group_key} | {adname} | {count} | {micro or 0} |")

    lines += ["", "## 4. 分组抽样验证", ""]
    for group_key, adname, members in samples:
        lines.append(f"**{group_key}**（{adname}）：")
        for name, rating, plannable in members:
            mark = "可规划" if plannable else "微设施"
            lines.append(f"- [{mark}] {name}（评分 {rating if rating is not None else '无'}）")
        lines.append("")

    if fee_stats:
        lines += [
            "## 5. 收费属性标注",
            "",
            "| fee_type | 含义 | 数量 |",
            "| --- | --- | --- |",
            f"| 0 | 免费（公园/广场/教堂/纪念馆） | {fee_stats['dist'].get(0, 0)} |",
            f"| 1 | 收费（寺庙道观） | {fee_stats['dist'].get(1, 0)} |",
            f"| 2 | 未知 | {fee_stats['dist'].get(2, 0)} |",
            "",
            "> 说明：高德不提供门票价格，此处仅按类别给出「免费/收费/未知」三态标记，"
            "不伪造具体票价。`poi.ticket_price` 保留给管理端人工维护。",
            "",
        ]

    lines += [
        "## 6. 规则说明与局限",
        "",
        "**归并规则**：仅对 `风景名胜` 类别、名称含 `-` 或 `—` 的 POI 按前缀分组；"
        "子项名称以微设施关键词结尾（亭/桥/像/碑/停车场/游客中心等）时标记 `plannable=0`，"
        "其余保持可独立规划，因此 `杭州西湖风景名胜区-花港观鱼` 仍是一个可选景点。",
        "",
        "**类目规则**：购物服务只保留商场/特色商业街，科教文化服务只保留博物馆/美术馆/图书馆/"
        "展览馆/文化宫/科技馆；「购物相关场所」「科教文化场所」两个大杂项按主名称救回"
        "购物中心/文创/书店/非遗/艺术馆等真去处，并排除培训、售楼处、场馆内部设施。"
        "该字段同时供算法服务与 Java 降级查询读取，两侧共用同一份事实来源（TD-32）。",
        "",
        "**已知局限**：",
        "",
        "1. 未覆盖别名：`雷峰塔` 在高德库中不存在独立 POI，只有酒店名称包含该词。",
        "2. 同名连锁店（兔喜驿站、沙县小吃）属正常多分店，不是重复数据，未删除。",
        "3. 含「周一闭馆」等复杂营业规则的 POI 仍保留原文，未结构化。",
        "",
    ]
    REPORT_PATH.parent.mkdir(parents=True, exist_ok=True)
    REPORT_PATH.write_text("\n".join(lines), encoding="utf-8")
    print(f"清洗报告：{REPORT_PATH}")


def main() -> None:
    parser = argparse.ArgumentParser(description="POI 数据清洗")
    parser.add_argument("--migrate", action="store_true")
    parser.add_argument("--fill", action="store_true", help="按关键词补录核心地标（消耗少量配额）")
    parser.add_argument("--group", action="store_true")
    parser.add_argument("--category", action="store_true", help="按非旅游类目重算 plannable")
    parser.add_argument("--fee", action="store_true")
    parser.add_argument("--report", action="store_true")
    parser.add_argument("--all", action="store_true")
    args = parser.parse_args()

    run_all = args.all or not any([args.migrate, args.fill, args.group, args.category,
                                   args.fee, args.report])
    env = load_env()
    conn = connect(env)
    fee_stats = None
    try:
        if run_all or args.migrate or args.group or args.category:
            migrate(conn)
        if args.fill:
            fill_landmarks(conn, env)
        if run_all or args.group:
            group_sub_pois(conn)
        if run_all or args.category:
            tag_categories(conn)
        if run_all or args.fee:
            fee_stats = tag_fee_type(conn)
        if run_all or args.report:
            write_report(conn, fee_stats)
    finally:
        conn.close()


if __name__ == "__main__":
    main()
