# -*- coding: utf-8 -*-
"""V4.1 支付与主项目联动集成回归。

覆盖链路：
1. POI ↔ 门票：商品列表按 poiId 过滤；
2. 行程 ↔ 门票/套餐：行程生成后可取关联商品；
3. 批量下单：多明细下单 → 支付 → 核销码 → 全额退款回补库存；
4. 权益门禁：付费行程攻略锁定 / 购买后解锁；
5. 社区 ↔ 订单：已完成订单晒单带「已购」标记；
6. 算法 ↔ 购买行为：支付成功写入带 POI 和权重的行为事件。

用法：
    python scripts/smoke_integration.py
    TRAVEL_API_BASE=http://127.0.0.1:20001 python scripts/smoke_integration.py

权益/埋点/清理依赖本机 Docker 中的 travel-mysql；不可用时自动跳过并提示。
退出码 0 表示全部通过。
"""
import json
import os
import random
import subprocess
import sys
import time
import uuid
from datetime import date, timedelta

import requests

BASE = os.environ.get("TRAVEL_API_BASE", "http://127.0.0.1:20001").rstrip("/")
MYSQL_CONTAINER = os.environ.get("TRAVEL_MYSQL_CONTAINER", "travel-mysql")
MYSQL_DB = os.environ.get("TRAVEL_MYSQL_DB", "travel_rec")
POI_A, POI_B = 23882, 29605
PASSWORD = "test123456"

passed, failed = [], []


def load_env():
    """本地 .env 读取数据库密码，便于直接运行脚本。"""
    path = os.path.join(os.path.dirname(__file__), "..", ".env")
    if not os.path.exists(path):
        return
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            os.environ.setdefault(key.strip(), value.strip().strip('"').strip("'"))


load_env()
MYSQL_PWD = os.environ.get("MYSQL_ROOT_PASSWORD", "")


def check(name, cond, detail=""):
    if cond:
        passed.append(name)
        print("  PASS", name)
    else:
        failed.append(name)
        print("  FAIL", name, detail)


def api(method, path, token=None, body=None, expected=200):
    headers = {"Authorization": "Bearer " + token} if token else {}
    response = requests.request(method, BASE + path, json=body, headers=headers, timeout=60)
    if response.status_code != expected:
        raise AssertionError(f"{method} {path} -> {response.status_code}: {response.text[:300]}")
    return response.json()


def sql(query):
    result = subprocess.run(
        ["docker", "exec", MYSQL_CONTAINER, "mysql", "-uroot", f"-p{MYSQL_PWD}",
         "--default-character-set=utf8mb4", MYSQL_DB, "-N", "-e", query],
        capture_output=True, text=True, encoding="utf-8")
    if result.returncode != 0:
        raise RuntimeError(result.stderr.strip())
    return result.stdout.strip()


def db_ready():
    if not MYSQL_PWD:
        return False
    try:
        return sql("SELECT 1;") == "1"
    except Exception:
        return False


def register():
    username = "integ" + str(random.randint(100000, 999999))
    data = api("POST", "/api/auth/register", body={
        "username": username, "password": PASSWORD, "nickname": username})["data"]
    return username, data["token"]


def wait_order(token, order_no, statuses, timeout=30):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        last = api("GET", f"/api/orders/{order_no}", token)["data"]
        if last["status"] in statuses:
            return last
        time.sleep(0.5)
    raise AssertionError(f"订单 {order_no} 未到 {statuses}，最后 {last and last['status']}")


def sku_stock(product_id):
    detail = api("GET", f"/api/products/{product_id}")["data"]
    return {s["id"]: s["stock"] for s in detail["skus"]}


def pay(token, order_no):
    payment = api("POST", f"/api/orders/{order_no}/pay", token)["data"]
    api("POST", f"/api/payments/mock/{payment['paymentNo']}/success", token)
    return wait_order(token, order_no, {"COMPLETED"})


