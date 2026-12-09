"""页面编辑 + AI 助手的回归测试用例。

覆盖：
    页面编辑：改停留、加点、换景点、必去幂等、排序、入住时间、单段/整天交通、
              清空当天、跨天移动、加天/删天、住宿删除边界、多步撤销历史。
    AI 助手：定位、删除确认、别名替换/加点/条目定位、必去幂等与文案区分、
              类型+位置、条件批量删除、多动作合并撤销、失败回滚、住宿建议、
              超时提醒、翻页与不支持指令。

前置：docker compose 已启动，测试账号可登录，行程 263 可编辑。
用法：
    python scripts/smoke_edit_assistant.py
环境变量：
    TRAVEL_API_BASE  后端地址，默认 http://localhost:20001
    TRAVEL_TEST_ITINERARY  行程 ID，默认 263
"""

from __future__ import annotations

import json
import os
from decimal import Decimal
from urllib.error import HTTPError
from urllib.parse import quote
from urllib.request import Request, urlopen

BASE = os.getenv("TRAVEL_API_BASE", "http://localhost:20001")
ITINERARY_ID = int(os.getenv("TRAVEL_TEST_ITINERARY", "263"))
FAILS: list[str] = []


def check(name: str, cond: bool, detail: str = "") -> None:
    print(f"  [{'OK' if cond else 'FAIL'}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        FAILS.append(name)


def request(method: str, path: str, body: dict | None = None,
            token: str | None = None, params: str = "") -> tuple[int, dict]:
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = Request(f"{BASE}{path}{params}", data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=60) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except HTTPError as exc:
        return exc.code, json.loads(exc.read().decode("utf-8"))


def login() -> str:
    status, body = request("POST", "/api/auth/login",
                           {"username": "chat_demo", "password": "test123456"})
    check("登录测试账号", status == 200 and body.get("code") == 0)
    return body["data"]["token"]


def detail(token: str) -> dict:
    status, body = request("GET", f"/api/itinerary/{ITINERARY_ID}", token=token)
    assert status == 200 and body.get("code") == 0, body
    return body["data"]


def data_of(body: dict) -> dict:
    return body.get("data") or {}


def message_of(body: dict) -> str:
    return data_of(body).get("message") or body.get("message") or ""


def assist(token: str, text: str, confirmed: bool = False) -> tuple[int, dict]:
    return request("POST", "/api/assistant/itinerary/adjust",
                   {"itineraryId": ITINERARY_ID, "text": text, "confirmed": confirmed}, token)


def undo(token: str, steps: int = 1) -> dict:
    status, body = request("POST", f"/api/itinerary/{ITINERARY_ID}/undo",
                           token=token, params=f"?steps={steps}")
    check(f"撤销 {steps} 步", status == 200, str(body)[:120])
    return detail(token)


def reset_undo(token: str) -> None:
    for _ in range(6):
        if int(detail(token).get("undoCount") or 0) == 0:
            return
        request("POST", f"/api/itinerary/{ITINERARY_ID}/undo", token=token, params="?steps=8")


def signature(data: dict) -> str:
    days = []
    for day in data.get("days") or []:
        days.append([
            (item.get("id"), item.get("itemType"), item.get("arriveTime"),
             item.get("leaveTime"), item.get("stayMinutes"), item.get("travelMode"),
             item.get("travelMinutes"), item.get("mustVisit"))
            for item in day.get("items") or []
        ])
    return json.dumps({
        "dayCount": data.get("dayCount"),
        "nights": data.get("nights"),
        "cost": str(data.get("totalCost")),
        "days": days,
    }, ensure_ascii=False, sort_keys=True)


def items_of(data: dict, day_index: int) -> list[dict]:
    for day in data.get("days") or []:
        if day.get("dayIndex") == day_index:
            return day.get("items") or []
    return []


def non_lodging(items: list[dict], item_type: str | None = None) -> list[dict]:
    rows = [item for item in items if item.get("itemType") != "lodging"]
    if item_type:
        rows = [row for row in rows if row.get("itemType") == item_type]
    return rows


def find_item(data: dict, item_id: int | None = None, name: str | None = None) -> dict | None:
    for day in data.get("days") or []:
        for item in day.get("items") or []:
            if item_id is not None and item.get("id") == item_id:
                return item
            if name is not None and item.get("poiName") == name:
                return item
    return None


def find_poi(token: str, keyword: str) -> dict | None:
    status, body = request("GET", f"/api/poi/search?keyword={quote(keyword)}&size=10&plannable=1",
                           token=token)
    if status != 200:
        return None
    rows = (data_of(body).get("list") or [])
    candidates = [row for row in rows if row.get("categoryL1") != "住宿服务"]
    exact = [row for row in candidates if row.get("name") == keyword]
    return (exact or candidates or [None])[0]


def expect_baseline(name: str, token: str, baseline: dict) -> None:
    current = detail(token)
    check(name, signature(current) == signature(baseline))
    check("撤销记录清空", int(current.get("undoCount") or 0) == 0)


def page_edit_cases(token: str, baseline: dict) -> None:
    d1 = items_of(baseline, 1)
    d1_plain = non_lodging(d1)
    visit1 = non_lodging(d1, "visit")[0]
    lodging1 = [item for item in d1 if item.get("itemType") == "lodging"][0]
    poi = find_poi(token, "胡雪岩故居")
    check("页面编辑：测试 POI 可获取", poi is not None)

    print("\n[P1] 改停留时长")
    status, body = request("PUT", f"/api/itinerary/{ITINERARY_ID}/items/{visit1['id']}/stay",
                           {"stayMinutes": 45}, token)
    check("改停留成功", status == 200 and find_item(detail(token), visit1["id"]).get("stayMinutes") == 45)
    undo(token)
    expect_baseline("改停留撤销还原", token, baseline)

    print("\n[P2] 添加点位（指定锚点）")
    anchor = d1_plain[0]
    status, body = request("POST", f"/api/itinerary/{ITINERARY_ID}/items",
                           {"dayIndex": 1, "poiId": poi["id"], "afterItemId": anchor["id"]}, token)
    added = find_item(detail(token), name=poi["name"])
    check("加点成功", status == 200 and added is not None)
    check("插入到锚点之后", added is not None and
          [i["id"] for i in items_of(detail(token), 1)].index(added["id"]) ==
          [i["id"] for i in items_of(detail(token), 1)].index(anchor["id"]) + 1)
    undo(token)
    expect_baseline("加点撤销还原", token, baseline)

    print("\n[P3] 换景点")
    status, body = request("POST", f"/api/itinerary/{ITINERARY_ID}/items/{visit1['id']}/replace",
                           {"poiId": poi["id"]}, token)
    replaced = find_item(detail(token), visit1["id"])
    check("换景点成功", status == 200 and replaced.get("poiName") == poi["name"])
    undo(token)
    expect_baseline("换景点撤销还原", token, baseline)

    print("\n[P4] 必去幂等")
    status, body = request("PUT", f"/api/itinerary/{ITINERARY_ID}/items/{visit1['id']}/lock",
                           {"locked": True}, token)
    check("设置必去成功", status == 200 and find_item(detail(token), visit1["id"]).get("mustVisit") is True)
    count_after_first = int(detail(token).get("undoCount") or 0)
    request("PUT", f"/api/itinerary/{ITINERARY_ID}/items/{visit1['id']}/lock", {"locked": True}, token)
    check("重复必去不新增撤销", int(detail(token).get("undoCount") or 0) == count_after_first)
    undo(token)
    expect_baseline("必去撤销还原", token, baseline)

    print("\n[P5] 当天排序")
    ids = [item["id"] for item in d1_plain]
    check("当天可移动条目至少 2 个", len(ids) >= 2)
    reversed_ids = list(reversed(ids))
    status, body = request("PUT", f"/api/itinerary/{ITINERARY_ID}/days/1/order",
                           {"itemIds": reversed_ids}, token)
    first_now = [item["id"] for item in items_of(detail(token), 1) if item.get("itemType") != "lodging"][0]
    check("排序生效", status == 200 and first_now == reversed_ids[0])
    undo(token)
    expect_baseline("排序撤销还原", token, baseline)

    print("\n[P6] 调整入住时间")
    status, body = request("PUT", f"/api/itinerary/{ITINERARY_ID}/items/{lodging1['id']}/time",
                           {"arriveTime": "18:30"}, token)
    check("入住时间生效", status == 200 and find_item(detail(token), lodging1["id"]).get("arriveTime") == "18:30")
    undo(token)
    expect_baseline("入住时间撤销还原", token, baseline)

    print("\n[P7] 单段交通方式")
    segment = d1_plain[1]
    status, body = request("PUT", f"/api/itinerary/{ITINERARY_ID}/items/{segment['id']}/travel-mode",
                           {"travelMode": "transit"}, token)
    check("单段交通生效", status == 200 and find_item(detail(token), segment["id"]).get("travelMode") == "transit")
    undo(token)
    expect_baseline("单段交通撤销还原", token, baseline)

    print("\n[P8] 整天交通方式")
    status, body = request("PUT", f"/api/itinerary/{ITINERARY_ID}/days/1/travel-mode",
                           {"travelMode": "walk"}, token)
    modes = {item.get("travelMode") for item in non_lodging(items_of(detail(token), 1))}
    check("整天交通生效", status == 200 and modes <= {"walk", "estimate"})
    undo(token)
    expect_baseline("整天交通撤销还原", token, baseline)

    print("\n[P9] 清空当天")
    status, body = request("POST", f"/api/itinerary/{ITINERARY_ID}/days/1/clear", token=token)
    remaining = items_of(detail(token), 1)
    check("清空后仅保留住宿", status == 200 and
          all(item.get("itemType") == "lodging" for item in remaining), str(len(remaining)))
    undo(token)
    expect_baseline("清空撤销还原", token, baseline)

    print("\n[P10] 跨天移动")
    moving = d1_plain[0]
    status, body = request("POST", f"/api/itinerary/{ITINERARY_ID}/items/{moving['id']}/move",
                           {"targetDayIndex": 2}, token)
    moved = find_item(detail(token), moving["id"])
    check("跨天移动生效", status == 200 and moved is not None)
    check("已落到第 2 天", any(item["id"] == moving["id"] for item in items_of(detail(token), 2)))
    undo(token)
    expect_baseline("跨天移动撤销还原", token, baseline)

    print("\n[P11] 加天与删天")
    status, body = request("POST", f"/api/itinerary/{ITINERARY_ID}/days", {}, token)
    check("加一天成功", status == 200 and detail(token).get("dayCount") == 3)
    status, body = request("DELETE", f"/api/itinerary/{ITINERARY_ID}/days/3?force=true", token=token)
    check("删除第 3 天成功", status == 200 and detail(token).get("dayCount") == 2)
    undo(token, 2)
    expect_baseline("加天删天两步撤销还原", token, baseline)

    print("\n[P12] 住宿删除边界")
    status, body = request("DELETE", f"/api/itinerary/{ITINERARY_ID}/items/{lodging1['id']}", token=token)
    check("住宿删除被拒绝", status == 400 and "住宿" in message_of(body), message_of(body))
    check("拒绝时不写撤销", int(detail(token).get("undoCount") or 0) == 0)
    expect_baseline("边界后仍在基线", token, baseline)

    print("\n[P13] 多步撤销历史")
    for minutes in (30, 45, 60):
        status, body = request("PUT", f"/api/itinerary/{ITINERARY_ID}/items/{visit1['id']}/stay",
                               {"stayMinutes": minutes}, token)
        check(f"连续改停留 {minutes} 分钟", status == 200)
    status, body = request("GET", f"/api/itinerary/{ITINERARY_ID}/undo/history", token=token)
    steps = data_of(body).get("steps") or []
    check("历史保留 3 步", len(steps) == 3, str([s.get("label") for s in steps]))
    check("最新一步在最前", steps and "60" in (steps[0].get("label") or ""), str(steps[:1]))
    undo(token, 3)
    expect_baseline("按第 3 步回退还原", token, baseline)


def assistant_cases(token: str, baseline: dict) -> None:
    d1 = items_of(baseline, 1)
    d2 = items_of(baseline, 2)
    d1_plain = non_lodging(d1)
    d2_plain = non_lodging(d2)
    hotel = [item for item in d1 if item.get("itemType") == "lodging"][0]["poiName"]
    visit1 = non_lodging(d1, "visit")[0]

    print("\n[A1] 名称定位")
    status, body = assist(token, "第2天最后一个景点在哪")
    check("按类型+位置定位", status == 200 and "找到了" in message_of(body), message_of(body))
    expect_baseline("定位不写撤销", token, baseline)

    print("\n[A2] 删除确认")
    target = d2_plain[0]
    status, body = assist(token, f"删掉第2天{target['poiName']}")
    check("删除先预览", data_of(body).get("requiresConfirmation") is True, message_of(body))
    status, body = assist(token, f"删掉第2天{target['poiName']}", confirmed=True)
    check("确认后删除", status == 200 and data_of(body).get("applied") is True, message_of(body))
    check("目标已移除", find_item(detail(token), target["id"]) is None)
    undo(token)
    expect_baseline("删除撤销还原", token, baseline)

    print("\n[A3] 别名替换")
    status, body = assist(token, "把第1天第二个换成灵隐")
    check("别名替换为灵隐寺", status == 200 and "灵隐寺" in message_of(body), message_of(body))
    check("条目已替换", non_lodging(items_of(detail(token), 1))[1].get("poiName") == "灵隐寺")
    undo(token)
    expect_baseline("别名替换撤销还原", token, baseline)

    print("\n[A4] 别名加点与条目定位")
    status, body = assist(token, "第1天加个河坊街")
    check("别名加点落到清河坊", status == 200 and "清河坊步行街" in message_of(body), message_of(body))
    status, body = assist(token, "河坊街在哪天")
    check("条目别名可定位", status == 200 and "清河坊步行街" in message_of(body), message_of(body))
    undo(token)
    expect_baseline("别名加点撤销还原", token, baseline)

    print("\n[A5] 必去幂等与文案区分")
    status, body = assist(token, "第1天第二个必去")
    check("设置必去", status == 200 and data_of(body).get("applied") is True, message_of(body))
    status, body = assist(token, "第1天第二个必去")
    check("重复必去给提示", "无需重复设置" in message_of(body), message_of(body))
    check("重复必去不新增撤销", int(detail(token).get("undoCount") or 0) == 1)
    status, body = assist(token, "第1天第二个不必去")
    check("不必去=取消必去且保留", "行程中仍保留" in message_of(body), message_of(body))
    status, body = assist(token, "第1天第二个不用去了")
    check("不用去了=移除且需确认", data_of(body).get("requiresConfirmation") is True
          and "将从行程中移除" in message_of(body), message_of(body))
    status, body = assist(token, "第1天第二个不用去了", confirmed=True)
    check("确认后从行程移除", "已从行程中移除" in message_of(body), message_of(body))
    undo(token, 3)
    expect_baseline("三步撤销还原", token, baseline)

    print("\n[A6] 类型+位置必去")
    day2_last_visit = non_lodging(d2, "visit")[-1]
    status, body = assist(token, "第2天最后一个景点必去")
    check("按类型+位置设必去", status == 200 and data_of(body).get("applied") is True, message_of(body))
    locked = [item for item in items_of(detail(token), 2)
              if item.get("poiName") == day2_last_visit["poiName"] and item.get("mustVisit")]
    check("命中的是最后一个景点", len(locked) == 1)
    undo(token)
    expect_baseline("类型位置必去撤销还原", token, baseline)

    print("\n[A7] 条件批量删除")
    all_meals = non_lodging(d1 + d2, "meal")
    status, body = assist(token, "删掉所有餐饮")
    check("批量删除先预览", data_of(body).get("requiresConfirmation") is True
          and f"{len(all_meals)} 个餐饮" in message_of(body), message_of(body))
    check("预览不写撤销", int(detail(token).get("undoCount") or 0) == 0)
    status, body = assist(token, "删掉所有餐饮", confirmed=True)
    after = detail(token)
    remaining_meals = non_lodging(items_of(after, 1) + items_of(after, 2), "meal")
    check("餐饮全部移除", len(remaining_meals) == 0)
    check("批量删除只写 1 步", int(detail(token).get("undoCount") or 0) == 1)
    undo(token)
    expect_baseline("批量删除一次撤销还原", token, baseline)

    print("\n[A8] 多动作合并撤销")
    text = f"{d1_plain[0]['poiName']}必去，删掉第2天{d2_plain[0]['poiName']}"
    status, body = assist(token, text)
    check("多动作先确认", data_of(body).get("requiresConfirmation") is True, message_of(body))
    status, body = assist(token, text, confirmed=True)
    check("确认后执行", status == 200 and data_of(body).get("applied") is True, message_of(body))
    check("多动作只写 1 步", int(detail(token).get("undoCount") or 0) == 1)
    undo(token)
    expect_baseline("多动作一次撤销还原", token, baseline)

    print("\n[A9] 多动作失败回滚")
    status, body = assist(token, "第1天打车，第2天西湖玩5分钟")
    check("第二段非法返回 400", status == 400, message_of(body))
    expect_baseline("第一段改动未残留", token, baseline)

    print("\n[A10] 住宿替代建议")
    status, body = assist(token, f"第1天{hotel}必去")
    check("住宿设必去给建议", status == 200 and "是住宿，不能设为必去" in message_of(body), message_of(body))
    expect_baseline("住宿建议不写撤销", token, baseline)

    print("\n[A11] 超时提醒")
    status, body = assist(token, "第1天第二个停留480分钟")
    warnings = data_of(body).get("warnings") or []
    check("改停留成功", status == 200 and data_of(body).get("applied") is True, message_of(body))
    check("给出超时提醒", any("超出计划" in warning for warning in warnings), str(warnings))
    undo(token)
    expect_baseline("超时提醒撤销还原", token, baseline)

    print("\n[A12] 翻页与不支持指令")
    status, body = assist(token, "换一批")
    check("无待选时换一批提示", status == 400 and "没有待选择的条目" in message_of(body), message_of(body))
    status, body = assist(token, "帮我安排一下")
    check("不支持指令给出提示", status == 400 and "暂不支持" in message_of(body), message_of(body))
    expect_baseline("异常指令后仍在基线", token, baseline)

    print("\n[A13] 模糊数量指令澄清")
    status, body = assist(token, "第二天的景点太多了，帮我删掉两个")
    check("模糊说法转为预览", status == 200 and data_of(body).get("requiresConfirmation") is True
          and "移除 2 个" in message_of(body), message_of(body))
    check("提示可按名称改删", "想删别的点位" in message_of(body), message_of(body))
    expect_baseline("预览不写撤销", token, baseline)

    print("\n[A14] 暂停候选后仍合并为一步撤销")
    merge_text = "第1天第二个必去，删掉杭州"
    status, body = assist(token, merge_text)
    check("含删除的多动作先确认", data_of(body).get("requiresConfirmation") is True, message_of(body))
    status, body = assist(token, merge_text, confirmed=True)
    if data_of(body).get("requiresChoice"):
        check("暂停前先执行并等待候选", data_of(body).get("requiresChoice") is True, message_of(body))
        status, body = assist(token, "1")
        check("候选选完后继续执行", status == 200 and data_of(body).get("applied") is True,
              message_of(body))
    check("整句仍只有 1 步撤销", int(detail(token).get("undoCount") or 0) == 1,
          f"undoCount={detail(token).get('undoCount')}")
    undo(token)
    expect_baseline("暂停合并撤销还原", token, baseline)

    print("\n[A15] 批量删景点保留必去点")
    locked_name = non_lodging(items_of(baseline, 1), "visit")[1]["poiName"]
    status, body = assist(token, "第1天第二个必去")
    check("先设置一个必去点", status == 200 and data_of(body).get("applied") is True, message_of(body))
    status, body = assist(token, "删掉所有景点")
    check("预览提示保留必去点", data_of(body).get("requiresConfirmation") is True
          and "保留 1 个必去点" in message_of(body), message_of(body))
    status, body = assist(token, "删掉所有景点", confirmed=True)
    after = detail(token)
    kept = find_item(after, name=locked_name)
    remaining_visits = non_lodging(items_of(after, 1) + items_of(after, 2), "visit")
    check("必去点保留", kept is not None and kept.get("mustVisit") is True, locked_name)
    check("其他景点已移除", all(item.get("mustVisit") for item in remaining_visits),
          str([i.get("poiName") for i in remaining_visits]))
    undo(token, 2)
    expect_baseline("必去保留撤销还原", token, baseline)


def main() -> None:
    token = login()
    reset_undo(token)
    baseline = detail(token)
    check("基线为 2 天 1 晚", baseline.get("dayCount") == 2 and baseline.get("nights") == 1)
    check("基线费用 472.10", Decimal(str(baseline.get("totalCost"))) == Decimal("472.10"),
          str(baseline.get("totalCost")))
    check("基线无撤销记录", int(baseline.get("undoCount") or 0) == 0)

    try:
        page_edit_cases(token, baseline)
        assistant_cases(token, baseline)
    finally:
        reset_undo(token)
        final = detail(token)
        check("测试后数据已还原", signature(final) == signature(baseline))
        check("测试后撤销已清空", int(final.get("undoCount") or 0) == 0)

    if FAILS:
        print(f"\n失败 {len(FAILS)} 项：{FAILS}")
        raise SystemExit(1)
    print("\n全部通过")


if __name__ == "__main__":
    main()
