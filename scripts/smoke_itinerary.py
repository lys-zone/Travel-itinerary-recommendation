"""行程接口与落库冒烟测试（TD-46 / TD-33）。

覆盖：
    1) 未登录拦截、参数校验的错误语义（HTTP 状态 + 业务码）
    2) 正常生成（ALNS / 贪心两种算法版本）
    3) itinerary / itinerary_item 落库一致性与字段完整性
    4) 画像临时覆盖（TD-33）：本次生效、不回写 user_profile
    5) 必去点 + 指定酒店（TD-47）：必去点落库为 locked=1、每晚酒店固定
    6) 不可满足的必去点：feasible=false、unmetMustVisit 报告、状态存 draft
    7) 长行程：ALNS 时间预算兜底，10 天行程不触发接口超时
    8) TD-50：列表分页倒序、详情回显（名称/时间/每日花费）、删除级联、他人不可读不可删
    9) 同参重复提交会重新计算生成新行程，不复用旧结果
   10) F-09：分享链接生成/幂等/匿名读取/隐私字段/取消分享

前置：MySQL / Redis / 算法服务 8000 / 后端 8080 均已启动。
用法：
    python scripts/smoke_itinerary.py
"""

from __future__ import annotations

import json
import sys
import threading
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import pymysql

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "algo"))

from config import db_conf  # noqa: E402

BASE = "http://localhost:8080"
ALGO = "http://127.0.0.1:8000"
FAILS: list[str] = []


