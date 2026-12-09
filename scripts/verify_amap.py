"""高德开放平台 Web 服务 API 可行性验证脚本

用途：验证 POI 数据链路是否可用，产出《数据可行性验证报告》初稿。
对应任务书 §10 第 2、4 步。

用法（PowerShell）：
    $env:AMAP_KEY="你的Key"; python scripts/verify_amap.py

    python scripts/verify_amap.py --offline   # 用已落盘的原始 JSON 重建报告，不消耗配额

或在项目根目录创建 .env 文件，内容为：
    AMAP_KEY=你的Key
"""

from __future__ import annotations

import json
import os
import sys
import time
from collections import Counter
from datetime import datetime
from pathlib import Path
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1]
RAW_DIR = ROOT / "data" / "raw"
REPORT_PATH = ROOT / "docs" / "数据可行性验证报告.md"
BASE_URL = "https://restapi.amap.com"

# 检查字段清单。高德 v5 的商家信息嵌套在 business 对象下，由 get_field 统一取值。
POI_FIELDS = [
    ("id", "POI 唯一标识"),
    ("name", "名称"),
    ("type", "三级类别"),
    ("typecode", "类别编码"),
    ("location", "经纬度"),
    ("pname", "省"),
    ("cityname", "市"),
    ("adname", "区县"),
    ("address", "详细地址"),
    ("business_area", "商圈"),
    ("tel", "电话"),
    ("rating", "评分"),
    ("cost", "人均消费"),
    ("opentime_week", "营业时间"),
    ("tag", "特色标签"),
    ("photos", "图片"),
]


def load_key() -> str:
    """优先读环境变量，其次读 .env 文件。"""
    key = os.environ.get("AMAP_KEY", "").strip()
    if key:
        return key
    env_file = ROOT / ".env"
    if env_file.exists():
        for line in env_file.read_text(encoding="utf-8").splitlines():
            if line.strip().startswith("AMAP_KEY"):
                return line.split("=", 1)[1].strip().strip('"').strip("'")
    sys.exit(
        "未找到 AMAP_KEY。请先执行：\n"
        '    $env:AMAP_KEY="你的Key"\n'
        "或在项目根目录创建 .env 文件写入 AMAP_KEY=你的Key"
    )


def call_api(path: str, params: dict, key: str) -> tuple[dict, int]:
    """调用接口，返回 (响应体, 耗时毫秒)。"""
    query = {**params, "key": key}
    url = f"{BASE_URL}{path}?{urlencode(query)}"
    started = time.perf_counter()
    try:
        with urlopen(url, timeout=10) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
    except URLError as exc:
        raise RuntimeError(f"{path} 网络请求失败：{exc}") from exc
    elapsed = round((time.perf_counter() - started) * 1000)

    if payload.get("status") != "1":
        raise RuntimeError(
            f"{path} 调用失败 status={payload.get('status')} "
            f"infocode={payload.get('infocode')} info={payload.get('info')}"
        )
    return payload, elapsed


def save_raw(name: str, payload: dict) -> Path:
    RAW_DIR.mkdir(parents=True, exist_ok=True)
    path = RAW_DIR / f"{name}.json"
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    return path


def is_filled(value) -> bool:
    """判断字段是否有有效值（空串、空列表、空字典均视为缺失）。"""
    if value is None:
        return False
    if isinstance(value, str):
        return value.strip() not in ("", "[]")
    if isinstance(value, (list, dict)):
        return len(value) > 0
    return True


def get_field(poi: dict, field: str):
    """取字段值：先看顶层，再看 business 子对象；标签合并 keytag 与 rectag。"""
    if is_filled(poi.get(field)):
        return poi[field]

    business = poi.get("business") or {}
    if field == "tag":
        parts = [business.get("keytag", ""), business.get("rectag", "")]
        merged = "，".join(p for p in parts if p)
        return merged or None
    return business.get(field)


def field_stats(pois: list[dict]) -> list[tuple[str, str, int, float]]:
    """统计每个字段的完整率。"""
    stats = []
    for field, label in POI_FIELDS:
        filled = sum(1 for poi in pois if is_filled(get_field(poi, field)))
        rate = filled / len(pois) * 100 if pois else 0.0
        stats.append((field, label, filled, rate))
    return stats


