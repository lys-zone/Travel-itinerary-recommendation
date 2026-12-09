# -*- coding: utf-8 -*-
"""接口性能基线（TD-15）

覆盖四类核心接口，输出 P50/P95/P99、平均耗时与错误率：
    1) 推荐 /api/rec/home（每次请求内部随机 seed，模拟线上）
    2) 搜索 /api/poi/search（关键词轮换 + 随机页码）
    3) 详情 /api/poi/{id}（缓存命中 / 冷启动两组）
    4) 规划 /api/itinerary/plan（贪心 并发 1/2，ALNS 串行）

用法（四个服务都启动后）：
    python scripts/bench_api.py
结果同时写入 docs/性能基线.md。
"""

from __future__ import annotations

import json
import random
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

import pymysql
import redis

BASE = "http://localhost:8080"
DETAIL_KEY_PREFIX = "poi:detail:v3:"
WARMUP = 20
KEYWORDS = ["西湖", "博物馆", "餐厅", "酒店", "公园", "灵隐", "宋城", "美术馆"]
ROOT = Path(__file__).resolve().parent.parent


def call(method: str, path: str, params: dict | None = None,
         body: dict | None = None, token: str | None = None,
         timeout: float = 60) -> tuple[int, dict]:
    url = f"{BASE}{path}"
    if params:
        url += "?" + urlencode(params, doseq=True)
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = Request(url, data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=timeout) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except HTTPError as exc:
        return exc.code, json.loads(exc.read().decode("utf-8") or "{}")


def timed(fn) -> tuple[bool, float]:
    start = time.perf_counter()
    try:
        ok = fn()
    except Exception:
        ok = False
    return ok, (time.perf_counter() - start) * 1000


def run(fn, total: int, concurrency: int) -> tuple[list[float], int, float]:
    started = time.perf_counter()
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        results = list(pool.map(lambda _: timed(fn), range(total)))
    wall = time.perf_counter() - started
    samples = [ms for ok, ms in results if ok]
    errors = sum(1 for ok, _ in results if not ok)
    return samples, errors, wall


def summarize(samples: list[float], errors: int, total: int, wall: float) -> dict:
    if not samples:
        return {"n": 0, "avg": 0, "p50": 0, "p95": 0, "p99": 0,
                "err": 100.0, "qps": 0.0}
    arr = sorted(samples)

    def pct(p: float) -> float:
        index = min(len(arr) - 1, max(0, int(round(p * (len(arr) - 1)))))
        return arr[index]

    return {
        "n": len(arr),
        "avg": sum(arr) / len(arr),
        "p50": pct(0.50),
        "p95": pct(0.95),
        "p99": pct(0.99),
        "err": errors * 100 / total if total else 0.0,
        "qps": total / wall if wall > 0 else 0.0,
    }


def bench(label: str, fn, total: int, concurrency: int, rows: list,
          warmup: int = WARMUP) -> dict:
    # 预热，排除 JVM/连接池/缓存冷启动；慢接口（规划）由调用方降低预热次数
    for _ in range(min(warmup, total)):
        timed(fn)
    samples, errors, wall = run(fn, total, concurrency)
    stat = summarize(samples, errors, total, wall)
    rows.append({
        "label": label,
        "concurrency": concurrency,
        "total": total,
        **stat,
    })
    print(f"  {label:<22} 并发 {concurrency:<2} n={stat['n']:<4} "
          f"avg={stat['avg']:7.1f}ms p95={stat['p95']:7.1f}ms "
          f"p99={stat['p99']:7.1f}ms err={stat['err']:5.1f}%")
    return stat