def check(name: str, cond: bool, detail: str = "") -> None:
    print(f"  [{'OK' if cond else 'FAIL'}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        FAILS.append(name)


def _request(method: str, path: str, body: dict | None = None,
             token: str | None = None, base: str = BASE) -> tuple[int, dict]:
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = Request(f"{base}{path}", data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=60) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except HTTPError as exc:
        return exc.code, json.loads(exc.read().decode("utf-8"))


def query(sql: str, args: tuple = ()) -> list[tuple]:
    conn = pymysql.connect(**db_conf())
    try:
        cur = conn.cursor()
        cur.execute(sql, args)
        return list(cur.fetchall())
    finally:
        conn.close()


def pick_pois() -> tuple[list[int], int]:
    """选两个「任何一天都不闭馆」的风景名胜作必去点，再选一家可规划住宿。"""
    spots = query(
        "SELECT p.id FROM poi p WHERE p.status=1 AND p.plannable=1 "
        "AND p.category_l1='风景名胜' "
        "AND NOT EXISTS (SELECT 1 FROM poi_hours h WHERE h.poi_id=p.id AND h.is_closed=1) "
        "ORDER BY p.rating DESC LIMIT 2")
    hotel = query(
        "SELECT p.id FROM poi p WHERE p.status=1 AND p.plannable=1 "
        "AND p.category_l1='住宿服务' AND p.avg_cost BETWEEN 150 AND 500 "
        "ORDER BY p.rating DESC LIMIT 1")
    if len(spots) < 2 or not hotel:
        sys.exit("测试数据不足：需要 2 个风景名胜与 1 家住宿")
    return [int(r[0]) for r in spots], int(hotel[0][0])


def items_of(resp: dict) -> list[dict]:
    return [item for day in (resp.get("days") or []) for item in (day.get("items") or [])]


def test_health() -> None:
    status, resp = _request("GET", "/actuator/health")
    check("后端健康", status == 200 and resp.get("status") == "UP", f"HTTP {status}")
    status, resp = _request("GET", "/health", base=ALGO)
    check("算法服务就绪", status == 200 and resp.get("status") == "ok",
          f"cost_mean {resp.get('cost_mean')}")


def test_guards(token: str) -> None:
    status, resp = _request("POST", "/api/itinerary/plan", body={"days": 2})
    check("未登录拦截", status == 401 and resp.get("code") == 11001,
          f"HTTP {status} / code {resp.get('code')}")

    status, resp = _request("POST", "/api/itinerary/plan", body={"days": 0}, token=token)
    check("days=0 参数校验", status == 400 and resp.get("code") == 10001,
          f"HTTP {status} / code {resp.get('code')}")

    status, resp = _request("POST", "/api/itinerary/plan",
                            body={"days": 2, "pace": "fast"}, token=token)
    check("非法 pace 参数校验", status == 400 and resp.get("code") == 10001,
          f"HTTP {status} / code {resp.get('code')}")

    status, resp = _request("POST", "/api/itinerary/plan",
                            body={"days": 2, "mustVisitIds": [-3]}, token=token)
    check("必去点 ID 非法", status == 400 and resp.get("code") == 10001,
          f"HTTP {status} / {resp.get('message')}")


def test_basic(token: str) -> dict:
    body = {"days": 2, "startDate": "2026-12-07", "useAlns": True}
    status, resp = _request("POST", "/api/itinerary/plan", body=body, token=token)
    check("2 天 1 晚生成", status == 200 and resp.get("code") == 0,
          f"HTTP {status} / {resp.get('message')}")
    data = resp.get("data") or {}
    check("返回行程 ID", bool(data.get("id")), f"id={data.get('id')}")
    check("天数一致", len(data.get("days") or []) == 2, f"{len(data.get('days') or [])} 天")
    check("ALNS 版本标记", data.get("algoVersion") == "plan-alns-v1", str(data.get("algoVersion")))
    check("每天至少 1 条", all(day.get("items") for day in data.get("days") or []),
          "、".join(str(len(day.get("items") or [])) for day in data.get("days") or []))
    lodging = [i for i in items_of(data) if i.get("itemType") == "lodging"]
    check("住宿 1 条且不占时长",
          len(lodging) == 1 and lodging[0].get("stayMinutes") == 0,
          f"{len(lodging)} 条")
    check("摘要可行", (data.get("summary") or {}).get("feasible") is True,
          str((data.get("summary") or {}).get("feasible")))
    check("条目字段完整",
          all(i.get("arriveTime") and i.get("leaveTime") and i.get("poiId") for i in items_of(data)),
          f"{len(items_of(data))} 条")
    return data


def test_persistence(data: dict) -> None:
    itin_id = int(data["id"])
    rows = query(
        "SELECT user_id, days, nights, pace, budget_level, companion, status, algo_version, "
        "total_cost, total_travel_minutes, params_json, interests FROM itinerary WHERE id=%s",
        (itin_id,))
    check("itinerary 已落库", len(rows) == 1, f"id={itin_id}")
    if not rows:
        return
    user_id, days, nights, _pace, _budget, _comp, status, version, cost, travel, params, interests = rows[0]
    check("落库天数/晚数", int(days) == 2 and int(nights) == 1, f"{days} 天 {nights} 晚")
    check("落库状态与版本", status == "generated" and version == "plan-alns-v1",
          f"{status}/{version}")
    check("参数快照已落库", params is not None and "dailyBudget" in str(params), "params_json")
    check("兴趣快照已落库", interests is not None, str(interests)[:40])
    check("总花费/交通已落库", cost is not None and travel is not None,
          f"cost={cost} travel={travel}")

    db_items = query(
        "SELECT day_index, seq, poi_id, item_type, locked, stay_minutes "
        "FROM itinerary_item WHERE itinerary_id=%s ORDER BY day_index, seq", (itin_id,))
    check("条目数一致", len(db_items) == len(items_of(data)),
          f"DB {len(db_items)} / 响应 {len(items_of(data))}")
    # 每天 seq 必须从 1 开始连续
    seq_ok = True
    for d in (1, 2):
        seqs = [int(r[1]) for r in db_items if int(r[0]) == d]
        seq_ok = seq_ok and seqs == list(range(1, len(seqs) + 1))
    check("每天 seq 连续", seq_ok)
    lodg = [r for r in db_items if r[3] == "lodging"]
    check("住宿条目落库", len(lodg) == 1 and int(lodg[0][5]) == 0, f"{len(lodg)} 条")


def test_override(token: str, user_id: int, spots: list[int], hotel: int) -> int:
    body = {
        "days": 3, "nights": 2, "useAlns": False,
        "pace": "packed", "budgetLevel": "low", "companion": "family",
        "interests": ["风景名胜", "餐饮服务"], "dailyBudget": 500,
        "mustVisitIds": spots, "lodgingPoiId": hotel, "lodgingPreference": "reuse",
        "title": "冒烟三日游",
    }
    status, resp = _request("POST", "/api/itinerary/plan", body=body, token=token)
    check("覆盖参数生成", status == 200 and resp.get("code") == 0,
          f"HTTP {status} / {resp.get('message')}")
    data = resp.get("data") or {}
    params = data.get("params") or {}
    check("画像覆盖生效",
          params.get("pace") == "packed" and params.get("budgetLevel") == "low"
          and params.get("companion") == "family",
          f"{params.get('pace')}/{params.get('budgetLevel')}/{params.get('companion')}")
    check("日预算透传", params.get("dailyBudget") == 500, str(params.get("dailyBudget")))
    check("贪心版本标记", data.get("algoVersion") == "plan-greedy-v1", str(data.get("algoVersion")))

    placed = [int(i["poiId"]) for i in items_of(data)]
    ids = [int(x) for x in (data.get("id"),)]
    locked = query("SELECT poi_id FROM itinerary_item WHERE itinerary_id=%s AND locked=1", (ids[0],))
    check("必去点全部排入", all(s in placed for s in spots), f"{spots}")
    check("必去点落库为 locked", sorted(int(r[0]) for r in locked) == sorted(spots),
          f"{[int(r[0]) for r in locked]}")
    hotels = {int(i["poiId"]) for i in items_of(data) if i.get("itemType") == "lodging"}
    check("指定酒店每晚固定", hotels == {hotel}, f"{hotels}")

    prof = query("SELECT pace, budget_level, companion FROM user_profile WHERE user_id=%s", (user_id,))
    unchanged = (not prof) or (prof[0][0] != "packed" or prof[0][1] != "low")
    check("不回写 user_profile", unchanged, str(prof))

    row = query("SELECT pace, budget_level, companion, title FROM itinerary WHERE id=%s", (ids[0],))
    check("覆盖快照落库",
          row and row[0][0] == "packed" and row[0][1] == "low" and row[0][3] == "冒烟三日游",
          str(row))
    return ids[0]


def test_multi_lodging(token: str, hotel: int, non_hotel: int) -> int:
    """按晚指定酒店：第 1 晚住 A、第 2 晚住 B，次日照常从 A 出发。"""
    rows = query("SELECT id FROM poi WHERE category_l1=%s AND status=1 AND id<>%s LIMIT 1",
                 ("住宿服务", hotel))
    check("找到第二家酒店", bool(rows), str(rows))
    if not rows:
        return 0
    other = int(rows[0][0])
    status, resp = _request("POST", "/api/itinerary/plan", body={
        "days": 3, "nights": 2, "useAlns": False,
        "startDate": "2026-12-11", "title": "按晚酒店冒烟",
        "lodgingPoiIds": [hotel, other],
    }, token=token)
    check("按晚酒店生成", status == 200 and resp.get("code") == 0,
          f"HTTP {status} / {resp.get('message')}")
    data = resp.get("data") or {}
    days = data.get("days") or []
    check("参数快照保留按晚酒店",
          data.get("params", {}).get("lodgingPoiIds") == [hotel, other],
          str(data.get("params", {}).get("lodgingPoiIds")))
    check("第 1/2 晚酒店分别命中",
          len(days) >= 2 and days[0].get("lodgingPoiId") == hotel
          and days[1].get("lodgingPoiId") == other,
          str([(d.get("dayIndex"), d.get("lodgingPoiId")) for d in days[:2]]))
    day2 = days[1] if len(days) > 1 else {}
    first = (day2.get("items") or [{}])[0]
    check("次日从第 1 晚酒店出发", first.get("fromPoiId") == hotel,
          str(first.get("fromPoiId")))

    bad_status, _ = _request("POST", "/api/itinerary/plan", body={
        "days": 3, "nights": 2, "useAlns": False,
        "lodgingPoiIds": [hotel, non_hotel],
    }, token=token)
    check("非住宿点作为酒店被拒绝", bad_status == 400, f"HTTP {bad_status}")
    return int(data["id"]) if data.get("id") else 0


def test_unmet(token: str) -> int:
    status, resp = _request("POST", "/api/itinerary/plan", body={
        "days": 1, "useAlns": False, "mustVisitIds": [99999999],
        "startDate": "2026-12-07"}, token=token)
    check("不可满足必去点仍返回", status == 200 and resp.get("code") == 0,
          f"HTTP {status}")
    data = resp.get("data") or {}
    summary = data.get("summary") or {}
    check("报告未满足必去点", 99999999 in (summary.get("unmetMustVisit") or []),
          str(summary.get("unmetMustVisit")))
    check("标记不可行", summary.get("feasible") is False, str(summary.get("feasible")))
    row = query("SELECT status FROM itinerary WHERE id=%s", (int(data["id"]),))
    check("不可行存 draft", row and row[0][0] == "draft", str(row))
    return int(data["id"])


def test_long_trip(token: str) -> int:
    """长行程验证 ALNS 时间预算：10 天以上耗时明显上升，必须被时间上限兜住。"""
    t0 = time.time()
    status, resp = _request("POST", "/api/itinerary/plan",
                            body={"days": 10, "useAlns": True}, token=token)
    elapsed = time.time() - t0
    check("10 天行程生成", status == 200 and resp.get("code") == 0, f"HTTP {status}")
    data = resp.get("data") or {}
    alns = data.get("alns") or {}
    check("10 天行程不超时", elapsed < 25, f"{elapsed:.1f}s")
    check("时间预算已透传", (alns.get("timeLimit") or 0) > 0,
          f"iterations={alns.get('iterations')} executed={alns.get('executed')} "
          f"stoppedEarly={alns.get('stoppedEarly')}")
    return int(data["id"])


def test_query(token: str, created: list[int], spots: list[int]) -> None:
    """TD-50：列表 / 详情 / 删除，以及鉴权与归属隔离。"""
    status, resp = _request("GET", "/api/itinerary/list?page=1&size=10", token=token)
    data = resp.get("data") or {}
    check("行程列表", status == 200 and resp.get("code") == 0,
          f"HTTP {status} / total={data.get('total')}")
    rows = data.get("list") or []
    check("列表总数", int(data.get("total") or 0) == len(created),
          f"{data.get('total')} / {len(created)}")
    listed = [int(r["id"]) for r in rows]
    check("列表按时间倒序", listed == sorted(created, reverse=True), str(listed))
    check("列表只返回摘要",
          all("items" not in r and isinstance(r.get("days"), int) for r in rows),
          "不含明细")

    status, resp = _request("GET", "/api/itinerary/list?page=2&size=2", token=token)
    page2 = (resp.get("data") or {}).get("list") or []
    check("分页生效", len(page2) == min(2, max(0, len(created) - 2)),
          f"page=2 size=2 -> {len(page2)} 条")

    status, resp = _request("GET", "/api/itinerary/list?page=0", token=token)
    check("page=0 参数校验", status == 400 and resp.get("code") == 10001, f"HTTP {status}")
    status, resp = _request("GET", "/api/itinerary/list?size=100", token=token)
    check("size 超上限校验", status == 400 and resp.get("code") == 10001, f"HTTP {status}")
    status, resp = _request("GET", "/api/itinerary/list?page=99&size=10", token=token)
    beyond = resp.get("data") or {}
    check("超出页码返回空列表",
          status == 200 and not beyond.get("list")
          and int(beyond.get("total") or 0) == len(created),
          f"list={len(beyond.get('list') or [])} total={beyond.get('total')}")
    status, resp = _request("GET", "/api/itinerary/abc", token=token)
    check("非法 ID 类型", status == 400 and resp.get("code") == 10003, f"HTTP {status}")

    target = created[0]
    status, resp = _request("GET", f"/api/itinerary/{target}", token=token)
    detail = resp.get("data") or {}
    check("行程详情", status == 200 and resp.get("code") == 0, f"HTTP {status}")
    check("详情天数补全", len(detail.get("days") or []) == int(detail.get("dayCount") or 0),
          f"{len(detail.get('days') or [])} / {detail.get('dayCount')}")
    items = [i for day in (detail.get("days") or []) for i in (day.get("items") or [])]
    check("详情条目含 POI 名称", bool(items) and all(i.get("poiName") for i in items),
          f"{len(items)} 条")
    check("详情时间格式 HH:mm",
          all(len(i.get("arriveTime") or "") == 5 for i in items if i.get("arriveTime")),
          str(items[0].get("arriveTime") if items else None))
    cost_ok = all(
        abs(float(day.get("cost") or 0) - round(sum(
            float(i.get("costEstimate") or 0) + float(i.get("travelCost") or 0)
            for i in day.get("items") or []), 2)) < 0.02
        for day in detail.get("days") or [])
    check("每日花费=消费+交通", cost_ok)
    check("参数快照回显", (detail.get("params") or {}).get("startDate") is not None,
          str(list((detail.get("params") or {}).keys())[:4]))
    check("画像快照回显", detail.get("pace") is not None, str(detail.get("pace")))

    status, resp = _request("GET", f"/api/itinerary/{created[1]}", token=token)
    detail2 = resp.get("data") or {}
    must = [int(i["poiId"]) for day in (detail2.get("days") or [])
            for i in (day.get("items") or []) if i.get("mustVisit")]
    check("必去点回显为 mustVisit", sorted(must) == sorted(spots), str(must))

    status, resp = _request("GET", f"/api/itinerary/{target}")
    check("详情需登录", status == 401 and resp.get("code") == 11001, f"HTTP {status}")

    other = f"itino{int(time.time())}"
    status, resp = _request("POST", "/api/auth/register", body={
        "username": other, "password": "test123456", "nickname": "他人"})
    check("注册第二个用户", status == 200 and resp.get("code") == 0, str(resp))
    token2 = (resp.get("data") or {}).get("token")
    if not token2:
        return
    status, resp = _request("GET", f"/api/itinerary/{target}", token=token2)
    check("他人行程不可读", status == 403 and resp.get("code") == 11002,
          f"HTTP {status} / code {resp.get('code')}")
    status, resp = _request("DELETE", f"/api/itinerary/{target}", token=token2)
    check("他人行程不可删", status == 403, f"HTTP {status}")
    status, resp = _request("GET", "/api/itinerary/list", token=token2)
    check("他人列表为空", int((resp.get("data") or {}).get("total") or 0) == 0,
          str((resp.get("data") or {}).get("total")))

    status, resp = _request("GET", "/api/itinerary/99999999", token=token)
    check("不存在返回 404/13003", status == 404 and resp.get("code") == 13003,
          f"HTTP {status} / code {resp.get('code')}")

    status, resp = _request("DELETE", f"/api/itinerary/{target}", token=token)
    check("删除行程", status == 200 and resp.get("code") == 0, f"HTTP {status}")
    status, resp = _request("GET", f"/api/itinerary/{target}", token=token)
    check("删除后详情 404", status == 404 and resp.get("code") == 13003, f"HTTP {status}")
    left = query("SELECT COUNT(*) FROM itinerary_item WHERE itinerary_id=%s", (target,))
    check("级联删除明细", int(left[0][0]) == 0, f"{left[0][0]} 条残留")
    status, resp = _request("GET", "/api/itinerary/list", token=token)
    check("删除后列表减一", int((resp.get("data") or {}).get("total") or 0) == len(created) - 1,
          str((resp.get("data") or {}).get("total")))


def test_no_reuse(token: str, user_id: int) -> None:
    """同一参数重复提交也会重新计算，不复用旧行程。"""
    body = {"days": 2, "useAlns": False, "startDate": "2026-12-09", "title": "重算测试"}
    status1, first = _request("POST", "/api/itinerary/plan", body=body, token=token)
    status2, second = _request("POST", "/api/itinerary/plan", body=body, token=token)
    d1 = first.get("data") or {}
    d2 = second.get("data") or {}
    check("两次提交均成功", status1 == 200 and status2 == 200, f"{status1} / {status2}")
    check("两次生成不同行程", d1.get("id") != d2.get("id"),
          f"id {d1.get('id')} / {d2.get('id')}")
    check("两次均未标记复用",
          d1.get("reused") is False and d2.get("reused") is False,
          f"{d1.get('reused')} / {d2.get('reused')}")
    check("两次都有算法版本", bool(d1.get("algoVersion")) and bool(d2.get("algoVersion")),
          f"{d1.get('algoVersion')} / {d2.get('algoVersion')}")
    check("两次都返回完整明细",
          bool(d2.get("days")) and all(day.get("items") for day in d2.get("days") or []),
          f"{len(d2.get('days') or [])} 天")
    cnt = query("SELECT COUNT(*) FROM itinerary WHERE user_id=%s "
                "AND request_hash=(SELECT request_hash FROM itinerary WHERE id=%s)",
                (user_id, int(d1["id"])))
    check("同参数保留两条记录", int(cnt[0][0]) == 2, f"{cnt[0][0]} 条")
    for iid in (d1.get("id"), d2.get("id")):
        if iid:
            _request("DELETE", f"/api/itinerary/{iid}", token=token)


def test_concurrent(token: str, user_id: int) -> None:
    """并发重复提交：同参同时到达只允许一条落库。"""
    body = {"days": 3, "useAlns": True, "startDate": "2026-12-10", "title": "并发测试"}
    results: list[tuple[int, dict]] = []

    def fire() -> None:
        results.append(_request("POST", "/api/itinerary/plan", body=body, token=token))

    threads = [threading.Thread(target=fire) for _ in range(2)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    statuses = [s for s, _ in results]
    ids = {int((r.get("data") or {})["id"]) for s, r in results
           if s == 200 and (r.get("data") or {}).get("id")}
    check("并发无 5xx", all(s < 500 for s in statuses), str(statuses))
    check("并发只成功一条", len(ids) == 1, f"statuses={statuses} ids={ids}")
    if ids:
        cnt = query("SELECT COUNT(*) FROM itinerary WHERE user_id=%s "
                    "AND request_hash=(SELECT request_hash FROM itinerary WHERE id=%s)",
                    (user_id, next(iter(ids))))
        check("并发只落一条", int(cnt[0][0]) == 1, f"{cnt[0][0]} 条")


def test_share(token: str, target: int) -> None:
    """F-09：只读分享链接的生成、幂等、匿名读取与取消。"""
    status, resp = _request("POST", f"/api/itinerary/{target}/share", token=token)
    data = resp.get("data") or {}
    share_token = data.get("shareToken") or ""
    check("生成分享链接", status == 200 and len(share_token) == 32, f"{share_token[:8]}…")
    check("分享地址拼接", (data.get("shareUrl") or "").endswith("/" + share_token),
          str(data.get("shareUrl")))

    status, again = _request("POST", f"/api/itinerary/{target}/share", token=token)
    check("重复分享幂等",
          (again.get("data") or {}).get("shareToken") == share_token,
          str((again.get("data") or {}).get("shareToken")))

    status, resp = _request("GET", f"/api/share/itinerary/{share_token}")
    shared = resp.get("data") or {}
    check("匿名可读分享", status == 200 and resp.get("code") == 0, f"HTTP {status}")
    check("分享不含隐私字段",
          "params" not in shared and "interests" not in shared and "userId" not in shared,
          str(sorted(shared.keys())))
    check("分享含逐日明细",
          int(shared.get("dayCount") or 0) > 0
          and len(shared.get("days") or []) == int(shared.get("dayCount") or 0),
          f"{len(shared.get('days') or [])} 天")

    status, resp = _request("GET", "/api/share/itinerary/" + "0" * 32)
    check("无效 token 返回 404", status == 404 and resp.get("code") == 13003,
          f"HTTP {status} / code {resp.get('code')}")

    other = f"shareo{int(time.time())}"
    status, resp = _request("POST", "/api/auth/register", body={
        "username": other, "password": "test123456", "nickname": "路人"})
    token2 = (resp.get("data") or {}).get("token")
    if token2:
        status, resp = _request("POST", f"/api/itinerary/{target}/share", token=token2)
        check("他人不可分享", status == 403, f"HTTP {status}")

    status, resp = _request("DELETE", f"/api/itinerary/{target}/share", token=token)
    check("取消分享", status == 200 and resp.get("code") == 0, f"HTTP {status}")
    status, resp = _request("GET", f"/api/share/itinerary/{share_token}")
    check("取消后链接失效", status == 404 and resp.get("code") == 13003, f"HTTP {status}")


def main() -> None:
    test_health()
    username = f"itin_{int(time.time())}"
    status, resp = _request("POST", "/api/auth/register", body={
        "username": username, "password": "test123456", "nickname": "行程冒烟"})
    if status != 200 or resp.get("code") != 0:
        sys.exit(f"注册失败：{resp}")
    token = resp["data"]["token"]
    user_id = int(resp["data"]["user"]["id"])
    spots, hotel = pick_pois()
    print(f"[INFO] 测试用户 {username}(id={user_id})，必去点 {spots}，酒店 {hotel}")

    try:
        test_guards(token)
        data = test_basic(token)
        if not data.get("id"):
            FAILS.append("基础行程生成失败，跳过后续落库与覆盖用例")
        else:
            created = [int(data["id"])]
            test_persistence(data)
            created.append(test_override(token, user_id, spots, hotel))
            multi_id = test_multi_lodging(token, hotel, spots[0])
            if multi_id:
                created.append(multi_id)
            created.append(test_unmet(token))
            created.append(test_long_trip(token))
            test_query(token, created, spots)
            test_no_reuse(token, user_id)
            test_concurrent(token, user_id)
            test_share(token, created[1])
    except AssertionError as exc:
        FAILS.append(f"断言异常：{exc}")
        print(f"  [FAIL] {exc}")

    print(f"\n结果：{'全部通过' if not FAILS else '失败 ' + '、'.join(FAILS)}")
    if FAILS:
        sys.exit(1)


if __name__ == "__main__":
    main()
