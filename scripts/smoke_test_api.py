"""接口冒烟测试（S3 + S3.5 + 第三版）

覆盖 POI 检索、推荐、用户体系、行程、埋点，以及第三版社区：
发帖、多图上传、帖子搜索（ES）、评论与回复、点赞幂等、权限错误码。

用法（服务启动后）：
    python scripts/smoke_test_api.py
    SMOKE_BASE=http://localhost:20001 python scripts/smoke_test_api.py
"""

from __future__ import annotations

import json
import os
import sys
import time
import uuid
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

# 默认本机 8080；容器部署可设 SMOKE_BASE=http://localhost:18080 验收
BASE = os.environ.get("SMOKE_BASE", "http://localhost:8080")


def _request(method: str, path: str, params: dict | None = None,
             body: dict | None = None, token: str | None = None) -> tuple[int, dict]:
    url = f"{BASE}{path}"
    if params:
        # doseq=True 才能把列表展开成 exclude=1&exclude=2，匹配 Spring 的 List 绑定
        url += "?" + urlencode(params, doseq=True)
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = Request(url, data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=15) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except HTTPError as exc:
        return exc.code, json.loads(exc.read().decode("utf-8"))


def get(path: str, params: dict | None = None) -> dict:
    return _request("GET", path, params=params)[1]


def ok(label: str, detail: str) -> None:
    print(f"[OK] {label:<28} {detail}")


def test_poi() -> int:
    health = get("/actuator/health")
    assert health.get("status") == "UP", health
    ok("健康检查", health["status"])

    districts = get("/api/city/districts")["data"]
    ok("区县列表", f"{len(districts)} 个，最大 {districts[0]['name']} {districts[0]['poiCount']} 条")

    result = get("/api/poi/search", {"keyword": "西湖", "size": 3})["data"]
    names = "、".join(item["name"] for item in result["list"])
    ok("关键词搜索", f"命中 {result['total']} 条，首屏：{names}")

    result = get(
        "/api/poi/search",
        {"category": "风景名胜", "lng": 120.1500, "lat": 30.2500,
         "radius": 3000, "sort": "distance", "size": 3},
    )["data"]
    first = result["list"][0]
    covers = [row.get("coverUrl") for row in result["list"] if row.get("coverUrl")]
    assert covers and all(c.startswith("https://") for c in covers), covers[:2]
    ok("空间排序搜索", f"{first['name']}，距离 {first['distance']} 米，"
                       f"封面 {len(covers)}/{len(result['list'])} 条")

    poi_id = first["id"]
    detail = get(f"/api/poi/{poi_id}")["data"]
    assert all(p["url"].startswith("https://") for p in detail["photos"]), detail["photos"][:1]
    ok("POI 详情", f"{detail['poi']['name']}，标签 {len(detail['tags'])} 个，"
                   f"图片 {len(detail['photos'])} 张（已升 https），营业时间 {len(detail['hours'])} 条")

    nearby = get(f"/api/poi/{poi_id}/nearby", {"radius": 1500, "limit": 5})["data"]
    ok("周边推荐", f"{len(nearby)} 条，最近 {nearby[0]['name']} {nearby[0]['distance']} 米")

    cats = get("/api/poi/categories")["data"]
    ok("类别统计", "、".join(f"{c['name']}{c['count']}" for c in cats))

    hot = get("/api/rec/home", {"lng": 120.1500, "lat": 30.2500, "limit": 10})["data"]
    suffix = "（算法服务不可用，已降级）" if hot["degraded"] else f"（模型 {hot['modelVersion']}）"
    stay = [item for item in hot["items"] if item["categoryL1"] == "住宿服务"]
    assert len(stay) <= 1, f"住宿应最多 1 条，实际 {len(stay)}"
    rec_covers = [item["coverUrl"] for item in hot["items"] if item.get("coverUrl")]
    assert rec_covers and all(c.startswith("https://") for c in rec_covers), rec_covers[:2]
    ok("首页推荐（游客）", f"{len(hot['items'])} 条{suffix}，住宿 {len(stay)} 条，"
                          f"封面 {len(rec_covers)}/{len(hot['items'])} 条")

    opened = get("/api/rec/home",
                 {"lng": 120.1500, "lat": 30.2500, "limit": 10, "openNow": "true"})["data"]
    assert all(not (item["hoursSource"] == "real" and item["openNow"] is False)
               for item in opened["items"]), "openNow=true 时不应出现真实时段已关门的 POI"
    ok("现在出发（openNow）", f"{len(opened['items'])} 条，"
                              f"真实时段 {sum(1 for i in opened['items'] if i['hoursSource'] == 'real')} 条")
    shown_ids = [item["id"] for item in hot["items"]]
    rotated = get("/api/rec/home", {"lng": 120.1500, "lat": 30.2500, "limit": 10,
                                    "exclude": shown_ids})["data"]
    rotated_ids = {item["id"] for item in rotated["items"]}
    assert not (rotated_ids & set(shown_ids)), f"换一批不应重复：{rotated_ids & set(shown_ids)}"
    ok("换一批（排除已展示）", f"排除 {len(shown_ids)} 条，新返回 {len(rotated_ids)} 条，无重复")
    return poi_id


