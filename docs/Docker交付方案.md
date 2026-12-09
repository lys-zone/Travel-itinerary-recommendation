# Docker 容器化交付方案（最终版，待确认）

> 状态：已执行（2026-11-30），5 容器 healthy，接口与行程链路验收通过。
> 目标：别人拿到 GitHub 仓库后，不装 JDK / Maven / MySQL / Redis / Python / Node，只装 Docker，
> 改一次 `.env`、跑一条命令，就能从固定端口打开网页。

---

## 1. 最终用户体验

Windows：

```powershell
git clone https://github.com/<账号>/Travel-itinerary-recommendation.git
cd Travel-itinerary-recommendation
powershell -ExecutionPolicy Bypass -File scripts\init_env.ps1
docker compose up -d --build
# 打开 http://localhost:20080
```

Linux / macOS：

```bash
git clone https://github.com/<账号>/Travel-itinerary-recommendation.git
cd Travel-itinerary-recommendation
sh scripts/init_env.sh
docker compose up -d --build
# 打开 http://localhost:20080
```

`init_env.ps1` / `init_env.sh` 会自动生成 `.env`，并随机填充 `MYSQL_ROOT_PASSWORD`、`REDIS_PASSWORD`、`JWT_SECRET`，用户不需要手写密钥。

数据库不需要手动执行 SQL：MySQL 容器首次启动且数据卷为空时，会自动执行 `deploy/initdb/*.sql.gz`。

---

## 2. 已定决策

| 问题 | 决策 |
| --- | --- |
| SQL 手动跑还是自动跑 | **自动**。挂载到 `/docker-entrypoint-initdb.d`，容器首次启动执行 |
| 是否保留 119 个测试账号 | **全部剔除**。下载者注册即用 |
| mysql / redis 是否映射宿主端口 | **映射到 127.0.0.1**，方便本机排查；不对外网开放 |
| `.sql.gz` 是否提交 Git | **提交**。压缩后约 15–25 MB，低于 GitHub 单文件限制 |
| JWT_SECRET 如何生成 | **由 `scripts/init_env.ps1` / `init_env.sh` 随机生成 48 位**；`.env.example` 中保持空白，不能提交固定密钥 |
| 是否保留单体容器 | 不保留。5 个独立服务 + 自定义网络 |

---

## 3. 服务、网络、端口

| 服务 | 镜像 / 构建 | 宿主端口 | 内部地址 | 持久化 |
| --- | --- | --- | --- | --- |
| `web` | node:22-alpine → nginx:1.27-alpine | `20080:80` | `web:80` | 无 |
| `backend` | maven:3.9-eclipse-temurin-17 → eclipse-temurin:17-jre-alpine | `127.0.0.1:20001:8080` | `backend:8080` | 无 |
| `algo` | python:3.10-slim | `127.0.0.1:20011:8000` | `algo:8000` | 无 |
| `mysql` | mysql:8.0 | `127.0.0.1:20006:3306` | `mysql:3306` | 命名卷 `mysql-data` |
| `redis` | redis:7-alpine | `127.0.0.1:20009:6379` | `redis:6379` | 命名卷 `redis-data` |

- 自定义网络：`travel-net`（bridge）。
- 服务间一律用服务名，不出现 `localhost`。
- 端口全部来自 `.env`，默认值都在 20000–20099。
- 只有 `web` 对局域网/宿主全部网卡开放；其余绑定 `127.0.0.1`。

---

## 4. 数据快照方案

### 4.1 现状

本机 `travel_rec` 主要表体积：

| 表 | 行数 | 大小 |
| --- | --- | --- |
| `checkin` | 3,297,225 | 497.55 MB |
| `poi` | 24,627 | 42.41 MB |
| `poi_photo` | 49,327 | 9.75 MB |
| `poi_tag` | 29,948 | 7.00 MB |
| `poi_hours` | 92,150 | 6.89 MB |
| `rec_log` | 472 | 3.58 MB |
| 其余业务表 | 少量 | < 1 MB |

`checkin` 是离线训练集，运行期不使用；`user*`、`itinerary*`、`interaction`、`rec_log` 是测试数据。

### 4.2 生成两个文件

