"""算法服务配置：环境变量优先，其次项目根目录 .env。

本机开发读 .env；容器部署由 docker-compose 注入环境变量。
算法服务对数据库只读，不写任何业务表。
"""

from __future__ import annotations

import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def load_env() -> dict:
    env = {}
    env_file = ROOT / ".env"
    if env_file.exists():
        for raw in env_file.read_text(encoding="utf-8").splitlines():
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            env[k.strip()] = v.strip().strip('"').strip("'")
    return env


ENV = load_env()


def get(key: str, default: str = "") -> str:
    """读取配置：非空环境变量 > .env > 默认值。"""
    value = os.environ.get(key)
    if value:
        return value
    value = ENV.get(key)
    if value:
        return value
    return default


def db_conf() -> dict:
    return {
        "host": get("MYSQL_HOST", "127.0.0.1"),
        "port": int(get("MYSQL_PORT", "3306")),
        "user": get("MYSQL_USER", "root"),
        "password": get("MYSQL_PASSWORD"),
        "database": get("MYSQL_DB", "travel_rec"),
        "charset": "utf8mb4",
        "autocommit": True,
    }