def test_user(poi_id: int) -> None:
    # 未登录访问受保护接口应返回 HTTP 401 + 业务码 11001
    status, resp = _request("GET", "/api/user/profile")
    assert status == 401 and resp["code"] == 11001, f"期望 401/11001，实际 {status}/{resp.get('code')}"
    ok("未登录拦截", f"GET /api/user/profile -> {status} / code {resp['code']}")

    username = f"smoke_{int(time.time())}"
    status, resp = _request("POST", "/api/auth/register",
                            body={"username": username, "password": "test123456",
                                  "nickname": "冒烟测试"})
    assert status == 200 and resp["code"] == 0, resp
    token = resp["data"]["token"]
    ok("注册", f"{username}，token 长度 {len(token)}")

    status, resp = _request("POST", "/api/auth/login",
                            body={"username": username, "password": "test123456"})
    assert resp["code"] == 0, resp
    token = resp["data"]["token"]
    ok("登录", f"用户 {resp['data']['user']['nickname']}")

    status, resp = _request("PUT", "/api/user/interest", token=token, body={
        "pace": "relaxed", "budgetLevel": "medium", "companion": "couple",
        "preferredDays": 3, "categories": ["风景名胜", "餐饮服务"],
    })
    assert resp["code"] == 0, resp
    profile = resp["data"]
    ok("兴趣问卷", f"{profile['pace']}/{profile['budgetLevel']}/{profile['companion']}，"
                   f"{profile['preferredDays']} 天，类别：{'、'.join(profile['categories'])}")

    # 未登录访问用户态接口必须 401，防止被 /api/poi/** 放行规则误放
    status, resp = _request("GET", f"/api/poi/{poi_id}/state")
    assert status == 401 and resp["code"] == 11001, f"{status}/{resp}"
    ok("用户态接口鉴权", f"未登录 -> {status} / code {resp['code']}")

    status, resp = _request("GET", f"/api/poi/{poi_id}/state", token=token)
    assert resp["code"] == 0, resp
    assert resp["data"]["favorited"] is False and resp["data"]["myScore"] is None, resp["data"]
    ok("POI 用户态（收藏前）", "favorited=false / myScore=null")

    status, resp = _request("POST", f"/api/user/favorites/{poi_id}", token=token)
    assert resp["code"] == 0, resp
    fav_page = get_with_token("/api/user/favorites", token)
    favorites = fav_page["list"]
    assert fav_page["total"] == 1 and fav_page["page"] == 1, fav_page
    ok("收藏", f"新增 {resp['data']}，共 {fav_page['total']} 条，首条：{favorites[0]['name']}")

    # 收藏列表必须与检索/推荐一致地返回封面，且已升 https（个人中心卡片复用）
    assert "coverUrl" in favorites[0], favorites[0]
    assert favorites[0]["coverUrl"].startswith("https://"), favorites[0]
    ok("收藏封面", f"{favorites[0]['coverUrl'][:56]}…（https）")

    status, resp = _request("GET", "/api/rec/home", token=token,
                            params={"lng": 120.1500, "lat": 30.2500, "limit": 5})
    assert resp["code"] == 0, resp
    rec = resp["data"]
    assert rec["requestId"], rec
    # 算法侧 stay_minutes 必须透传到前端（TD-40）
    assert all(item.get("stayMinutes") is not None for item in rec["items"]), rec["items"][:1]
    reasons = "、".join(item["reason"] for item in rec["items"][:3])
    ok("首页推荐（登录）", f"{len(rec['items'])} 条，请求 {rec['requestId']}，理由：{reasons}")

    status, resp = _request("POST", f"/api/user/ratings/{poi_id}", params={"score": 5}, token=token)
    assert resp["code"] == 0, resp
    rating_page = get_with_token("/api/user/ratings", token)
    ratings = rating_page["list"]
    ok("评分", f"{ratings[0]['name']} {ratings[0]['score']} 分，共 {rating_page['total']} 条")

    status, resp = _request("GET", f"/api/poi/{poi_id}/state", token=token)
    assert resp["code"] == 0, resp
    assert resp["data"]["favorited"] is True and resp["data"]["myScore"] == 5, resp["data"]
    ok("POI 用户态（收藏/评分后）", "favorited=true / myScore=5")

    # 分页参数边界：每页最多 100 条
    status, resp = _request("GET", "/api/user/favorites", params={"size": 101}, token=token)
    assert status == 400 and resp["code"] == 10001, f"{status}/{resp}"
    ok("分页边界", f"size=101 -> {status} / code {resp['code']}")

    # 错误码分层：HTTP 400 + 业务码 10001（参数校验）
    status, resp = _request("POST", f"/api/user/ratings/{poi_id}", params={"score": 6}, token=token)
    assert status == 400 and resp["code"] == 10001, resp
    ok("错误码分层", f"HTTP {status} / code {resp['code']} / {resp['message']}")

    status, resp = _request("POST", "/api/behavior/event", token=token, body={
        "poiId": poi_id, "type": "click", "requestId": "smoke-test",
        "context": {"page": "smoke"},
    })
    assert resp["code"] == 0, resp
    ok("行为埋点", "click 事件已写入")

    # 批量埋点：一屏曝光合成一次请求；上限 50 条、元素类型仍逐条校验
    status, resp = _request("POST", "/api/behavior/events", token=token, body=[
        {"poiId": poi_id, "type": "impression", "requestId": "rec_smoke",
         "context": {"scene": "home", "page": 1, "position": 1}},
        {"poiId": poi_id, "type": "detail", "context": {"scene": "detail"}},
    ])
    assert status == 200 and resp["code"] == 0, (status, resp)
    status, resp = _request("POST", "/api/behavior/events", token=token,
                            body=[{"poiId": poi_id, "type": "impression"} for _ in range(51)])
    assert status == 400 and resp["code"] == 10001, (status, resp)
    status, resp = _request("POST", "/api/behavior/events", token=token,
                            body=[{"poiId": poi_id, "type": "unknown"}])
    assert status == 400 and resp["code"] == 10001, (status, resp)
    ok("批量埋点", "impression+detail 200；51 条 / 非法类型 -> 400")

    # 批量取消收藏：只删自己的记录，重复 id 去重、不存在的 id 忽略
    others = get("/api/poi/search", {"keyword": "西湖", "size": 5})["data"]["list"]
    other_id = next(item["id"] for item in others if item["id"] != poi_id)
    status, resp = _request("POST", f"/api/user/favorites/{other_id}", token=token)
    assert resp["data"] is True, resp
    status, resp = _request("POST", "/api/user/favorites/batch-remove",
                            body={"poiIds": [other_id, other_id, 999999999]}, token=token)
    assert status == 200 and resp["data"] == 1, (status, resp)
    fav_page = get_with_token("/api/user/favorites", token)
    assert fav_page["total"] == 1, fav_page
    ok("批量取消收藏", "重复/不存在 id 忽略，实际删 1 条，保留其余")

    status, resp = _request("POST", "/api/user/favorites/batch-remove",
                            body={"poiIds": []}, token=token)
    assert status == 400 and resp["code"] == 10001, (status, resp)
    status, resp = _request("POST", "/api/user/favorites/batch-remove",
                            body={"poiIds": list(range(1, 102))}, token=token)
    assert status == 400 and resp["code"] == 10001, (status, resp)
    ok("批量取消边界", "空数组 / 101 条 -> 400 / 10001")

    # 收藏筛选：关键词 LIKE（% 需转义为普通字符）与一级类别
    status, resp = _request("GET", "/api/user/favorites",
                            params={"keyword": "白堤"}, token=token)
    assert resp["data"]["total"] == 1, resp
    status, resp = _request("GET", "/api/user/favorites",
                            params={"keyword": "%"}, token=token)
    assert resp["data"]["total"] == 0, resp
    status, resp = _request("GET", "/api/user/favorites",
                            params={"keyword": "完全不存在的关键词"}, token=token)
    assert resp["data"]["total"] == 0 and resp["data"]["list"] == [], resp
    status, resp = _request("GET", "/api/user/favorites",
                            params={"category": "风景名胜"}, token=token)
    assert resp["data"]["total"] == 1, resp
    status, resp = _request("GET", "/api/user/favorites",
                            params={"keyword": "x" * 51}, token=token)
    assert status == 400 and resp["code"] == 10001, (status, resp)
    ok("收藏筛选", "关键词命中 1 条，% 已转义，类别命中 1 条，超长关键词 400")

    status, resp = _request("DELETE", f"/api/user/favorites/{poi_id}", token=token)
    assert resp["code"] == 0, resp
    ok("取消收藏", f"删除 {resp['data']} 条")

    status, resp = _request("POST", "/api/auth/logout", token=token)
    assert resp["code"] == 0, resp
    status, _ = _request("GET", "/api/auth/me", token=token)
    assert status == 401, f"退出后 token 应失效，实际 {status}"
    ok("退出登录", "旧 token 已失效（Redis 登录态删除）")