| 文件 | 内容 | 预计大小 |
| --- | --- | --- |
| `deploy/initdb/01_schema.sql.gz` | 全表建表语句（含 `checkin` 空表结构），无数据 | < 100 KB |
| `deploy/initdb/02_seed.sql.gz` | `poi`、`poi_photo`、`poi_tag`、`poi_hours`、`district_bbox` | 压缩后约 15–25 MB |

生成命令（脚本内使用）：

```text
# schema
mysqldump --host --port --user --password
          --no-data --skip-comments --set-gtid-purged=OFF
          --no-tablespaces --default-character-set=utf8mb4
          --result-file=<temp>\01_schema.sql travel_rec

# seed（只导 POI 相关表，不带建表语句）
mysqldump --host --port --user --password
          --no-create-info --skip-comments --set-gtid-purged=OFF
          --no-tablespaces --default-character-set=utf8mb4
          --result-file=<temp>\02_seed.sql travel_rec
          poi poi_photo poi_tag poi_hours district_bbox
```

然后用 .NET `GZipStream` 压缩为 `.sql.gz`，删除临时 `.sql`。

### 4.3 为什么这样拆分

1. `checkin` 有 500 MB，进镜像会拖垮首次启动，且运行期完全不用。
2. 用户/行程/行为数据是测试数据，交付时不应该带。
3. 拆成 schema + seed 后，后续换数据只需替换 `02_seed.sql.gz`。
4. MySQL 官方入口脚本支持 `.sql.gz`，会自动解压执行，不需要额外工具。

### 4.4 初始化顺序

MySQL 按文件名字母序执行：`01_schema.sql.gz` → `02_seed.sql.gz`。
两个文件都不写 `CREATE DATABASE` / `USE`，数据库名由 `MYSQL_DATABASE` 决定，便于用户改名。

---

## 5. 文件清单

### 5.1 新增

| 文件 | 作用 |
| --- | --- |
| `docker-compose.yml` | 5 服务编排、网络、卷、健康检查 |
| `.dockerignore` | 裁剪构建上下文 |
| `deploy/backend.Dockerfile` | 多阶段构建后端 |
| `deploy/frontend.Dockerfile` | 多阶段构建前端 |
| `deploy/algo.Dockerfile` | 算法服务镜像 |
| `deploy/nginx.conf` | 静态托管 + `/api` 反代 |
| `deploy/maven-settings.xml` | 阿里云 Maven 镜像 |
| `deploy/initdb/01_schema.sql.gz` | 建表脚本 |
| `deploy/initdb/02_seed.sql.gz` | POI 种子数据 |
| `scripts/init_env.ps1` | Windows：生成 `.env` 并随机填密钥 |
| `scripts/init_env.sh` | Linux / macOS：生成 `.env` 并随机填密钥 |
| `scripts/gen_initdb.ps1` | 从本机数据库生成上面两个 `.sql.gz`（仅项目作者使用） |
| `.env.example` | 环境变量模板 |
| `README.md` | 下载者使用说明 |

### 5.2 修改

| 文件 | 改动 |
| --- | --- |
| `.gitignore` | 保留 `deploy/initdb/*.sql`（忽略未压缩临时文件），`.sql.gz` 正常跟踪；补 `.env.*`；去掉重复的 `dump.rdb` |
| `backend/src/main/resources/application.yml` | 去掉 `123456`、`redis`、占位 JWT，改为必填环境变量（TD-14） |
| `docs/待办与技术债.md` | TD-16 改为“进行中（v2）”，追加变更日志 |
| `docs/论文素材库.md` | M-59 按新方案重写 |

### 5.3 已删除，本轮重建

`docker-compose.yml`、`.dockerignore`、三个 Dockerfile、`nginx.conf`、`scripts/deploy.ps1`、`docs/Docker部署.md`、`README.md`。

---

## 6. 关键文件内容草案

### 6.1 `.env.example`

```dotenv
# 宿主端口，全部限制在 20000-20099
WEB_PORT=20080
BACKEND_PORT=20001
ALGO_PORT=20011
MYSQL_PORT=20006
REDIS_PORT=20009

# 由 scripts/init_env.ps1 自动生成；手工创建 .env 时必须填写
MYSQL_ROOT_PASSWORD=
REDIS_PASSWORD=
JWT_SECRET=

# 可选
MYSQL_DATABASE=travel_rec
JWT_EXPIRE_HOURS=168
PUBLIC_SHARE_BASE_URL=http://localhost:20080/share

# 国内拉基础镜像慢时填写，必须带结尾斜杠，例如 docker.m.daocloud.io/
DOCKER_MIRROR=
```