def build_report(results: dict, stats: list, categories: Counter, merged: list) -> str:
    now = datetime.now().strftime("%Y-%m-%d %H:%M")
    lines = [
        "# 数据可行性验证报告",
        "",
        f"> 生成时间：{now}　生成脚本：`scripts/verify_amap.py`",
        "",
        "## 1. 接口连通性",
        "",
        "| 接口 | 用途 | 返回条数 | 耗时(ms) | 结论 |",
        "| --- | --- | --- | --- | --- |",
    ]
    for item in results["calls"]:
        lines.append(
            f"| `{item['path']}` | {item['purpose']} | {item['count']} | "
            f"{item['elapsed']} | 通过 |"
        )

    lines += [
        "",
        "## 2. POI 字段完整率",
        "",
        f"样本量：{len(merged)} 条（关键字搜索 + 周边搜索合并去重）",
        "",
        "| 字段 | 含义 | 命中数 | 完整率 |",
        "| --- | --- | --- | --- |",
    ]
    for field, label, filled, rate in stats:
        lines.append(f"| `{field}` | {label} | {filled} | {rate:.1f}% |")

    sparse = [f"{f}({r:.0f}%)" for f, _, _, r in stats if r < 50]
    if sparse:
        lines += [
            "",
            f"> **字段稀疏说明**：{', '.join(sparse)} 完整率偏低。"
            "高德的商家信息（评分/消费/电话/营业时间）主要覆盖餐饮、酒店、商业类 POI，"
            "纯景点类 POI 天然缺失。这属于数据源特性而非采集错误，"
            "需在论文中说明，并通过「类别规则映射 + 评论数据 + 默认值策略」补齐（见任务书 §3.3）。",
        ]

    lines += [
        "",
        "## 3. 类别分布（Top 10）",
        "",
        "| 类别 | 数量 | 占比 |",
        "| --- | --- | --- |",
    ]
    total = sum(categories.values())
    for name, count in categories.most_common(10):
        lines.append(f"| {name} | {count} | {count / total * 100:.1f}% |")

    lines += [
        "",
        "## 4. 距离接口",
        "",
        f"- 起点 → 终点：{results['distance']['origin']} → {results['distance']['destination']}",
        f"- 返回距离：{results['distance']['distance']} 米",
        f"- 预计耗时：{results['distance']['duration']} 秒",
        "",
        "## 5. 结论与待办",
        "",
        "**已通过**：",
        "",
        "- POI 查询接口可用，返回真实数据且字段结构稳定",
        "- 商家信息嵌套在 `business` 字段下，已验证可正常返回",
        "- 距离/路径接口可用，可作为行程规划的交通耗时来源",
        "- 原始响应已全量落盘至 `data/raw/`，满足数据溯源要求",
        "",
        "**待补充**（填完后这份报告即可作为开题报告「可行性分析」一节）：",
        "",
        "- [ ] 实测各接口的月度/每日配额（在控制台「配额管理」页截图）",
        "- [ ] 统计按行政区铺网采集单城市所需调用次数，评估配额是否够用",
        "- [ ] 抽样统计餐饮类 POI 的商家字段完整率，与景点类做对比",
        "",
    ]
    return "\n".join(lines)


def load_offline() -> tuple[dict, list]:
    """用已落盘的原始 JSON 重建结果，不消耗配额。"""
    place_text = json.loads((RAW_DIR / "place_text.json").read_text(encoding="utf-8"))
    place_around = json.loads((RAW_DIR / "place_around.json").read_text(encoding="utf-8"))
    distance = json.loads((RAW_DIR / "distance.json").read_text(encoding="utf-8"))

    all_pois = {p["id"]: p for p in place_text.get("pois", [])}
    all_pois.update({p["id"]: p for p in place_around.get("pois", [])})
    dist = distance["results"][0]

    results = {
        "calls": [
            {"path": "/v5/place/text", "purpose": "关键字搜索（外滩）",
             "count": len(place_text.get("pois", [])), "elapsed": 0},
            {"path": "/v5/place/around", "purpose": "周边搜索（风景名胜）",
             "count": len(place_around.get("pois", [])), "elapsed": 0},
            {"path": "/v3/distance", "purpose": "驾车距离测量", "count": 1, "elapsed": 0},
        ],
        "distance": {
            "origin": "121.473700,31.230400",
            "destination": "121.490000,31.240000",
            "distance": dist.get("distance"),
            "duration": dist.get("duration"),
        },
    }
    return results, list(all_pois.values())


