"""智能助手 P0 冒烟：规则用例、匿名访问、参数校验与讲解鉴权。

前置：后端已启动（默认 http://127.0.0.1:20001）。
可选环境变量：ASSISTANT_BASE、ASSISTANT_TOKEN、ASSISTANT_ITINERARY_ID。
用法：python scripts/smoke_assistant.py
"""
from __future__ import annotations

import json
import os
from urllib.error import HTTPError
from urllib.request import Request, urlopen

BASE = os.getenv("ASSISTANT_BASE", "http://127.0.0.1:20001").rstrip("/")
FAILS: list[str] = []


def check(name: str, cond: bool, detail: str = "") -> None:
    print(f"  [{'OK' if cond else 'FAIL'}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        FAILS.append(name)


def request(path: str, body: dict, token: str | None = None) -> tuple[int, dict]:
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = Request(BASE + path, data=json.dumps(body).encode("utf-8"), headers=headers, method="POST")
    try:
        with urlopen(req, timeout=20) as response:
            return response.status, json.loads(response.read().decode("utf-8"))
    except HTTPError as error:
        return error.code, json.loads(error.read().decode("utf-8"))


def parse(text: str) -> tuple[int, dict]:
    return request("/api/assistant/parse", {"text": text})


def get(path: str, token: str | None = None, raw: bool = False):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    req = Request(BASE + path, headers=headers, method="GET")
    try:
        with urlopen(req, timeout=30) as response:
            body = response.read()
            return response.status, body if raw else json.loads(body.decode("utf-8"))
    except HTTPError as error:
        return error.code, json.loads(error.read().decode("utf-8"))


def main() -> None:
    cases = [
        ("安静山水与上海越界", "想去一个安静风景优美有山有水的地方，离上海40km左右，请给我安排衣食住行",
         lambda d: d["slots"]["pace"] == "relaxed" and "风景名胜" in d["slots"]["interests"]
         and "days" in d["missing"] and any("上海" in w for w in d["warnings"])),
        ("中文天数与预算", "杭州两天一晚，预算800，别太赶",
         lambda d: d["slots"]["days"] == 2 and d["slots"]["nights"] == 1
         and d["slots"]["budgetAmount"] == 800 and d["slots"]["pace"] == "relaxed"),
        ("亲子与经济住宿", "带孩子去杭州玩三天，住便宜点",
         lambda d: d["slots"]["companion"] == "family" and d["slots"]["days"] == 3
         and d["slots"]["lodgingPreference"] == "cheap"),
        ("紧凑一日游", "特种兵一日游，尽量多逛",
         lambda d: d["slots"]["days"] == 1 and d["slots"]["pace"] == "packed"),
        ("模糊输入不臆测", "帮我安排一下",
         lambda d: all(k in d["missing"] for k in ("days", "pace", "budget", "companion", "interests"))),
    ]
    for name, text, predicate in cases:
        status, response = parse(text)
        data = response.get("data") or {}
        check(name, status == 200 and response.get("code") == 0 and predicate(data),
              f"HTTP {status}, source={data.get('source')}")

    status, response = parse("   ")
    check("空文本 400/17001", status == 400 and response.get("code") == 17001)
    status, response = parse("旅" * 501)
    check("超长文本 400/17001", status == 400 and response.get("code") == 17001)

    status, response = request("/api/assistant/explain", {"itineraryId": 1})
    check("讲解匿名访问返回 401", status == 401 and response.get("code") == 11001)
    status, response = request("/api/assistant/itinerary/adjust", {"itineraryId": 1, "text": "酒店换便宜点"})
    check("行程调整匿名访问返回 401", status == 401 and response.get("code") == 11001)
    token = os.getenv("ASSISTANT_TOKEN")
    itinerary_id = os.getenv("ASSISTANT_ITINERARY_ID")
    if token and itinerary_id:
        status, response = request("/api/assistant/explain", {"itineraryId": int(itinerary_id)}, token)
        data = response.get("data") or {}
        check("本人行程讲解", status == 200 and data.get("source") == "template"
              and all(len(day.get("reasons") or []) >= 2 for day in data.get("days") or []))
        status, response = request("/api/assistant/itinerary/adjust",
                                   {"itineraryId": int(itinerary_id), "text": "酒店换便宜点"}, token)
        data = response.get("data") or {}
        check("住宿调整返回重规划条件", status == 200 and data.get("action") == "REPLAN"
              and data.get("requiresConfirmation") is True
              and (data.get("replanQuery") or {}).get("lodgingPreference") == "cheap"
              and "lodgingPoiIds" not in (data.get("replanQuery") or {}))
        status, response = request("/api/assistant/itinerary/adjust",
                                   {"itineraryId": int(itinerary_id), "text": "帮我安排一下"}, token)
        check("不支持的调整指令返回 400", status == 400 and response.get("code") == 10001)

        status, body = get(f"/api/assistant/explain/stream?itineraryId={itinerary_id}", token, raw=True)
        events = [line[6:].strip() for line in body.decode("utf-8").splitlines()
                  if line.startswith("event:")]
        check("讲解 SSE 分段推送", status == 200 and events[:1] == ["overview"]
              and "day" in events and events[-1] == "done", ",".join(events))

        status, response = get(f"/api/itinerary/{itinerary_id}/weather", token)
        data = response.get("data") or {}
        available = data.get("available")
        check("天气接口可用或明确不可用", status == 200 and (
            (available is True and all(day.get("tip") for day in data.get("days") or []))
            or (available is False and bool(data.get("message")))))

    print(f"\n结果：{'全部通过' if not FAILS else f'{len(FAILS)} 项失败'}")
    raise SystemExit(1 if FAILS else 0)


if __name__ == "__main__":
    main()