### 6.2 `scripts/init_env.ps1` 与 `scripts/init_env.sh`

两个脚本做同一件事，按操作系统二选一。

共同规则：

1. `.env` 已存在时拒绝覆盖，除非显式传 `-Force`（PowerShell）或 `--force`（sh）。
2. 读取 `.env.example` 原文。
3. 生成：
   - `MYSQL_ROOT_PASSWORD`：24 位随机字母数字
   - `REDIS_PASSWORD`：24 位随机字母数字
   - `JWT_SECRET`：48 位随机字母数字
4. 替换对应三行，写入项目根目录 `.env`。
5. 输出三个值供用户查看。

PowerShell 额外要求：**写入时不带 BOM**（`UTF8Encoding($false)`），否则 Docker Compose 会把第一个键读成 `\uFEFFMYSQL_PORT`。随机源使用 `System.Security.Cryptography.RandomNumberGenerator`，不用 `Get-Random`。

`init_env.sh` 草案：

```sh
#!/usr/bin/env sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
TEMPLATE="$ROOT/.env.example"
TARGET="$ROOT/.env"

if [ -f "$TARGET" ] && [ "${1:-}" != "--force" ]; then
  echo ".env already exists. Use --force to overwrite." >&2
  exit 1
fi

random_secret() {
  LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c "$1"
}

mysql_pwd=$(random_secret 24)
redis_pwd=$(random_secret 24)
jwt_secret=$(random_secret 48)

sed -e "s|^MYSQL_ROOT_PASSWORD=.*|MYSQL_ROOT_PASSWORD=${mysql_pwd}|" \
    -e "s|^REDIS_PASSWORD=.*|REDIS_PASSWORD=${redis_pwd}|" \
    -e "s|^JWT_SECRET=.*|JWT_SECRET=${jwt_secret}|" \
    "$TEMPLATE" > "$TARGET"

chmod 600 "$TARGET"
printf 'JWT_SECRET=%s\n' "$jwt_secret"
```

说明：`sh` 版本先写临时文件再重命名更稳妥，实现时用 `"$TARGET.tmp"` → `mv`，避免中途失败留下半个 `.env`。

### 6.3 `docker-compose.yml` 结构

