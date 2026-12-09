"""高德 POI 采集器（单城市、按区县网格铺网、断点续采、幂等入库）

对应任务书 S2 阶段。核心设计：
  1. 区县边界外接矩形 → 生成等距网格点 → 周边搜索，避免关键字模糊匹配引入噪声；
  2. 类别白名单用 typecode 前缀过滤（风景/餐饮/购物/住宿/科教文化/体育休闲/交通设施）；
  3. 每个网格单独落 collect_task，失败可重跑，重跑靠 amap_id 幂等 upsert；
  4. 原始响应片段存 poi.raw_json，满足数据溯源要求。

用法：
    python scripts/collect_pois.py --init                       # 建库建表
    python scripts/collect_pois.py --dry-run                    # 只看会生成多少网格
    python scripts/collect_pois.py --max-calls 30               # 小规模试跑
    python scripts/collect_pois.py                              # 正式采集主城区
    python scripts/collect_pois.py --districts 330109 --types "110000|050000"
    python scripts/collect_pois.py --stats                      # 查看入库统计

配置来自项目根目录 .env（参考 .env.example）：
    AMAP_KEY / MYSQL_HOST / MYSQL_PORT / MYSQL_USER / MYSQL_PASSWORD / MYSQL_DB
"""

from __future__ import annotations

import argparse
import json
import math
import re
import sys
import time
from pathlib import Path
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import urlopen

import pymysql

ROOT = Path(__file__).resolve().parents[1]
SCHEMA_FILE = ROOT / "docs" / "db" / "01_data_layer.sql"
BASE_URL = "https://restapi.amap.com"

# 杭州主城区：上城、拱墅、西湖、滨江
DEFAULT_CITY = "330100"
DEFAULT_DISTRICTS = "330102,330105,330106,330108"
# 风景名胜 | 餐饮 | 购物 | 住宿 | 科教文化
DEFAULT_TYPES = "110000|050000|060000|100000|140000"
DEFAULT_RADIUS = 3000
DEFAULT_SPACING = 3000
DEFAULT_QPS = 3.0
DEFAULT_MAX_PAGES = 4

KEEP_ADCODE_PREFIX = "3301"  # 只保留杭州市辖区的 POI


# ------------------------------------------------------------------
# 配置
# ------------------------------------------------------------------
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


# ------------------------------------------------------------------
# 工具函数
# ------------------------------------------------------------------
# 高德 keytag / rectag 用逗号与竖线分隔多个标签；顿号与斜杠是标签内部合法字符，不拆
TAG_SEPARATORS = re.compile(r"[,，;；|]")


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


def geohash(lng: float, lat: float, precision: int = 9) -> str:
    """计算 geohash，用于邻域召回的空间索引。"""
    base32 = "0123456789bcdefghjkmnpqrstuvwxyz"
    lat_range, lng_range = [-90.0, 90.0], [-180.0, 180.0]
    result, bit, ch, even = [], 0, 0, True
    while len(result) < precision:
        if even:
            mid = (lng_range[0] + lng_range[1]) / 2
            if lng > mid:
                ch = ch * 2 + 1
                lng_range[0] = mid
            else:
                ch = ch * 2
                lng_range[1] = mid
        else:
            mid = (lat_range[0] + lat_range[1]) / 2
            if lat > mid:
                ch = ch * 2 + 1
                lat_range[0] = mid
            else:
                ch = ch * 2
                lat_range[1] = mid
        even = not even
        bit += 1
        if bit == 5:
            result.append(base32[ch])
            bit, ch = 0, 0
    return "".join(result)


def parse_polyline(polyline: str) -> list[list[tuple[float, float]]]:
    """高德 polyline：环之间用 | 分隔，环内用 ; 分隔经纬度。"""
    rings = []
    for ring_text in polyline.split("|"):
        points = []
        for pair in ring_text.split(";"):
            if not pair.strip():
                continue
            lng, lat = pair.split(",")
            points.append((float(lng), float(lat)))
        if len(points) >= 3:
            rings.append(points)
    return rings


