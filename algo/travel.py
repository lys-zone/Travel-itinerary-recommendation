"""POI 间交通时间与费用估算（TD-35）。

第一阶段：球面距离 × 绕路系数 ÷ 平均速度 + 固定附加耗时，费用按计价规则估算。
第二阶段：接高德路径矩阵后只替换取数来源（travel_matrix 表 + Redis 版本化缓存，TD-13），
          leg() 的入参与返回值保持不变，调用方（TOP-TW 规划器）无需改动。

参数是杭州城区的经验值，不是导航精确值，论文中作为"先验交通模型"说明；
接真实矩阵后需用实测数据回归校准绕路系数与平均速度。
"""

from __future__ import annotations

import math
from dataclasses import dataclass

from geo import haversine_m

# 出行方式参数
#   detour    绕路系数：球面直线距离 → 实际路网距离
#   speed     平均速度（km/h，已含拥堵与红绿灯）
#   fixed_min 固定附加耗时（分钟）：打车等车、公交候车
#   base_fare 起步价（元）/ base_km 起步里程（km）/ per_km 超出部分单价（元/km）
MODE_PARAMS = {
    "walk": {
        "detour": 1.20, "speed": 4.5, "fixed_min": 0,
        "base_fare": 0.0, "base_km": 0.0, "per_km": 0.0,
    },
    "driving": {
        "detour": 1.40, "speed": 22.0, "fixed_min": 6,
        "base_fare": 11.0, "base_km": 3.0, "per_km": 2.5,
    },
    "transit": {
        "detour": 1.30, "speed": 16.0, "fixed_min": 10,
        "base_fare": 3.0, "base_km": 0.0, "per_km": 0.0,
    },
}
MODE_LABEL = {"walk": "步行", "driving": "打车", "transit": "公交地铁"}
DEFAULT_MODE = "driving"
# 步行容忍上限：超过即默认打车；不随 pace 变化，节奏只影响一天排几个点
WALK_MAX_M = 1200.0
# 小于该距离视为同一地点（商圈内相邻 POI），不计交通时间与费用
SAME_SPOT_M = 50.0
# 可靠区间：参数按城区通勤标定，超过该直线距离（约 30km）误差快速放大，
# 只保证不崩溃、不出现负值；接高德路径矩阵后该限制自然解除（TD-13）
RELIABLE_MAX_M = 30000.0


@dataclass(frozen=True)
class Leg:
    """一段行程（A → B）。distance_m 为路网距离，不是球面直线距离。"""

    distance_m: int
    minutes: int
    cost: float
    mode: str

    def as_dict(self) -> dict:
        return {
            "distance_m": self.distance_m,
            "minutes": self.minutes,
            "cost": self.cost,
            "mode": self.mode,
        }


def pick_mode(distance_m: float) -> str:
    """按直线距离选默认出行方式：近走远打车。公交地铁需站点信息，暂不自动选。"""
    return "walk" if distance_m <= WALK_MAX_M else DEFAULT_MODE


def estimate_leg(lng1: float, lat1: float, lng2: float, lat2: float,
                 mode: str = DEFAULT_MODE) -> Leg:
    """估算一段交通的耗时与费用。同一地点返回全 0。"""
    if mode not in MODE_PARAMS:
        raise ValueError(f"不支持的出行方式：{mode}")
    p = MODE_PARAMS[mode]
    straight = float(haversine_m(lng1, lat1, lng2, lat2))
    if straight < SAME_SPOT_M:
        return Leg(0, 0, 0.0, mode)

    road_m = straight * p["detour"]
    km = road_m / 1000.0
    minutes = int(math.ceil(km / p["speed"] * 60 + p["fixed_min"]))
    cost = p["base_fare"] + max(0.0, km - p["base_km"]) * p["per_km"]
    return Leg(int(round(road_m)), minutes, round(cost, 1), mode)


class TravelEstimator:
    """带进程内缓存的交通估算器。

    缓存键 (from_id, to_id, mode) 与 travel_matrix 主键一致，后续接表/Redis 时
    可直接复用；有向边、双向需各算一次（与 travel_matrix 设计一致）。
    """

    def __init__(self, mode: str = DEFAULT_MODE) -> None:
        self.mode = mode
        self._cache: dict[tuple[int, int, str], Leg] = {}
        self.hits = 0
        self.misses = 0

    def leg(self, from_id: int, from_lng: float, from_lat: float,
            to_id: int, to_lng: float, to_lat: float, mode: str | None = None) -> Leg:
        m = mode or self.mode
        key = (int(from_id), int(to_id), m)
        cached = self._cache.get(key)
        if cached is not None:
            self.hits += 1
            return cached
        self.misses += 1
        leg = estimate_leg(from_lng, from_lat, to_lng, to_lat, m)
        self._cache[key] = leg
        return leg

    def stats(self) -> dict:
        total = self.hits + self.misses
        return {
            "cached": len(self._cache),
            "hits": self.hits,
            "misses": self.misses,
            "hit_rate": round(self.hits / total, 3) if total else 0.0,
        }