```yaml
name: travel

services:
  mysql:
    image: ${DOCKER_MIRROR:-}library/mysql:8.0
    container_name: travel-mysql
    restart: unless-stopped
    environment:
      TZ: Asia/Shanghai
      MYSQL_ROOT_PASSWORD: ${MYSQL_ROOT_PASSWORD:?please run scripts/init_env.ps1 first}
      MYSQL_DATABASE: ${MYSQL_DATABASE:-travel_rec}
    command:
      - --character-set-server=utf8mb4
      - --collation-server=utf8mb4_unicode_ci
      - --default-time-zone=+08:00
    ports:
      - "127.0.0.1:${MYSQL_PORT:-20006}:3306"
    volumes:
      - mysql-data:/var/lib/mysql
      - ./deploy/initdb:/docker-entrypoint-initdb.d:ro
    networks: [travel-net]
    healthcheck:
      test: ["CMD-SHELL", "mysqladmin ping -h 127.0.0.1 -uroot -p\"$$MYSQL_ROOT_PASSWORD\" --silent"]
      interval: 5s
      timeout: 5s
      retries: 60
      start_period: 60s

  redis:
    image: ${DOCKER_MIRROR:-}library/redis:7-alpine
    container_name: travel-redis
    restart: unless-stopped
    environment:
      REDIS_PASSWORD: ${REDIS_PASSWORD:?please run scripts/init_env.ps1 first}
    command: ["sh", "-c", "redis-server --requirepass \"$$REDIS_PASSWORD\" --appendonly yes"]
    ports:
      - "127.0.0.1:${REDIS_PORT:-20009}:6379"
    volumes:
      - redis-data:/data
    networks: [travel-net]
    healthcheck:
      test: ["CMD-SHELL", "redis-cli -a \"$$REDIS_PASSWORD\" ping | grep -q PONG"]
      interval: 5s
      timeout: 3s
      retries: 20

  algo:
    build:
      context: .
      dockerfile: deploy/algo.Dockerfile
      args:
        BASE_IMAGE: ${DOCKER_MIRROR:-}library/python:3.10-slim
    container_name: travel-algo
    restart: unless-stopped
    environment:
      TZ: Asia/Shanghai
      MYSQL_HOST: mysql
      MYSQL_PORT: "3306"
      MYSQL_USER: root
      MYSQL_PASSWORD: ${MYSQL_ROOT_PASSWORD}
      MYSQL_DB: ${MYSQL_DATABASE:-travel_rec}
    ports:
      - "127.0.0.1:${ALGO_PORT:-20011}:8000"
    depends_on:
      mysql:
        condition: service_healthy
    networks: [travel-net]
    healthcheck:
      test: ["CMD-SHELL", "python -c \"import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=3)\""]
      interval: 10s
      timeout: 5s
      retries: 12
      start_period: 60s

  backend:
    build:
      context: .
      dockerfile: deploy/backend.Dockerfile
      args:
        MAVEN_IMAGE: ${DOCKER_MIRROR:-}library/maven:3.9-eclipse-temurin-17
        BASE_IMAGE: ${DOCKER_MIRROR:-}library/eclipse-temurin:17-jre-alpine
    container_name: travel-backend
    restart: unless-stopped
    environment:
      TZ: Asia/Shanghai
      MYSQL_HOST: mysql
      MYSQL_PORT: "3306"
      MYSQL_USER: root
      MYSQL_PASSWORD: ${MYSQL_ROOT_PASSWORD}
      MYSQL_DB: ${MYSQL_DATABASE:-travel_rec}
      REDIS_HOST: redis
      REDIS_PORT: "6379"
      REDIS_PASSWORD: ${REDIS_PASSWORD}
      JWT_SECRET: ${JWT_SECRET:?please run scripts/init_env.ps1 first}
      JWT_EXPIRE_HOURS: ${JWT_EXPIRE_HOURS:-168}
      ALGO_BASE_URL: http://algo:8000
      SHARE_BASE_URL: ${PUBLIC_SHARE_BASE_URL:-http://localhost:20080/share}
      JAVA_OPTS: -Xms256m -Xmx512m
    ports:
      - "127.0.0.1:${BACKEND_PORT:-20001}:8080"
    depends_on:
      mysql:
        condition: service_healthy
      redis:
        condition: service_healthy
      algo:
        condition: service_healthy
    networks: [travel-net]
    healthcheck:
      test: ["CMD-SHELL", "wget -qO- http://127.0.0.1:8080/actuator/health | grep -q UP"]
      interval: 10s
      timeout: 5s
      retries: 18
      start_period: 60s

  web:
    build:
      context: .
      dockerfile: deploy/frontend.Dockerfile
      args:
        NODE_IMAGE: ${DOCKER_MIRROR:-}library/node:22-alpine
        NGINX_IMAGE: ${DOCKER_MIRROR:-}library/nginx:1.27-alpine
    container_name: travel-web
    restart: unless-stopped
    ports:
      - "${WEB_PORT:-20080}:80"
    depends_on:
      backend:
        condition: service_healthy
    networks: [travel-net]

networks:
  travel-net:
    driver: bridge

volumes:
  mysql-data:
  redis-data:
```

### 6.4 `deploy/backend.Dockerfile`

```dockerfile
ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-17
FROM ${MAVEN_IMAGE} AS build

WORKDIR /src
COPY deploy/maven-settings.xml /root/.m2/settings.xml
COPY backend/pom.xml .
RUN mvn -B -q -DskipTests dependency:go-offline

COPY backend/src ./src
RUN mvn -B -DskipTests clean package

ARG BASE_IMAGE=eclipse-temurin:17-jre-alpine
FROM ${BASE_IMAGE}

WORKDIR /app
ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-Xms256m -Xmx512m"

COPY --from=build /src/target/travel-server-1.0.0.jar /app/app.jar

EXPOSE 8080
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar"]
```

### 6.5 `deploy/frontend.Dockerfile`