def main() -> None:
    username = f"bench_{int(time.time())}"
    status, resp = call("POST", "/api/auth/register", body={
        "username": username, "password": "bench123456", "nickname": "压测账号",
    })
    assert resp.get("code") == 0, resp
    token = resp["data"]["token"]
    print(f"压测账号 {username}")

    conn = pymysql.connect(host="127.0.0.1", port=3306, user="root", password="123456",
                           database="travel_rec", charset="utf8mb4", autocommit=True)
    with conn.cursor() as cur:
        cur.execute("SELECT id FROM poi WHERE status = 1 AND plannable = 1 "
                    "ORDER BY rating DESC LIMIT 80")
        poi_ids = [row[0] for row in cur.fetchall()]
    conn.close()
    assert len(poi_ids) >= 20, poi_ids

    rd = redis.Redis(host="127.0.0.1", port=6379, password="redis",
                     protocol=2, decode_responses=True)

    rows: list[dict] = []
    plan_ids: list[int] = []
    title_seq = 0

    def plan_body(use_alns: bool) -> dict:
        nonlocal title_seq
        title_seq += 1
        return {
            "days": 2,
            "useAlns": use_alns,
            "budgetLevel": "medium",
            "pace": "moderate",
            "title": f"bench-{int(time.time() * 1000)}-{title_seq}",
        }

    def do_plan(use_alns: bool):
        status, body = call("POST", "/api/itinerary/plan", body=plan_body(use_alns), token=token)
        if status == 200 and body.get("code") == 0 and body["data"].get("id"):
            plan_ids.append(body["data"]["id"])
        return status == 200 and body.get("code") == 0

    print("\n[1/5] 推荐 /api/rec/home")
    bench("推荐(随机seed)", lambda: call(
        "GET", "/api/rec/home",
        params={"lng": 120.15, "lat": 30.25, "limit": 9})[0] == 200,
        100, 1, rows)
    bench("推荐(随机seed)", lambda: call(
        "GET", "/api/rec/home",
        params={"lng": 120.15, "lat": 30.25, "limit": 9})[0] == 200,
        100, 5, rows)

    print("\n[2/5] 搜索 /api/poi/search")
    bench("搜索(关键词+分页)", lambda: call(
        "GET", "/api/poi/search",
        params={"keyword": random.choice(KEYWORDS), "size": 12,
                "page": random.randint(1, 5), "sort": "rating"})[0] == 200,
        100, 1, rows)
    bench("搜索(关键词+分页)", lambda: call(
        "GET", "/api/poi/search",
        params={"keyword": random.choice(KEYWORDS), "size": 12,
                "page": random.randint(1, 5), "sort": "rating"})[0] == 200,
        100, 5, rows)

    print("\n[3/5] 详情 /api/poi/{id} 缓存命中")
    for pid in random.sample(poi_ids, 20):
        call("GET", f"/api/poi/{pid}")
    bench("详情(缓存命中)", lambda: call(
        "GET", f"/api/poi/{random.choice(poi_ids)}")[0] == 200,
        100, 1, rows)
    bench("详情(缓存命中)", lambda: call(
        "GET", f"/api/poi/{random.choice(poi_ids)}")[0] == 200,
        100, 10, rows)

    print("\n[4/5] 详情 /api/poi/{id} 冷启动（每次先删缓存）")

    def cold_detail() -> bool:
        pid = random.choice(poi_ids)
        rd.delete(DETAIL_KEY_PREFIX + str(pid))
        return call("GET", f"/api/poi/{pid}")[0] == 200

    bench("详情(冷启动)", cold_detail, 60, 1, rows)

    print("\n[5/5] 规划 /api/itinerary/plan")
    bench("规划(贪心)", lambda: do_plan(False), 20, 1, rows, warmup=1)
    bench("规划(贪心)", lambda: do_plan(False), 10, 2, rows, warmup=0)
    bench("规划(ALNS)", lambda: do_plan(True), 6, 1, rows, warmup=0)

    # 清理压测生成的行程（级联删除明细）
    deleted = 0
    for pid in plan_ids:
        status, _ = call("DELETE", f"/api/itinerary/{pid}", token=token)
        if status == 200:
            deleted += 1
    print(f"\n清理行程 {deleted}/{len(plan_ids)} 条")

    lines = [
        "# 接口性能基线（TD-15）",
        "",
        f"> 生成时间：{datetime.now():%Y-%m-%d %H:%M:%S}",
        "> 环境：单机 Windows、单实例 Spring Boot 3.3.5 (JDK17)、MySQL 8、Redis、"
        "Python FastAPI 算法服务；客户端与服务器同机。",
        f"> 口径：每档预热 {WARMUP} 次后计时；推荐每次请求内部随机 seed；"
        "搜索关键词轮换 + 随机页码(1-5)；详情分缓存命中与每次删 key 的冷启动；"
        "规划贪心 `useAlns=false` 且标题唯一（避开 5 分钟幂等复用），ALNS 串行 6 次。",
        f"> 账号：{username}（压测后删除其生成的行程）。",
        "",
        "| 场景 | 并发 | 样本 | 平均(ms) | P50 | P95 | P99 | 错误率 | QPS |",
        "| --- | --- | --- | --- | --- | --- | --- | --- | --- |",
    ]
    for row in rows:
        lines.append(
            f"| {row['label']} | {row['concurrency']} | {row['n']} | "
            f"{row['avg']:.1f} | {row['p50']:.1f} | {row['p95']:.1f} | "
            f"{row['p99']:.1f} | {row['err']:.1f}% | {row['qps']:.1f} |"
        )
    lines += ["", "## 结论", ""]
    search_rows = [row for row in rows if row["label"].startswith("搜索")]
    worst = max((row["p95"] for row in search_rows), default=0)
    lines.append(f"- 搜索 P95 最高 {worst:.1f} ms，"
                 f"{'低于' if worst < 300 else '超过'} TD-41 设定的 300 ms 触发线"
                 f"{'，维持 MySQL LIKE 方案' if worst < 300 else '，需要评估索引或 ES'}。")
    lines.append("- 规划耗时包含 Java 编排、算法服务调用与落库，属用户视角端到端延迟。")
    lines.append("- 同机压测未计入公网 RTT；并发受单机 CPU 限制，不代表生产容量。")
    (ROOT / "docs" / "性能基线.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("已写入 docs/性能基线.md")


if __name__ == "__main__":
    main()