def cleanup(uid, sku_baseline):
    user_tables = [r.split("\t")[0] for r in sql(
        "SELECT TABLE_NAME FROM information_schema.COLUMNS "
        f"WHERE TABLE_SCHEMA='{MYSQL_DB}' AND COLUMN_NAME='user_id'").splitlines() if r]
    order_ids = [r for r in sql(
        f"SELECT id FROM order_info WHERE user_id={uid};").splitlines() if r]
    orders = ",".join(order_ids) if order_ids else "0"
    payment_nos = [r for r in sql(
        f"SELECT payment_no FROM payment_order WHERE user_id={uid};").splitlines() if r]
    refund_nos = [r for r in sql(
        f"SELECT refund_no FROM refund_order WHERE user_id={uid};").splitlines() if r]
    stmts = []
    if payment_nos:
        stmts.append("DELETE FROM payment_callback_log WHERE payment_no IN ("
                     + ",".join("'%s'" % n for n in payment_nos) + ")")
    if refund_nos:
        stmts.append("DELETE FROM refund_callback_log WHERE refund_no IN ("
                     + ",".join("'%s'" % n for n in refund_nos) + ")")
    for table in user_tables:
        stmts.append(f"DELETE FROM {table} WHERE user_id={uid}")
    order_tables = [r.split("\t")[0] for r in sql(
        "SELECT TABLE_NAME FROM information_schema.COLUMNS "
        f"WHERE TABLE_SCHEMA='{MYSQL_DB}' AND COLUMN_NAME='order_id'").splitlines() if r]
    for table in order_tables:
        stmts.append(f"DELETE FROM {table} WHERE order_id IN ({orders})")
    stmts.append(f"DELETE FROM notification WHERE target_type='ORDER' AND target_id IN ({orders})")
    stmts.append(f"DELETE FROM post WHERE user_id={uid}")
    stmts.append(f"DELETE FROM order_info WHERE id IN ({orders})")
    stmts.append(f"DELETE FROM user WHERE id={uid}")
    for sku_id, stock in sku_baseline.items():
        stmts.append(f"UPDATE product_sku SET stock={stock} WHERE id={sku_id}")
    sql("SET FOREIGN_KEY_CHECKS=0; " + "; ".join(stmts) + "; SET FOREIGN_KEY_CHECKS=1;")