```dockerfile
ARG NODE_IMAGE=node:22-alpine
FROM ${NODE_IMAGE} AS build

WORKDIR /app
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --registry=https://registry.npmmirror.com

COPY frontend/ ./
RUN npm run build

ARG NGINX_IMAGE=nginx:1.27-alpine
FROM ${NGINX_IMAGE}

COPY deploy/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html

EXPOSE 80
```

### 6.6 `deploy/algo.Dockerfile`

```dockerfile
ARG BASE_IMAGE=python:3.10-slim
FROM ${BASE_IMAGE}

WORKDIR /app
ENV TZ=Asia/Shanghai \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple

RUN apt-get update \
    && apt-get install -y --no-install-recommends libgomp1 \
    && rm -rf /var/lib/apt/lists/*

COPY algo/requirements.txt ./requirements.txt
RUN pip install -r requirements.txt

COPY algo/ ./

EXPOSE 8000
CMD ["python", "-m", "uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8000"]
```

### 6.7 `deploy/nginx.conf`

```nginx
server {
    listen 80;
    server_name _;

    root /usr/share/nginx/html;
    index index.html;

    location /assets/ {
        expires 7d;
        add_header Cache-Control "public, max-age=604800, immutable";
        try_files $uri =404;
    }

    location = /index.html {
        add_header Cache-Control "no-cache";
    }

    location /api/ {
        proxy_pass http://backend:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_read_timeout 60s;
    }

    location / {
        try_files $uri $uri/ /index.html;
    }
}
```

### 6.8 `deploy/maven-settings.xml`

```xml
<settings>
  <mirrors>
    <mirror>
      <id>aliyun</id>
      <name>Aliyun Public</name>
      <url>https://maven.aliyun.com/repository/public</url>
      <mirrorOf>*</mirrorOf>
    </mirror>
  </mirrors>
</settings>
```

### 6.9 `.dockerignore`

```text
.git
.gitignore
.idea
.vscode
*.log

.env
.env.*
!.env.example

data/
docs/
deploy/initdb/
scripts/

frontend/node_modules/
frontend/dist/
frontend/.vite/

backend/target/

algo/__pycache__/
algo/**/__pycache__/
```

说明：`deploy/initdb/` 被排除只是不让 20 MB 数据进入构建上下文；MySQL 通过 bind mount 读取它，不受影响。

### 6.10 `application.yml` 改动

```yaml
spring:
  datasource:
    password: ${MYSQL_PASSWORD}
  data:
    redis:
      password: ${REDIS_PASSWORD}

travel:
  jwt:
    secret: ${JWT_SECRET}
```

去掉所有默认值。缺失时 Spring 启动直接失败，避免“默认密码悄悄生效”。

注意：本机不用 Docker 直接 `mvn spring-boot:run` 时，需要先在终端设置这三个环境变量。

### 6.11 `.gitignore` 调整

```gitignore
# 环境与密钥
.env
.env.*
!.env.example

# 数据库导出：忽略未压缩临时文件，保留 .sql.gz
deploy/initdb/*.sql
```

去掉文件末尾重复的 `dump.rdb`。

---

## 7. README.md 结构

1. 项目简介、功能、技术栈
2. 目录结构
3. 环境要求：Docker Desktop（含 Compose v2），Windows 需 WSL2
4. 三步启动：
   - Windows：`powershell -ExecutionPolicy Bypass -File scripts\init_env.ps1`
   - Linux / macOS：`sh scripts/init_env.sh`
   - 可选：编辑 `.env` 改端口
   - `docker compose up -d --build`
5. 访问地址：`http://localhost:20080`、`http://localhost:20001/actuator/health`、Swagger
6. 数据库初始化：首次自动导入；重导 `docker compose down -v`
7. 环境变量表（必填 / 可选 / 默认值）
8. 手工生成密钥的替代命令（PowerShell / openssl）
9. 常用命令：`ps`、`logs`、`stop`、`down`、`down -v`
10. 常见问题：镜像拉取慢、端口占用、首页无数据、首次构建慢、WSL 内存
11. 数据来源与许可

---

## 8. 实施顺序