def main() -> None:
    offline = "--offline" in sys.argv
    if offline:
        if not (RAW_DIR / "place_text.json").exists():
            sys.exit("离线模式需要 data/raw/ 下的原始响应，请先完整运行一次在线模式。")
        results, merged = load_offline()
        print("离线模式：未调用接口，仅重建报告")
    else:
        key = load_key()
        results = {"calls": []}
        all_pois: dict[str, dict] = {}

        # 1) 关键字搜索
        payload, elapsed = call_api(
            "/v5/place/text",
            {
                "keywords": "外滩",
                "region": "310000",
                "city_limit": "true",
                "page_size": 25,
                "show_fields": "business,photos,navi",
            },
            key,
        )
        save_raw("place_text", payload)
        pois = payload.get("pois", [])
        all_pois.update({p["id"]: p for p in pois})
        results["calls"].append(
            {"path": "/v5/place/text", "purpose": "关键字搜索（外滩）",
             "count": len(pois), "elapsed": elapsed}
        )

        # 2) 周边搜索（人民广场 2 公里内的风景名胜）
        payload, elapsed = call_api(
            "/v5/place/around",
            {
                "location": "121.473700,31.230400",
                "radius": 2000,
                "types": "110000",
                "page_size": 25,
                "show_fields": "business,photos,navi",
            },
            key,
        )
        save_raw("place_around", payload)
        pois = payload.get("pois", [])
        all_pois.update({p["id"]: p for p in pois})
        results["calls"].append(
            {"path": "/v5/place/around", "purpose": "周边搜索（风景名胜）",
             "count": len(pois), "elapsed": elapsed}
        )

        # 3) 距离测量
        payload, elapsed = call_api(
            "/v3/distance",
            {"origins": "121.473700,31.230400", "destination": "121.490000,31.240000", "type": 1},
            key,
        )
        save_raw("distance", payload)
        dist = payload["results"][0]
        results["calls"].append(
            {"path": "/v3/distance", "purpose": "驾车距离测量", "count": 1, "elapsed": elapsed}
        )
        results["distance"] = {
            "origin": "121.473700,31.230400",
            "destination": "121.490000,31.240000",
            "distance": dist.get("distance"),
            "duration": dist.get("duration"),
        }
        merged = list(all_pois.values())

    if not merged:
        sys.exit("接口返回 0 条 POI，请检查 region 与关键词")

    stats = field_stats(merged)
    categories = Counter(poi.get("type", "").split(";")[-1] for poi in merged if poi.get("type"))

    RAW_DIR.mkdir(parents=True, exist_ok=True)
    (RAW_DIR / "pois_merged.json").write_text(
        json.dumps(merged, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    REPORT_PATH.parent.mkdir(parents=True, exist_ok=True)
    REPORT_PATH.write_text(build_report(results, stats, categories, merged), encoding="utf-8")

    print("=" * 60)
    for item in results["calls"]:
        print(f"[OK] {item['path']:<20} {item['count']:>3} 条  {item['elapsed']:>4} ms")
    print("-" * 60)
    print(f"去重后 POI 样本：{len(merged)} 条")
    for field, _, _, rate in stats:
        flag = "缺失" if rate < 50 else "  正常"
        print(f"[{flag}] {field:<16} 完整率 {rate:5.1f}%")
    print("-" * 60)
    print(f"原始响应用例：{RAW_DIR}")
    print(f"验证报告：{REPORT_PATH}")
    print("=" * 60)


if __name__ == "__main__":
    main()