def get_with_token(path: str, token: str) -> list:
    status, resp = _request("GET", path, token=token)
    assert resp["code"] == 0, resp
    return resp["data"]


def _upload_images(files: list[tuple[str, bytes]], token: str) -> list[str]:
    """最小 multipart 上传，避免引入 requests 依赖。files = [(filename, bytes)]"""
    boundary = "----smoke" + uuid.uuid4().hex
    chunks: list[bytes] = []
    for filename, content in files:
        chunks.append(
            f"--{boundary}\r\n"
            f'Content-Disposition: form-data; name="files"; filename="{filename}"\r\n'
            "Content-Type: image/jpeg\r\n\r\n".encode("utf-8") + content + b"\r\n"
        )
    chunks.append(f"--{boundary}--\r\n".encode("utf-8"))
    req = Request(
        f"{BASE}/api/community/images",
        data=b"".join(chunks),
        method="POST",
        headers={
            "Content-Type": f"multipart/form-data; boundary={boundary}",
            "Authorization": f"Bearer {token}",
        },
    )
    with urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))["data"]


def _register(label: str) -> tuple[str, int]:
    username = f"smoke_{label}_{int(time.time())}"
    status, resp = _request("POST", "/api/auth/register",
                            body={"username": username, "password": "test123456",
                                  "nickname": f"冒烟{label}"})
    assert status == 200 and resp["code"] == 0, resp
    return resp["data"]["token"], resp["data"]["user"]["id"]