def point_in_rings(lng: float, lat: float, rings: list[list[tuple[float, float]]]) -> bool:
    """射线法判断点是否落在任一环内。"""
    for ring in rings:
        inside = False
        j = len(ring) - 1
        for i in range(len(ring)):
            xi, yi = ring[i]
            xj, yj = ring[j]
            if (yi > lat) != (yj > lat):
                x_cross = (xj - xi) * (lat - yi) / (yj - yi) + xi
                if lng < x_cross:
                    inside = not inside
            j = i
        if inside:
            return True
    return False


def bbox_of(rings: list[list[tuple[float, float]]]) -> tuple[float, float, float, float]:
    lngs = [p[0] for ring in rings for p in ring]
    lats = [p[1] for ring in rings for p in ring]
    return min(lngs), max(lngs), min(lats), max(lats)


def grid_points(rings, spacing: int) -> list[tuple[float, float]]:
    """在区县边界内生成等距网格点（间距单位：米）。"""
    min_lng, max_lng, min_lat, max_lat = bbox_of(rings)
    lat_step = spacing / 111_320.0
    mean_lat = (min_lat + max_lat) / 2
    lng_step = spacing / (111_320.0 * math.cos(math.radians(mean_lat)))

    points = []
    lat = min_lat + lat_step / 2
    while lat <= max_lat:
        lng = min_lng + lng_step / 2
        while lng <= max_lng:
            if point_in_rings(lng, lat, rings):
                points.append((round(lng, 6), round(lat, 6)))
            lng += lng_step
        lat += lat_step
    return points


TIME_RANGE = re.compile(r"(\d{1,2})[:：](\d{2})\s*[-—~至到]\s*(\d{1,2})[:：](\d{2})")


def parse_hours(raw: str | None) -> list[tuple[int, str, str, int]]:
    """把营业时间文本解析成 (weekday, open, close, is_closed)。

    只处理能可靠识别的模式；解析不出来的一律返回空，原文仍留在 poi.open_time_raw。
    """
    if not raw:
        return []
    text = raw.strip()
    if "闭" in text and "不闭" not in text:
        return []  # 含闭馆/闭园信息，规则复杂，先不结构化

    if "24小时" in text or "全天" in text:
        return [(d, "00:00", "23:59", 0) for d in range(1, 8)]

    match = TIME_RANGE.search(text)
    if not match:
        return []
    open_h, open_m, close_h, close_m = match.groups()
    open_time = f"{int(open_h):02d}:{open_m}"
    # 高德常见 "00:00-24:00"（表示通宵），MySQL TIME 上限是 23:59:59
    close_time = "23:59" if int(close_h) >= 24 else f"{int(close_h):02d}:{close_m}"
    if int(open_h) >= 24:
        open_time = "00:00"

    if "周一至周五" in text or "工作日" in text:
        days = range(1, 6)
    elif "周一至周六" in text:
        days = range(1, 7)
    elif "周末" in text and "周一" not in text:
        days = range(6, 8)
    else:
        days = range(1, 8)
    return [(d, open_time, close_time, 0) for d in days]


def to_float(value):
    try:
        text = str(value).strip()
        if text in ("", "[]", "None"):
            return None
        return float(text)
    except (TypeError, ValueError):
        return None


# ------------------------------------------------------------------
# 高德客户端
# ------------------------------------------------------------------
class AmapClient:
    def __init__(self, key: str, qps: float, max_calls: int | None):
        self.key = key
        self.interval = 1.0 / qps if qps > 0 else 0
        self.max_calls = max_calls
        self.calls = 0
        self._last = 0.0

    @property
    def exhausted(self) -> bool:
        return self.max_calls is not None and self.calls >= self.max_calls

    def get(self, path: str, params: dict) -> dict:
        if self.exhausted:
            raise RuntimeError("达到 --max-calls 上限，停止调用")

        wait = self.interval - (time.perf_counter() - self._last)
        if wait > 0:
            time.sleep(wait)

        url = f"{BASE_URL}{path}?{urlencode({**params, 'key': self.key})}"
        try:
            with urlopen(url, timeout=15) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
        except URLError as exc:
            raise RuntimeError(f"{path} 网络异常：{exc}") from exc
        finally:
            self._last = time.perf_counter()
            self.calls += 1

        if payload.get("status") != "1":
            raise RuntimeError(
                f"{path} 失败 infocode={payload.get('infocode')} info={payload.get('info')}"
            )
        return payload