1. 写 `scripts/gen_initdb.ps1`，从本机库生成两个 `.sql.gz`
2. 本地起临时 MySQL 容器验证导入，核对行数（poi 24,627 / poi_tag 29,948 / poi_hours 92,150 / poi_photo 49,327）
3. 写 `.env.example`、`scripts/init_env.ps1`、`docker-compose.yml`、`.dockerignore`
4. 写三个 Dockerfile、`maven-settings.xml`、`nginx.conf`
5. 修改 `application.yml`、`.gitignore`
6. 写 `README.md`
7. `docker compose down -v` 后从零构建启动，跑一遍冒烟
8. 更新 `docs/待办与技术债.md`、`docs/论文素材库.md`
9. 检查 `git status`：不含 `.env`、不含未压缩 `.sql`、不含 `dump.rdb`

---

## 9. 验收清单

- [ ] `docker compose config` 无警告，所有宿主端口在 20000–20099
- [ ] 5 个容器启动，mysql / redis / algo / backend 为 healthy
- [ ] 首次启动自动导入，表行数与预期一致
- [ ] `http://localhost:20080` 首页有推荐卡片
- [ ] 搜索、详情、收藏、评分正常
- [ ] 生成行程（贪心 + ALNS）正常
- [ ] 分享链接在无痕窗口可打开
- [ ] `docker compose restart` 后数据仍在
- [ ] `docker compose down -v` 后重新 `up` 能再次自动导入
- [ ] 改 `.env` 的 `WEB_PORT=20081` 后端口跟着变
- [ ] `git grep -n "123456"` 无命中
- [ ] `init_env.ps1` 重复执行时拒绝覆盖（除非 `-Force`）

---

## 10. 风险与对策

| 风险 | 对策 |
| --- | --- |
| Docker Hub 拉取超时 | `DOCKER_MIRROR` 变量 + README 镜像加速说明 |
| Maven / npm / pip 慢 | 阿里云、npmmirror、清华源，已写进构建阶段 |
| 首次构建时间长 | 依赖清单先 COPY 再 COPY 源码，利用层缓存 |
| 数据卷已存在不重导 | README 明确 `down -v` |
| alpine 镜像没有 curl | 健康检查用 busybox `wget` |
| `.env` 带 BOM 导致键名异常 | `init_env.ps1` 用无 BOM UTF-8 写入 |
| 20 MB 的 `.sql.gz` 进 Git | 单文件低于 GitHub 100 MB 限制；如需更小可后续改 Release 附件 |
| 后端去掉默认密码后本地启动失败 | README 补“不用 Docker 时如何设置环境变量” |

---

## 11. 已确认的执行口径

1. 是否同意 `init_env.ps1` 自动生成三个随机密钥（推荐），而不是让用户手工填。
2. 是否同意剔除全部测试账号与行程，下载者注册即用。
3. 是否同意 mysql / redis / algo 绑定 `127.0.0.1`，只让 `web` 对外开放。
4. 是否同意把 `deploy/initdb/*.sql.gz` 提交进 Git（约 15–25 MB）。

---

## 12. 数据采集的边界（下载者什么时候会采集数据）

默认：**永远不需要**。

原因：

- `02_seed.sql.gz` 已经包含 POI、标签、图片、营业时间、区县边界，容器首次启动自动导入。
- 后端、算法服务、前端运行时都不调用高德接口，`AMAP_KEY` 不会进入任何容器。
- 采集脚本不在任何镜像里，`docker compose up` 不会触发采集。

只有三种情况才会用到 `scripts/collect_pois.py`：

| 场景 | 谁需要 |
| --- | --- |
| 上传前刷新一次真实数据 | 项目作者（这次交付前） |
| 换城市 / 扩充 POI 范围 | 想二次开发的人 |
| 验证高德接口、重跑采集实验 | 写论文/做实验的人 |

采集的前置条件：

- 本机 Python 3.10（脚本依赖标准库 + `pymysql`）
- 自己申请的高德 Web 服务 Key，写入 `.env` 的 `AMAP_KEY`
- MySQL 可访问：Docker 部署时用 `127.0.0.1:20006`

采集后的动作：重新执行 `scripts/gen_initdb.ps1` 生成新的 `02_seed.sql.gz`，再 `docker compose down -v` 让新容器重新导入。只采集不重新生成快照，现有容器里的数据不会变。

结论：普通下载者只填 `init_env` 生成的三个密钥即可；`AMAP_KEY` 留空不影响运行，答辩演示更不需要。