def main():
    print("V4.1 联动集成回归：", BASE)
    _username, token = register()
    check("注册测试账号", bool(token))
    db = db_ready()
    if not db:
        print("  提示：未连接 travel-mysql，权益门禁/埋点/库存断言将跳过")

    # 1. POI ↔ 门票
    list_a = api("GET", f"/api/products?poiId={POI_A}&page=1&size=50")["data"]["list"]
    list_b = api("GET", f"/api/products?poiId={POI_B}&page=1&size=50")["data"]["list"]
    check("按 POI 过滤门票：灵隐寺", list_a and all(p["poiId"] == POI_A for p in list_a),
          [(p["id"], p["poiId"]) for p in list_a])
    check("按 POI 过滤门票：雷峰塔", list_b and all(p["poiId"] == POI_B for p in list_b),
          [(p["id"], p["poiId"]) for p in list_b])

    # 2. 行程 ↔ 门票/套餐
    plan = api("POST", "/api/itinerary/plan", token, {
        "days": 2, "nights": 1, "pace": "relaxed", "budgetLevel": "medium",
        "companion": "solo", "startDate": str(date.today() + timedelta(days=7)),
        "mustVisitIds": [POI_A, POI_B], "useAlns": False, "preview": False})["data"]
    itinerary_id = plan["id"]
    related = api("GET", f"/api/itinerary/{itinerary_id}/related-products", token)["data"]
    groups = {g["poiId"]: g for g in related["poiGroups"]}
    check("行程返回两个景点的门票", POI_A in groups and POI_B in groups, list(groups))
    check("行程返回套餐", len(related["packages"]) > 0, len(related["packages"]))
    sku_a = next(s for s in groups[POI_A]["skus"] if s["stock"] > 0)
    sku_b = next(s for s in groups[POI_B]["skus"] if s["stock"] > 0)

    # 3. 批量下单 → 支付 → 退款回补
    stock_a = sku_stock(sku_a["productId"])
    stock_b = sku_stock(sku_b["productId"])
    baseline = {**stock_a, **stock_b}
    batch = api("POST", "/api/orders/batch", token, {
        "items": [{"skuId": sku_a["skuId"], "quantity": 1},
                  {"skuId": sku_b["skuId"], "quantity": 1}],
        "clientToken": "integ-batch-" + uuid.uuid4().hex[:12]})["data"]
    batch = pay(token, batch["orderNo"])
    check("批量下单支付完成", batch["status"] == "COMPLETED", batch["status"])
    tickets = [t for t in api("GET", "/api/tickets", token)["data"] if t["orderNo"] == batch["orderNo"]]
    check("批量订单生成 2 个核销码", len(tickets) == 2, len(tickets))
    api("POST", f"/api/orders/{batch['orderNo']}/refund", token, {"reason": "集成回归"})
    refunded = api("GET", f"/api/orders/{batch['orderNo']}", token)["data"]
    check("批量订单全额退款", refunded["status"] == "REFUNDED", refunded["status"])
    if db:
        check("退款回补库存", sku_stock(sku_a["productId"]) == stock_a
              and sku_stock(sku_b["productId"]) == stock_b)

    # 4. 社区 ↔ 订单
    single = api("POST", "/api/orders", token, {
        "skuId": sku_a["skuId"], "quantity": 1,
        "clientToken": "integ-post-" + uuid.uuid4().hex[:12]})["data"]
    single = pay(token, single["orderNo"])
    post = api("POST", "/api/community/posts", token, {
        "title": "集成回归晒单", "content": "灵隐寺门票核销很顺利，行程联动下单体验完整。",
        "poiIds": [POI_A], "orderId": single["id"]})["data"]
    post_id = post["id"] if isinstance(post, dict) else post
    detail = api("GET", f"/api/community/posts/{post_id}", token)["data"]
    check("已购晒单带「已购」标记", detail["verifiedPurchase"] is True, detail["verifiedPurchase"])
    normal = api("POST", "/api/community/posts", token, {
        "title": "普通分享", "content": "没有关联订单的普通游记内容。"})["data"]
    plain_id = normal["id"] if isinstance(normal, dict) else normal
    plain = api("GET", f"/api/community/posts/{plain_id}", token)["data"]
    check("普通帖无「已购」标记", plain["verifiedPurchase"] is False, plain["verifiedPurchase"])

    if db:
        # 5. 权益 ↔ 内容门禁
        sql(f"UPDATE itinerary SET is_premium=1, guide_content='集成回归：付费攻略正文。' "
            f"WHERE id={itinerary_id};")
        locked = api("GET", f"/api/itinerary/{itinerary_id}", token)["data"]
        check("付费行程锁定且不下发正文",
              locked["locked"] is True and not locked.get("guideContent"), locked.get("locked"))
        denied = api("GET", f"/api/itinerary/{itinerary_id}/guide", token, expected=403)
        check("未解锁访问攻略 403/13009", denied["code"] == 13009, denied)
        unlock_sku = next(s for s in api("GET", "/api/products/4")["data"]["skus"]
                          if s["status"] == 1)
        order = api("POST", "/api/orders", token, {
            "skuId": unlock_sku["id"], "quantity": 1,
            "clientToken": "integ-guide-" + uuid.uuid4().hex[:12]})["data"]
        pay(token, order["orderNo"])
        deadline = time.time() + 20
        unlocked = False
        while time.time() < deadline:
            codes = [e["entitlementCode"] for e in api("GET", "/api/entitlements", token)["data"]]
            if "ITINERARY_GUIDE" in codes:
                unlocked = True
                break
            time.sleep(0.5)
        check("购买后发放 ITINERARY_GUIDE", unlocked)
        guide = api("GET", f"/api/itinerary/{itinerary_id}/guide", token)["data"]
        check("解锁后可读攻略正文", bool(guide.get("content")), guide.get("content"))

        # 6. 算法 ↔ 购买行为
        deadline = time.time() + 15
        weight = None
        while time.time() < deadline:
            weight = sql(
                f"SELECT COALESCE(MAX(score),0) FROM interaction WHERE user_id="
                f"(SELECT id FROM user WHERE username='{_username}') "
                f"AND poi_id={POI_A} AND type='pay_success';")
            if float(weight or 0) > 0:
                break
            time.sleep(0.5)
        check("支付成功写入 POI 行为加权事件", float(weight or 0) >= 2.0, weight)

        baseline = {**baseline, **sku_stock(4)}
        uid = int(sql(f"SELECT id FROM user WHERE username='{_username}';"))
        cleanup(uid, baseline)
        print("  已清理测试账号与数据，库存已恢复")
    else:
        print("  跳过清理：无数据库连接，测试账号 %s 需手动清理" % _username)

    print("\n结果：通过 %d，失败 %d" % (len(passed), len(failed)))
    if failed:
        print("失败项：", failed)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