# ------------------------------------------------------------------
# 数据库
# ------------------------------------------------------------------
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


def init_schema(env: dict) -> None:
    """执行 DDL（去掉注释行后按分号切分）。"""
    sql_text = SCHEMA_FILE.read_text(encoding="utf-8")
    statements = []
    buffer = []
    for line in sql_text.splitlines():
        if line.strip().startswith("--"):
            continue
        buffer.append(line)
        if line.strip().endswith(";"):
            statement = "\n".join(buffer).strip().rstrip(";")
            if statement:
                statements.append(statement)
            buffer = []

    conn = pymysql.connect(
        host=env.get("MYSQL_HOST", "127.0.0.1"),
        port=int(env.get("MYSQL_PORT", 3306)),
        user=env.get("MYSQL_USER", "root"),
        password=env.get("MYSQL_PASSWORD", ""),
        charset="utf8mb4",
        autocommit=True,
    )
    with conn.cursor() as cur:
        for statement in statements:
            cur.execute(statement)
    conn.close()
    print(f"DDL 执行完成，共 {len(statements)} 条语句")


UPSERT_POI = """
INSERT INTO poi (amap_id, name, typecode, category_l1, category_l2, category_l3,
                 city_adcode, adcode, pname, cityname, adname, address, business_area,
                 tel, rating, avg_cost, open_time_raw, lng, lat, geohash, source,
                 raw_json, status)
VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,'amap',%s,1)
ON DUPLICATE KEY UPDATE
    name=VALUES(name), typecode=VALUES(typecode),
    category_l1=VALUES(category_l1), category_l2=VALUES(category_l2),
    category_l3=VALUES(category_l3), city_adcode=VALUES(city_adcode),
    adcode=VALUES(adcode), pname=VALUES(pname), cityname=VALUES(cityname),
    adname=VALUES(adname), address=VALUES(address), business_area=VALUES(business_area),
    tel=VALUES(tel), rating=VALUES(rating), avg_cost=VALUES(avg_cost),
    open_time_raw=VALUES(open_time_raw), lng=VALUES(lng), lat=VALUES(lat),
    geohash=VALUES(geohash), raw_json=VALUES(raw_json), updated_at=NOW()
"""


