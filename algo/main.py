"""推荐算法服务（FastAPI）。

启动：
    cd algo
    python -m uvicorn main:app --host 127.0.0.1 --port 8000

接口：
    GET  /health        服务与特征缓存状态
    POST /reload        手动刷新 POI 特征缓存
    POST /recall        四路召回 + 加权融合
    POST /plan          行程规划（贪心初始解 / ALNS 优化）

约定：算法服务只读数据库；用户画像与排除列表由 Java 侧传入，服务本身无状态。
"""

from __future__ import annotations

import time
import uuid
from contextlib import asynccontextmanager
from datetime import date
from typing import Literal

from fastapi import FastAPI
from pydantic import BaseModel, Field

from alns import alns_plan
from features import FeatureStore
from geo import haversine_m
from planner import PlanParams
from planner import plan as run_plan
from recall import recall as run_recall
from travel import estimate_leg, pick_mode

store = FeatureStore()
START_TS = time.time()


@asynccontextmanager
async def lifespan(_: FastAPI):
    store.load()
    yield


app = FastAPI(title="travel-rec-algo", version="0.1.0", lifespan=lifespan)


# ----------------------------------------------------------------------
# 请求 / 响应模型
# ----------------------------------------------------------------------
class Profile(BaseModel):
    pace: str = "moderate"
    budget_level: str = "medium"
    companion: str = "solo"
    # 具体金额预算（元/人/天），存在时覆盖 budget_level 的档位映射
    budget_amount: float | None = Field(None, ge=0)


class RecallRequest(BaseModel):
    user_id: int | None = None
    lng: float = Field(..., ge=-180, le=180)
    lat: float = Field(..., ge=-90, le=90)
    limit: int = Field(20, ge=1, le=50)
    interests: dict[str, float] = Field(default_factory=dict)
    profile: Profile = Field(default_factory=Profile)
    exclude_poi_ids: list[int] = Field(default_factory=list, max_length=500)
    max_distance_m: int = Field(20000, ge=500, le=50000)
    weights: dict[str, float] | None = None
    # 前端"现在出发"开关：只排除真实时段已关门的 POI，缺时段的仍保留
    open_now: bool = False
    # 发现页每页住宿上限，0 表示排除住宿
    max_stay: int = Field(1, ge=0, le=10)
    # 一级类别过滤（首页分类 tab）；None 表示不限类别
    category: str | None = Field(None, max_length=64)
    # 探索机制：seed 为 None 时完全确定性（离线评估/复现用）；
    # 线上由 Java 侧每次请求传新 seed，配合 explore_temp 在近似同分候选间随机选择，避免首页固化
    seed: int | None = None
    explore_temp: float = Field(0.08, ge=0.0, le=0.5)
    preferred_tags: list[str] = Field(default_factory=list, max_length=7)
    avoid_tags: list[str] = Field(default_factory=list, max_length=7)
    strict_tag_filter: bool = False


class Candidate(BaseModel):
    poi_id: int
    name: str
    category_l1: str | None
    category_l2: str | None
    adname: str | None
    lng: float
    lat: float
    rating: float | None
    avg_cost: float | None
    cost_estimate: float
    stay_minutes: int
    distance_m: int
    score: float
    routes: dict[str, float]
    open_now: bool
    hours_source: str
    reason: str


class RecallResponse(BaseModel):
    request_id: str
    model_version: str
    latency_ms: int
    candidates: list[Candidate]
    route_stats: dict


class PlanRequest(BaseModel):
    """行程规划入参。

    画像（pace / budget / companion / interests）由 Java 侧装配后传入，
    支持"本次请求临时覆盖"（TD-33）；服务本身不读 user_profile。
    """

    user_id: int | None = None
    # 出发地：默认杭州市中心，用户可在向导页改成酒店/车站
    start_lng: float = Field(120.1536, ge=-180, le=180)
    start_lat: float = Field(30.2875, ge=-90, le=90)
    days: int = Field(..., ge=1, le=15)
    nights: int | None = Field(None, ge=0, le=15)
    pace: Literal["relaxed", "moderate", "packed"] = "moderate"
    budget_level: Literal["low", "medium", "high"] = "medium"
    budget_amount: float | None = Field(None, ge=0)   # 总预算
    daily_budget: float | None = Field(None, ge=0)    # 日预算，优先级最高
    interests: dict[str, float] = Field(default_factory=dict)
    companion: Literal["solo", "couple", "family", "friends"] = "solo"
    preferred_tags: list[str] = Field(default_factory=list, max_length=7)
    avoid_tags: list[str] = Field(default_factory=list, max_length=7)
    strict_tag_filter: bool = False
    start_date: date | None = None
    max_pois: int | None = Field(None, ge=1, le=20)
    lodging_preference: Literal["reuse", "cheap", "auto"] = "auto"
    must_visit_ids: list[int] = Field(default_factory=list, max_length=30)
    # 按天指定的必去点：下标 0 = 第 1 天，每天最多 3 个
    must_visit_by_day: list[list[int]] = Field(default_factory=list, max_length=15)
    # 按晚指定的酒店：下标 0 = 第 1 晚，null 表示该晚自动选择
    lodging_poi_ids: list[int | None] = Field(default_factory=list, max_length=15)
    lodging_poi_id: int | None = None
    lodging_pool: int = Field(16, ge=4, le=40)
    seed: int = 42
    use_alns: bool = True
    iterations: int = Field(400, ge=0, le=2000)


