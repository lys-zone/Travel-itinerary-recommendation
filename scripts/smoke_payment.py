# -*- coding: utf-8 -*-
"""支付链路冒烟：注册 → 商品 → 下单 → Mock 支付 → 履约 → 退款 → 权益。

用法：
    python scripts/smoke_payment.py
    TRAVEL_API_BASE=http://127.0.0.1:20001 python scripts/smoke_payment.py

脚本只依赖 API，不直接连数据库；测试账号与订单会保留，便于排查。
退出码 0 表示全部通过。
"""
import os
import random
import sys
import time
import uuid

import requests

BASE = os.environ.get("TRAVEL_API_BASE", "http://127.0.0.1:20001").rstrip("/")
PASSWORD = "test123456"

passed = []
failed = []


def check(name, cond, detail=""):
    if cond:
        passed.append(name)
        print("  PASS", name)
    else:
        failed.append(name)
        print("  FAIL", name, detail)


def api(method, path, token=None, body=None, expected=200):
    headers = {"Authorization": "Bearer " + token} if token else {}
    response = requests.request(method, BASE + path, json=body, headers=headers, timeout=20)
    if response.status_code != expected:
        raise AssertionError(f"{method} {path} -> {response.status_code}: {response.text}")
    return response.json()


def register():
    username = "smokepay" + str(random.randint(100000, 999999))
    data = api("POST", "/api/auth/register", body={
        "username": username, "password": PASSWORD, "nickname": username})["data"]
    return username, data["token"], data["user"]["id"]


def wait_status(token, order_no, statuses, timeout=20):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        last = api("GET", f"/api/orders/{order_no}", token)["data"]
        if last["status"] in statuses:
            return last
        time.sleep(0.5)
    raise AssertionError(f"订单 {order_no} 未到达 {statuses}，最后状态 {last['status']}")


def buy_and_pay(token, sku_id, quantity, tag):
    client_token = "smoke-" + tag + "-" + uuid.uuid4().hex[:10]
    order = api("POST", "/api/orders", token, {
        "skuId": sku_id, "quantity": quantity, "clientToken": client_token})["data"]
    payment = api("POST", f"/api/orders/{order['orderNo']}/pay", token)["data"]
    api("POST", f"/api/payments/mock/{payment['paymentNo']}/success", token)
    wait_status(token, order["orderNo"], {"COMPLETED"})
    return order, payment, client_token


def main():
    print("支付链路冒烟：", BASE)
    _username, token, user_id = register()
    check("注册并获取 token", bool(token))

    products = api("GET", "/api/products?page=1&size=50")["data"]["list"]
    check("商品列表至少 4 个", len(products) >= 4, len(products))
    ticket_product = next((p for p in products if p["type"] == "TICKET"), None)
    unlock_product = next((p for p in products if p["type"] == "UNLOCK"), None)
    check("存在门票与虚拟权益商品", ticket_product is not None and unlock_product is not None)

    detail = api("GET", f"/api/products/{ticket_product['id']}")["data"]
    sku = next((s for s in detail["skus"] if s["status"] == 1 and s["stock"] > 0), None)
    check("商品详情有可售规格", sku is not None)
    sku_stock_before = sku["stock"]

    # 下单幂等：同一 clientToken 返回同一订单
    client_token = "smoke-idem-" + uuid.uuid4().hex[:10]
    first = api("POST", "/api/orders", token, {
        "skuId": sku["id"], "quantity": 1, "clientToken": client_token})["data"]
    second = api("POST", "/api/orders", token, {
        "skuId": sku["id"], "quantity": 1, "clientToken": client_token})["data"]
    check("同一 clientToken 订单幂等", first["orderNo"] == second["orderNo"],
          (first["orderNo"], second["orderNo"]))
    check("订单金额由服务端计算", first["payAmountCent"] == sku["priceCent"], first["payAmountCent"])

    payment = api("POST", f"/api/orders/{first['orderNo']}/pay", token)["data"]
    check("默认 Mock 渠道", payment["channel"] == "MOCK", payment["channel"])
    api("POST", f"/api/payments/mock/{payment['paymentNo']}/success", token)
    order = wait_status(token, first["orderNo"], {"COMPLETED"})
    check("支付后订单 COMPLETED", order["status"] == "COMPLETED", order["status"])

    tickets = [t for t in api("GET", "/api/tickets", token)["data"]
               if t["orderNo"] == first["orderNo"]]
    check("门票生成核销码", len(tickets) == 1 and tickets[0]["status"] == "UNUSED", tickets)

    notifications = api("GET", "/api/community/notifications?page=1&size=20", token)["data"]["list"]
    check("支付成功通知已写入",
          any(n["type"] == "PAYMENT" for n in notifications),
          [n["type"] for n in notifications])

    refund = api("POST", f"/api/orders/{first['orderNo']}/refund", token, {"reason": "冒烟测试"})["data"]
    check("退款成功", refund["status"] == "SUCCESS", refund)
    refunded_order = api("GET", f"/api/orders/{first['orderNo']}", token)["data"]
    check("退款后订单 REFUNDED", refunded_order["status"] == "REFUNDED", refunded_order["status"])
    refunded_tickets = [t for t in api("GET", "/api/tickets?status=REFUNDED", token)["data"]
                        if t["orderNo"] == first["orderNo"]]
    check("退款后核销码作废", len(refunded_tickets) == 1, refunded_tickets)
    detail_after = api("GET", f"/api/products/{ticket_product['id']}")["data"]
    sku_after = next(s for s in detail_after["skus"] if s["id"] == sku["id"])
    check("退款回补库存", sku_after["stock"] == sku_stock_before,
          (sku_stock_before, sku_after["stock"]))
    duplicate = api("POST", f"/api/orders/{first['orderNo']}/refund", token, {}, expected=409)
    check("重复退款被拒", duplicate["code"] == 16111, duplicate)

    unlock_sku = next((s for s in api("GET", f"/api/products/{unlock_product['id']}")["data"]["skus"]
                       if s["status"] == 1), None)
    buy_and_pay(token, unlock_sku["id"], 1, "unlock")
    entitlements = api("GET", "/api/entitlements", token)["data"]
    check("虚拟权益自动开通", any(e["entitlementCode"] == "ITINERARY_GUIDE" for e in entitlements), entitlements)

    print("\n结果：通过 %d，失败 %d" % (len(passed), len(failed)))
    if failed:
        print("失败项：", failed)
        return 1
    print("测试账号：%s（user_id=%d）" % (_username, user_id))
    return 0


if __name__ == "__main__":
    sys.exit(main())
