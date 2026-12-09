# 杭州个性化旅游推荐与行程规划系统

基于兴趣画像的杭州旅游推荐与多日行程规划系统。用户在发现页浏览 POI、生成并调整行程、保存分享，也可以在社区发帖互动、购买门票与行程套餐。

后端 Spring Boot，推荐与排程由独立的 Python 算法服务提供，前端 Vue 3，使用 MySQL、Redis、Elasticsearch、RabbitMQ。

## 功能

- **发现与搜索**：四路召回 + MMR 多样性重排，支持换一批、现在出发、类别浏览；关键词/类别/评分/距离搜索
- **兴趣画像**：节奏、预算、同行人、常用天数、兴趣类别
- **行程规划**：贪心与 ALNS 两种求解，支持必去点、指定酒店、总预算等约束
- **行程管理**：列表、详情、编辑、PDF 攻略、分享链接（匿名只读）、天气与路线地图
- **社区**：发帖、多图上传、评论回复、点赞、站内通知
- **交易**：门票/套餐/虚拟权益，下单、Mock 支付、履约、退款、核销与对账
- **智能助手**：自然语言生成/调整行程，模型不可用时自动回落规则解析

## 技术栈

| 层 | 技术 |
| --- | --- |
| 后端 | Java 17、Spring Boot 3.3、MyBatis-Plus、Spring Security、JWT |
| 算法 | Python 3.10、FastAPI、NumPy、pandas、SciPy、LightGBM |
| 前端 | Vue 3、Vite 5、Pinia、Vue Router、Element Plus |
| 存储 | MySQL 8、Redis 7、Elasticsearch 8.13（IK）、RabbitMQ 3.13 |
| 部署 | Docker Compose（MySQL / Redis / ES / MQ / 算法 / 后端 / Nginx） |

## 快速启动

### 环境要求

- Docker Desktop（含 Compose v2）；Windows 需要 WSL2，并在 BIOS 开启虚拟化
- 建议给 Docker 分配至少 4GB 内存

不需要单独安装 JDK、Maven、MySQL、Redis、Python 或 Node。

最小启动只需要初始化脚本生成的三个密钥（MySQL、Redis、JWT）。高德和模型 Key 不是必填：

- 不填 `AMAP_KEY`：地址解析、天气不可用，POI 采集脚本无法重新采集
- 不填 `VITE_AMAP_JS_KEY`：行程页不显示地图
- 不填 `LLM_*`：智能助手回落规则解析，仍可生成和调整行程，但自然语言答疑能力变弱

需要完整演示这些能力时再填写对应 Key。

### 1. 生成配置

```powershell
powershell -ExecutionPolicy Bypass -File scripts\init_env.ps1
```

Linux / macOS：

```bash
sh scripts/init_env.sh
```

脚本会从 `.env.example` 生成 `.env`，并随机生成 MySQL、Redis、RabbitMQ 密码和 `JWT_SECRET`。`.env` 已存在时默认不覆盖，需要重生成时加 `-Force`（PowerShell）或 `--force`（Shell）。

### 2. 启动全部服务

```powershell
docker compose up -d --build
```

首次构建会执行 Maven 打包、npm 编译和 pip 安装，耗时较长；之后启动会复用缓存。数据库首次启动时自动建表并导入约 2.4 万条杭州 POI。

### 3. 确认启动完成

```powershell
docker compose ps
```

等待 `travel-mysql`、`travel-backend` 变为 healthy 后再访问页面。数据导入前页面可能能打开但列表为空。

### 4. 打开页面

<http://localhost:20080>

注册账号即可使用。

## 访问地址

| 服务 | 地址 | 说明 |
| --- | --- | --- |
| 前端 | <http://localhost:20080> | Nginx 托管，`/api` 反向代理后端 |
| 后端 API | <http://localhost:20001/api> | 仅本机可访问 |
| 健康检查 | <http://localhost:20001/actuator/health> | 返回 `{"status":"UP"}` |
| Swagger | <http://localhost:20001/swagger-ui.html> | 接口文档 |
| 算法服务 | <http://localhost:20011/health> | 仅本机可访问 |
| MySQL | `127.0.0.1:20006` | 端口与密码见 `.env` |
| Redis | `127.0.0.1:20009` | 端口与密码见 `.env` |
| Elasticsearch | <http://localhost:20007> | 容器内 9200 |
| RabbitMQ | <http://localhost:20010> | 管理台，账号见 `.env` |

## 常用命令