def save_pois(conn, pois: list[dict], city_adcode: str) -> int:
    """批量写入 POI 及其标签/图片/营业时间，返回写入条数。"""
    rows, extras = [], []
    for poi in pois:
        amap_id = poi.get("id")
        location = poi.get("location", "")
        if not amap_id or "," not in location:
            continue
        lng, lat = (float(x) for x in location.split(","))

        categories = (poi.get("type") or "").split(";")
        categories += [None] * (3 - len(categories))
        business = poi.get("business") or {}

        row = (
            amap_id,
            poi.get("name", "")[:128],
            poi.get("typecode"),
            categories[0] and categories[0][:32],
            categories[1] and categories[1][:32],
            categories[2] and categories[2][:32],
            city_adcode,
            poi.get("adcode"),
            poi.get("pname"),
            poi.get("cityname"),
            poi.get("adname"),
            (poi.get("address") or "")[:255] or None,
            (business.get("business_area") or "")[:64] or None,
            (business.get("tel") or "")[:64] or None,
            to_float(business.get("rating")),
            to_float(business.get("cost")),
            (business.get("opentime_week") or "")[:255] or None,
            lng,
            lat,
            geohash(lng, lat),
            json.dumps(poi, ensure_ascii=False),
        )
        rows.append(row)

        # 高德的 keytag / rectag 是「逗号 + 竖线」分隔的多标签字符串，必须先拆开
        tags = split_tags(business.get("keytag"), business.get("rectag"))
        extras.append((amap_id, tags, poi.get("photos") or [], business.get("opentime_week")))

    if not rows:
        return 0

    with conn.cursor() as cur:
        cur.executemany(UPSERT_POI, rows)
        amap_ids = [str(r[0]) for r in rows]
        placeholders = ",".join(["%s"] * len(amap_ids))
        cur.execute(f"SELECT id, amap_id FROM poi WHERE amap_id IN ({placeholders})", amap_ids)
        id_map = {str(amap_id): pid for pid, amap_id in cur.fetchall()}

        poi_ids = list(id_map.values())
        if poi_ids:
            ph = ",".join(["%s"] * len(poi_ids))
            cur.execute(f"DELETE FROM poi_tag WHERE poi_id IN ({ph})", poi_ids)
            cur.execute(f"DELETE FROM poi_photo WHERE poi_id IN ({ph})", poi_ids)
            cur.execute(f"DELETE FROM poi_hours WHERE poi_id IN ({ph})", poi_ids)

        tag_rows, photo_rows, hour_rows = [], [], []
        for amap_id, tags, photos, open_raw in extras:
            pid = id_map.get(str(amap_id))
            if not pid:
                continue
            for tag in dict.fromkeys(tags):  # 去重且保序
                tag_rows.append((pid, tag[:32], 1.0, "amap"))
            for seq, photo in enumerate(photos[:6]):
                url = (photo.get("url") or "").strip()
                if url:
                    photo_rows.append((pid, seq, url[:512], (photo.get("title") or "")[:128] or None))
            for weekday, open_time, close_time, is_closed in parse_hours(open_raw):
                hour_rows.append((pid, weekday, open_time, close_time, is_closed))

        if tag_rows:
            cur.executemany(
                "INSERT IGNORE INTO poi_tag (poi_id, tag, weight, source) VALUES (%s,%s,%s,%s)",
                tag_rows,
            )
        if photo_rows:
            cur.executemany(
                "INSERT IGNORE INTO poi_photo (poi_id, seq, url, title) VALUES (%s,%s,%s,%s)",
                photo_rows,
            )
        if hour_rows:
            cur.executemany(
                "INSERT IGNORE INTO poi_hours (poi_id, weekday, open_time, close_time, is_closed)"
                " VALUES (%s,%s,%s,%s,%s)",
                hour_rows,
            )
    return len(rows)


# ------------------------------------------------------------------
# 采集流程
# ------------------------------------------------------------------
def fetch_districts(client: AmapClient, city_adcode: str, wanted: set[str]) -> list[dict]:
    payload = client.get(
        "/v3/config/district",
        {"keywords": city_adcode, "subdistrict": 1, "extensions": "all"},
    )
    districts = payload["districts"][0].get("districts", [])
    selected = []
    for item in districts:
        if item.get("adcode") not in wanted:
            continue
        rings = parse_polyline(item.get("polyline", ""))
        if not rings:
            print(f"[跳过] {item.get('name')} 无边界数据")
            continue
        selected.append(
            {
                "adcode": item["adcode"],
                "name": item["name"],
                "center": item.get("center", ""),
                "rings": rings,
            }
        )
    return selected


def save_districts(conn, city_adcode: str, districts: list[dict]) -> None:
    with conn.cursor() as cur:
        for d in districts:
            center = d["center"].split(",") if d["center"] else ["0", "0"]
            min_lng, max_lng, min_lat, max_lat = bbox_of(d["rings"])
            cur.execute(
                """INSERT INTO district_bbox (adcode, name, city_adcode, center_lng, center_lat,
                                             min_lng, max_lng, min_lat, max_lat)
                   VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)
                   ON DUPLICATE KEY UPDATE name=VALUES(name), center_lng=VALUES(center_lng),
                       center_lat=VALUES(center_lat), min_lng=VALUES(min_lng),
                       max_lng=VALUES(max_lng), min_lat=VALUES(min_lat), max_lat=VALUES(max_lat)""",
                (
                    d["adcode"], d["name"], city_adcode,
                    float(center[0]), float(center[1]),
                    min_lng, max_lng, min_lat, max_lat,
                ),
            )
    conn.commit()