class PlanResponse(BaseModel):
    request_id: str
    model_version: str
    latency_ms: int
    days: list[dict]
    summary: dict
    params: dict
    alns: dict | None = None


class LegQuery(BaseModel):
    from_lng: float = Field(..., ge=-180, le=180)
    from_lat: float = Field(..., ge=-90, le=90)
    to_lng: float = Field(..., ge=-180, le=180)
    to_lat: float = Field(..., ge=-90, le=90)


class LegsRequest(BaseModel):
    legs: list[LegQuery] = Field(..., min_length=1, max_length=200)


class LegResult(BaseModel):
    distance_m: int
    minutes: int
    cost: float
    mode: str


class LegsResponse(BaseModel):
    legs: list[LegResult]


# ----------------------------------------------------------------------
# 接口
# ----------------------------------------------------------------------
@app.get("/health")
def health() -> dict:
    return {
        "status": "ok" if store.ready() else "loading",
        "uptime_sec": int(time.time() - START_TS),
        **store.stats(),
    }


@app.post("/reload")
def reload_features() -> dict:
    store.load()
    return store.stats()


@app.post("/recall", response_model=RecallResponse)
def recall(req: RecallRequest) -> RecallResponse:
    t0 = time.perf_counter()
    result = run_recall(
        store,
        lng=req.lng,
        lat=req.lat,
        limit=req.limit,
        interests=req.interests,
        profile=req.profile.model_dump(),
        exclude_poi_ids=req.exclude_poi_ids,
        max_distance_m=req.max_distance_m,
        weights=req.weights,
        open_now_filter=req.open_now,
        max_stay=req.max_stay,
        category=req.category,
        seed=req.seed,
        explore_temp=req.explore_temp,
        preferred_tags=req.preferred_tags,
        avoid_tags=req.avoid_tags,
        strict_tag_filter=req.strict_tag_filter,
    )
    return RecallResponse(
        request_id=f"rec_{uuid.uuid4().hex[:16]}",
        model_version=store.version,
        latency_ms=int((time.perf_counter() - t0) * 1000),
        candidates=result["candidates"],
        route_stats=result["route_stats"],
    )


@app.post("/plan", response_model=PlanResponse)
def plan_itinerary(req: PlanRequest) -> PlanResponse:
    t0 = time.perf_counter()
    params = PlanParams(
        start_lng=req.start_lng,
        start_lat=req.start_lat,
        days=req.days,
        nights=req.nights,
        pace=req.pace,
        budget_level=req.budget_level,
        budget_amount=req.budget_amount,
        daily_budget=req.daily_budget,
        interests=req.interests,
        companion=req.companion,
        preferred_tags=req.preferred_tags,
        avoid_tags=req.avoid_tags,
        strict_tag_filter=req.strict_tag_filter,
        start_date=req.start_date,
        max_pois=req.max_pois,
        lodging_preference=req.lodging_preference,
        must_visit_ids=req.must_visit_ids,
        must_visit_by_day=req.must_visit_by_day,
        lodging_poi_ids=req.lodging_poi_ids,
        lodging_poi_id=req.lodging_poi_id,
        lodging_pool=req.lodging_pool,
        seed=req.seed,
    )
    if req.use_alns:
        out = alns_plan(store, params, iterations=req.iterations, seed=req.seed)
        version = "plan-alns-v1"
    else:
        out = run_plan(store, params)
        version = "plan-greedy-v1"
    return PlanResponse(
        request_id=f"plan_{uuid.uuid4().hex[:16]}",
        model_version=version,
        latency_ms=int((time.perf_counter() - t0) * 1000),
        days=out.get("days", []),
        summary=out.get("summary", {}),
        params=out.get("params", {}),
        alns=out.get("alns"),
    )


@app.post("/legs", response_model=LegsResponse)
def estimate_legs(req: LegsRequest) -> LegsResponse:
    """批量估算相邻两点的交通时间与费用（行程内替换后重算当天路线用）。

    与规划器共用 travel.estimate_leg 的先验参数，保证编辑前后口径一致。
    """
    legs: list[LegResult] = []
    for leg in req.legs:
        straight = float(haversine_m(leg.from_lng, leg.from_lat, leg.to_lng, leg.to_lat))
        estimate = estimate_leg(leg.from_lng, leg.from_lat, leg.to_lng, leg.to_lat,
                                pick_mode(straight))
        legs.append(LegResult(**estimate.as_dict()))
    return LegsResponse(legs=legs)
