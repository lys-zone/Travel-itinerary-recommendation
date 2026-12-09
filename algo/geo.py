"""球面距离计算，recall 与 travel 共用，避免两套口径。

输入兼容标量与 numpy 数组：recall 传入整列坐标（向量化），
travel 传入单点坐标（返回 0 维数组，float() 后即为米）。
"""

from __future__ import annotations

import numpy as np

EARTH_RADIUS_M = 6371000.0


def haversine_m(lng1: float, lat1: float, lng2, lat2):
    dlon = np.radians(np.asarray(lng2) - lng1)
    dlat = np.radians(np.asarray(lat2) - lat1)
    a = np.sin(dlat / 2) ** 2 + np.cos(np.radians(lat1)) * np.cos(np.radians(np.asarray(lat2))) * np.sin(dlon / 2) ** 2
    return 2 * EARTH_RADIUS_M * np.arcsin(np.sqrt(np.clip(a, 0, 1)))