def collect(
    client: AmapClient,
    conn,
    city_adcode: str,
    districts: list[dict],
    types: str,
    radius: int,
    spacing: int,
    max_pages: int,
) -> tuple[int, int]:
    with conn.cursor() as cur:
        cur.execute(
            "INSERT INTO collect_run (city_adcode, types) VALUES (%s, %s)",
            (city_adcode, types),
        )
        run_id = cur.lastrowid
    conn.commit()

    total_pois, grids_done = 0, 0
    stopped = False
    try:
        for d in districts:
            points = grid_points(d["rings"], spacing)
            print(f"\n[{d['name']}] 生成 {len(points)} 个网格点")

            for index, (lng, lat) in enumerate(points, 1):
                if client.exhausted:
                    stopped = True
                    break

                grid_key = f"{lat:.4f},{lng:.4f}"
                with conn.cursor() as cur:
                    cur.execute(
                        "SELECT id, status FROM collect_task WHERE district_adcode=%s AND grid_key=%s"
                        " AND radius=%s AND types=%s",
                        (d["adcode"], grid_key, radius, types),
                    )
                    row = cur.fetchone()
                    if row and row[1] == "done":
                        continue
                    if row:
                        task_id = row[0]
                    else:
                        cur.execute(
                            """INSERT INTO collect_task (run_id, city_adcode, district_adcode, grid_key,
                                   pt_lng, pt_lat, radius, types) VALUES (%s,%s,%s,%s,%s,%s,%s,%s)""",
                            (run_id, city_adcode, d["adcode"], grid_key, lng, lat, radius, types),
                        )
                        task_id = cur.lastrowid
                conn.commit()

                page, batch = 1, []
                try:
                    while page <= max_pages and not client.exhausted:
                        payload = client.get(
                            "/v5/place/around",
                            {
                                "location": f"{lng},{lat}",
                                "radius": radius,
                                "types": types,
                                "page_size": 25,
                                "page_num": page,
                                "show_fields": "business,photos",
                            },
                        )
                        pois = payload.get("pois", [])
                        if not pois:
                            break
                        # 只保留本市辖区，防止网格边缘串到邻市
                        batch.extend(
                            p for p in pois
                            if str(p.get("adcode", "")).startswith(KEEP_ADCODE_PREFIX)
                        )
                        if len(pois) < 25:
                            break
                        page += 1

                    saved = save_pois(conn, batch, city_adcode)
                    with conn.cursor() as cur:
                        cur.execute(
                            "UPDATE collect_task SET status='done', page_done=%s, fetched=%s,"
                            " error_msg=NULL WHERE id=%s",
                            (page, saved, task_id),
                        )
                    conn.commit()
                    total_pois += saved
                    grids_done += 1
                except RuntimeError as exc:
                    conn.rollback()
                    with conn.cursor() as cur:
                        cur.execute(
                            "UPDATE collect_task SET status='failed', error_msg=%s WHERE id=%s",
                            (str(exc)[:500], task_id),
                        )
                    conn.commit()
                    print(f"[失败] {d['name']} {grid_key}：{exc}")
                    if client.exhausted:
                        stopped = True
                        break

                if index % 10 == 0:
                    print(
                        f"  进度 {index}/{len(points)}　累计入库 {total_pois} 条　"
                        f"调用 {client.calls} 次"
                    )

            if stopped:
                break
    finally:
        with conn.cursor() as cur:
            cur.execute(
                "UPDATE collect_run SET total_calls=%s, total_pois=%s, status=%s,"
                " finished_at=NOW(), note=%s WHERE id=%s",
                (
                    client.calls, total_pois,
                    "aborted" if stopped else "done",
                    "达到调用上限" if stopped else None,
                    run_id,
                ),
            )
        conn.commit()

    print(f"\n完成网格 {grids_done} 个，入库 {total_pois} 条，调用接口 {client.calls} 次")
    return total_pois, grids_done