```powershell
docker compose ps                     # 查看状态
docker compose logs -f backend        # 后端日志
docker compose stop                   # 停止，保留数据
docker compose up -d                  # 重新启动
docker compose down                   # 删除容器，保留数据卷
docker compose down -v                # 删除容器和数据（账号、收藏、行程会丢失）
```

## 关键配置

完整变量见 [.env.example](.env.example)，常用项：

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `MYSQL_ROOT_PASSWORD` / `REDIS_PASSWORD` / `JWT_SECRET` | 无 | 必填，初始化脚本自动生成 |
| `WEB_PORT` | `20080` | 前端端口 |
| `ES_ENABLED` | `true` | 关闭后检索与推荐自动回落 MySQL |
| `MQ_ENABLED` | `true` | 关闭后跳过 MQ 投递，业务走本地同步 |
| `PAYMENT_CHANNEL` | `MOCK` | 当前仅支持本地模拟支付 |
| `AMAP_KEY` | 空 | 高德 Web 服务 Key，用于地址解析；留空不影响其他功能 |
| `VITE_AMAP_JS_KEY` | 空 | 高德 JS API Key，行程地图使用；**构建期参数，修改后需重建 web** |
| `LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL` | 空 | OpenAI 兼容模型；留空时助手回落规则解析 |
| `PUBLIC_SHARE_BASE_URL` | `http://localhost:20080/share` | 分享链接前缀，局域网访问时改成实际地址 |

### 环境文件说明

- `.env`：Docker Compose 使用，由 `init_env` 脚本生成，包含 MySQL、Redis、JWT 等密钥
- 本地不使用 Docker 时，Spring Boot 不会读取 `.env`，请在终端或 IDE 运行配置里设置环境变量
- `.env` 与 `.env.*` 均已被 Git 忽略，真实密钥不要提交；需要保留本地备份时使用 `.env.local` 这类文件名
- 仓库不包含个人环境备份文件，clone 后按上面的步骤生成自己的 `.env` 即可

## 本地开发（不使用 Docker）

需要自行安装 JDK 17、Maven、MySQL 8、Redis、Python 3.10、Node 22，并保证：

- MySQL 监听 `3306`，已创建数据库 `travel_rec` 并导入 `deploy/initdb` 中的数据
- Redis 监听 `6379`；Elasticsearch 8.13（含 IK）监听 `9200`、RabbitMQ 监听 `5672` 可选，没有时设 `ES_ENABLED=false`、`MQ_ENABLED=false`
- 启动后端前设置环境变量 `MYSQL_PASSWORD`、`REDIS_PASSWORD`、`JWT_SECRET`

```bash
# 算法服务
pip install -r algo/requirements.txt
python -m uvicorn main:app --port 8000   # 在 algo 目录执行

# 前端
cd frontend
npm install
npm run dev                              # http://localhost:5173，/api 代理到 localhost:8080
```

后端本地启动默认端口为 `8080`；Vite 代理按此配置。

## 项目结构

```
backend/            Spring Boot 服务（POI / 推荐 / 行程 / 用户 / 社区 / 交易 / 助手）
algo/               Python 推荐与行程规划服务（FastAPI）
frontend/           Vue 3 前端
deploy/             Dockerfile、Nginx 配置、数据库初始化脚本
scripts/            初始化、数据生成、冒烟与评测脚本
docs/               设计文档、数据库 DDL、性能基线
docker-compose.yml  七服务编排
.env.example        环境变量模板
```

## 冒烟测试

服务启动后执行：

```powershell
python scripts/smoke_test_api.py          # 主链路
python scripts/smoke_itinerary.py         # 行程与分享
python scripts/smoke_payment.py           # 支付与退款
python scripts/smoke_integration.py       # 支付与主项目联动
python scripts/smoke_assistant.py         # 智能助手
python scripts/smoke_edit_assistant.py    # 页面/助手编辑回归
```

脚本默认访问 `http://localhost:20001`，可用 `TRAVEL_API_BASE`（部分脚本用 `SMOKE_BASE` / `ASSISTANT_BASE`）覆盖地址。

## 数据与说明

- POI 数据来自高德开放平台，图片为高德图床外链，浏览时需要联网
- 数据库快照只含 POI 基础数据，不含用户账号、收藏或行程
- 支付为 Mock 渠道，不产生真实资金；算法服务为单实例，性能数据见 [docs/性能基线.md](docs/性能基线.md)
- 本项目仅用于学习与毕业设计演示，第三方地图数据版权归高德所有