def _wait_search_total(keyword: str, expected: int, timeout: float = 4.0) -> int:
    """索引同步是异步的，轮询等待最终一致"""
    deadline = time.time() + timeout
    total = -1
    while time.time() < deadline:
        total = get("/api/community/posts", {"keyword": keyword, "size": 1})["data"]["total"]
        if total == expected:
            return total
        time.sleep(0.3)
    return total


def test_community(poi_id: int) -> None:
    token_a, _ = _register("ca")
    token_b, _ = _register("cb")

    jpeg = b"\xff\xd8\xff\xe0smoke-image\xff\xd9"
    urls = _upload_images([("a.jpg", jpeg), ("b.jpg", jpeg)], token_a)
    assert len(urls) == 2 and all(u.startswith("/uploads/") for u in urls), urls
    ok("社区多图上传", f"{len(urls)} 张 -> {urls[0]}")

    title = f"smoke post {int(time.time())}"
    status, resp = _request("POST", "/api/community/posts", token=token_a, body={
        "title": title, "content": "smoke body", "imageUrls": urls, "poiIds": [poi_id],
    })
    assert status == 200 and resp["code"] == 0, resp
    post_id = resp["data"]
    ok("社区发帖", f"postId={post_id}，关联 POI {poi_id}")

    total = _wait_search_total(title, 1)
    assert total == 1, f"ES 帖子搜索未命中：total={total}"
    ok("帖子搜索（ES）", f"关键词命中 {total} 条")

    detail = get(f"/api/community/posts/{post_id}")["data"]
    assert [u for u in detail["imageUrls"]] == urls, detail["imageUrls"]
    assert detail["pois"][0]["id"] == poi_id, detail["pois"]
    ok("社区详情", f"图片 {len(detail['imageUrls'])} 张，POI {detail['pois'][0]['name']}")

    status, resp = _request("POST", f"/api/community/posts/{post_id}/like")
    assert status == 401 and resp["code"] == 11001, (status, resp)
    ok("点赞鉴权", f"未登录 -> {status} / {resp['code']}")

    status, resp = _request("POST", f"/api/community/posts/{post_id}/comments",
                            token=token_b, body={"content": "smoke comment"})
    comment_id = resp["data"]
    status, resp = _request("POST", f"/api/community/posts/{post_id}/comments",
                            token=token_a, body={"content": "smoke reply", "parentId": comment_id})
    assert resp["code"] == 0, resp
    page = get(f"/api/community/posts/{post_id}/comments", {"page": 1, "size": 10})["data"]
    assert page["total"] == 1 and len(page["list"][0]["replies"]) == 1, page
    ok("社区评论", "一级 1 条，回复 1 条")

    _request("POST", f"/api/community/posts/{post_id}/like", token=token_b)
    _, resp = _request("POST", f"/api/community/posts/{post_id}/like", token=token_b)
    assert resp["data"]["likeCount"] == 1, resp
    _, resp = _request("DELETE", f"/api/community/posts/{post_id}/like", token=token_b)
    assert resp["data"]["likeCount"] == 0, resp
    ok("点赞幂等", "连续点赞计数 1，取消后 0")

    status, resp = _request("PUT", f"/api/community/posts/{post_id}", token=token_b,
                            body={"title": "hijack", "content": "x", "imageUrls": [], "poiIds": []})
    assert status == 403 and resp["code"] == 14103, (status, resp)
    ok("帖子权限", f"非作者编辑 -> {status} / {resp['code']}")

    status, resp = _request("POST", f"/api/poi/{poi_id}/comments",
                            token=token_b, body={"content": "smoke poi comment"})
    poi_comment_id = resp["data"]
    status, resp = _request("DELETE", f"/api/comments/{poi_comment_id}", token=token_a)
    assert status == 403 and resp["code"] == 14104, (status, resp)
    ok("评论权限", f"非作者删除 -> {status} / {resp['code']}")
    _request("DELETE", f"/api/comments/{poi_comment_id}", token=token_b)

    _request("DELETE", f"/api/community/posts/{post_id}", token=token_a)
    status, resp = _request("GET", f"/api/community/posts/{post_id}")
    assert status == 404 and resp["code"] == 14101, (status, resp)
    assert _wait_search_total(title, 0) == 0, "软删除后搜索仍能命中"
    ok("软删除", "详情 404 / 14101，搜索已移除")


def main() -> None:
    try:
        poi_id = test_poi()
    except Exception as exc:  # noqa: BLE001
        sys.exit(f"服务未启动或 POI 接口异常：{exc}")
    try:
        test_user(poi_id)
    except AssertionError as exc:
        sys.exit(f"用户体系接口断言失败：{exc}")
    try:
        test_community(poi_id)
    except AssertionError as exc:
        sys.exit(f"社区接口断言失败：{exc}")
    print("\n全部冒烟用例通过")


if __name__ == "__main__":
    main()