def print_stats(conn) -> None:
    with conn.cursor() as cur:
        cur.execute("SELECT COUNT(*) FROM poi")
        print(f"POI 总数：{cur.fetchone()[0]}")
        cur.execute(
            "SELECT category_l1, COUNT(*) c FROM poi GROUP BY category_l1 ORDER BY c DESC"
        )
        print("\n按一级类别：")
        for name, count in cur.fetchall():
            print(f"  {name or '(未分类)':<16} {count}")
        cur.execute("SELECT COUNT(*) FROM poi WHERE rating IS NOT NULL")
        print(f"\n有评分：{cur.fetchone()[0]}")
        cur.execute("SELECT COUNT(*) FROM poi WHERE open_time_raw IS NOT NULL")
        print(f"有营业时间：{cur.fetchone()[0]}")
        cur.execute("SELECT COUNT(DISTINCT poi_id) FROM poi_tag")
        print(f"有标签的 POI：{cur.fetchone()[0]}")
        cur.execute("SELECT COUNT(*) FROM poi_hours")
        print(f"结构化营业时间记录：{cur.fetchone()[0]}")


def main() -> None:
    parser = argparse.ArgumentParser(description="高德 POI 采集器")
    parser.add_argument("--init", action="store_true", help="执行 DDL 建库建表")
    parser.add_argument("--stats", action="store_true", help="查看入库统计后退出")
    parser.add_argument("--dry-run", action="store_true", help="只计算网格数量，不调用接口")
    parser.add_argument("--city", default=DEFAULT_CITY, help="市级 adcode")
    parser.add_argument("--districts", default=DEFAULT_DISTRICTS, help="区县 adcode，逗号分隔")
    parser.add_argument("--types", default=DEFAULT_TYPES, help="typecode 白名单，| 分隔")
    parser.add_argument("--radius", type=int, default=DEFAULT_RADIUS)
    parser.add_argument("--spacing", type=int, default=DEFAULT_SPACING)
    parser.add_argument("--qps", type=float, default=DEFAULT_QPS)
    parser.add_argument("--max-pages", type=int, default=DEFAULT_MAX_PAGES)
    parser.add_argument("--max-calls", type=int, default=None)
    args = parser.parse_args()

    env = load_env()
    if args.init:
        init_schema(env)
        return

    key = env.get("AMAP_KEY", "")
    if not key:
        sys.exit("缺少 AMAP_KEY，请在 .env 中配置")
    client = AmapClient(key, args.qps, args.max_calls)
    wanted = {x.strip() for x in args.districts.split(",") if x.strip()}

    # dry-run 不依赖数据库，可在建表前先估算采集量
    if args.dry_run:
        districts = fetch_districts(client, args.city, wanted)
        if not districts:
            sys.exit("未匹配到任何区县，请检查 --districts 的 adcode")
        total = 0
        for d in districts:
            points = grid_points(d["rings"], args.spacing)
            total += len(points)
            print(f"{d['name']}（{d['adcode']}）：{len(points)} 个网格点")
        print(f"\n合计 {total} 个网格点")
        print(f"按每点平均 1.5 页估算，约需 {int(total * 1.5)} 次接口调用")
        return

    if not env.get("MYSQL_PASSWORD"):
        print("提示：.env 中 MYSQL_PASSWORD 为空，若本机 root 设置了密码将连接失败")

    conn = connect(env)
    try:
        if args.stats:
            print_stats(conn)
            return

        districts = fetch_districts(client, args.city, wanted)
        if not districts:
            sys.exit("未匹配到任何区县，请检查 --districts 的 adcode")
        save_districts(conn, args.city, districts)

        collect(
            client, conn, args.city, districts, args.types,
            args.radius, args.spacing, args.max_pages,
        )
    finally:
        conn.close()


if __name__ == "__main__":
    main()
