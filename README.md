# 电商订单售后（退款）NL2SQL 智能问数（Java / Spring AI 版）

把「用自然语言问数据」做成一条受控链路：模型只输出结构化计划，程序负责校验、编译和执行。业务场景是电商订单售后运营：成交额、订单量、客单价、退款率、售后单量与退款金额。

与 [ecom-nl2sql-python](../ecom-nl2sql-python) 是同一套语义层约定的两份实现——Python 版侧重 LangGraph 与多 Agent 编排，这一版侧重 **Spring AI + Redisson 会话 checkpoint**，可以对照阅读同一份契约在两种技术栈下怎么落地。

## 界面预览

<img src="docs/screenshots/ui.png" width="820">

先选指标、维度与日期区间，再由模型产出受控计划；右侧出确认卡，用户点头之后才编译执行 SQL。

## 核心约束

**模型不写 SQL。** 模型只从语义模型里挑指标、维度和日期范围，输出一份受控计划；指标与维度是否存在、分组维度是否超过两个、日期是否在 1–366 天内，全部由 `QueryRules` 校验。校验通过后由 `SemanticSqlCompiler` 编译成参数化 SQL，强制 LIMIT，用户确认才执行。

执行层再叠两道护栏：MySQL 只读账号 + 只读连接，写操作没有入口。

## 工作流

```
planner ──(checking)──> plan_validation ──(confirm/clarify)──> human_feedback
   ↑                                                                │
   └────────(pending: 用户改口)──────────────────────────────────────┤
                                                                     ├─(approved)→ sql_execute → END
                                                                     └─(chosen)   → plan_validation
```

`sql_execute` 只接受 `approved` 状态，跳过确认直接执行会抛异常。

## 技术栈

| 层 | 选型 |
|---|---|
| 语言 / 框架 | Java 17、Spring Boot 3.4.8、Spring Web |
| 模型接入 | Spring AI（OpenAI 兼容协议，SiliconFlow 托管 DeepSeek） |
| 会话状态 | Redisson + Redis，无 Redis 时落本地 `data/checkpoints` |
| 存储 | MySQL 8.4（只读账号），SQLite JDBC 供测试 |
| 构建 | Maven（多阶段 Docker 构建） |

## 语义模型

`src/main/resources/semantic-model.json` 定义模型能看到的一切：

- **9 个指标**：`gmv`、`order_count`、`avg_order_amount`、`refund_rate`、`refund_orders`、`after_sale_orders`、`refund_amount`、`refund_completion_rate`、`active_buyers`
- **6 个维度定义**与 **8 个歧义词**（如「退款率」在不同上下文下的口径）
- **3 个逻辑模型**映射到底层宽表（订单 / 售后 / 买家）

模型拿不到物理表结构和写权限，只能通过目录工具看到这份 JSON 暴露的内容。

## 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/health` | 健康检查 |
| POST | `/sessions` | 新建会话并提问 |
| GET | `/sessions/{id}` | 查会话状态与当前计划 |
| GET | `/choices` | 澄清阶段的可选项 |
| POST | `/sessions/{id}/respond` | 确认 / 改口 / 点选澄清项 |

根路径 `/` 提供静态问数页面（`src/main/resources/static/`），带确认卡交互。

## 快速开始

```bash
cp .env.example .env    # 填入 SILICONFLOW_API_KEY

# 先启动 MySQL 主库（由数据中台项目提供）
cd ../ecom-data-platform && docker compose -f docker-compose.mysql.yml up -d && cd -

docker compose up --build
# 打开 http://127.0.0.1:18080
```

本地开发：

```bash
mvn spring-boot:run
```

数据库连接通过环境变量覆盖，默认值见 `src/main/resources/application.properties`：

| 变量 | 默认值 | 说明 |
|---|---|---|
| `RIDE_DB_HOST` / `RIDE_DB_PORT` | `127.0.0.1` / `3306` | MySQL 地址 |
| `RIDE_DB_NAME` | `ecom_platform` | 库名 |
| `RIDE_DB_USER` / `RIDE_DB_PASSWORD` | `nl2sql_ro` | 只读账号 |
| `APP_REDIS_URL` | `redis://127.0.0.1:6379` | 留空则退回本地 checkpoint |

## 评测

```bash
../ecom-data-platform/.venv/bin/python eval/nl2sql/run_eval.py \
    --seed 42 --json-out eval/nl2sql/reports/latest.json
```

`run_eval.py` 是 `gold_only` 模式：只执行题库自带的标准 SQL，校验语义模型依赖的 MySQL 宽表，不需要模型 Key，可在 CI 跑。产物字段与跨项目评测门禁（EvalGate）的 NL2SQL 适配器对齐。题库里 `clarify_*` / `reject_*` 这类 plan 级用例没有 `gold_sql`，该模式会标记为 skipped，不计入通过率分母。

题库前 14 条电商用例依赖 `ads_order_day_metric`、`ads_after_sale_day_metric`、`ads_buyer_day_metric` 三张历史演示表，MySQL 里没有时需要先从 SQLite 副本导入一次：

```bash
# 从 data/ecommerce_ops.db 把三张历史演示表导入 ecom_platform（一次性环境准备）
python3 - <<'PY'
import sqlite3, pymysql
lite = sqlite3.connect("data/ecommerce_ops.db")
conn = pymysql.connect(host="127.0.0.1", user="root", password="", database="ecom_platform", charset="utf8mb4")
cur = conn.cursor()
for table in ("ads_order_day_metric", "ads_after_sale_day_metric", "ads_buyer_day_metric"):
    ddl = lite.execute("select sql from sqlite_master where name=?", (table,)).fetchone()[0]
    ddl = (ddl.replace("REAL", "DOUBLE").replace("INTEGER", "INT").replace("TEXT", "VARCHAR(64)")
              .replace("CREATE TABLE", "CREATE TABLE IF NOT EXISTS") + " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4")
    cur.execute(f"DROP TABLE IF EXISTS {table}"); cur.execute(ddl)
    rows = lite.execute(f"SELECT * FROM {table}").fetchall()
    cols = [d[0] for d in lite.execute(f"SELECT * FROM {table} LIMIT 1").description]
    cur.executemany(f"INSERT INTO {table} ({','.join(cols)}) VALUES ({','.join(['%s']*len(cols))})", rows)
conn.commit(); print("imported")
PY
```

`run_e2e_eval.py` 走真实链路，需要模型 Key 和服务已启动。

单测默认连本地 SQLite 副本 `data/ecom_platform.db`（不入 git），新增/变更 ADS 宽表后先执行 `python3 eval/nl2sql/sync_sqlite.py` 从 `ecom_platform` 同步三张规则宽表，再跑 `mvn test`。

## 目录

```
ecom-nl2sql-java/
├── src/main/java/course/text2sql/
│   ├── Workflow.java              # 状态图：规划 → 校验 → 确认 → 执行
│   ├── QueryPlanner.java          # 模型调用与结构化输出
│   ├── QueryRules.java            # 计划校验：模型说什么不算数
│   ├── SemanticSqlCompiler.java   # 计划 → 参数化 SQL
│   ├── ReadOnlyQueryExecutor.java # 只读执行与超时
│   ├── Catalog.java               # 语义目录
│   ├── SessionController.java     # REST 接口
│   └── StateCodec.java            # 会话状态编解码
├── src/main/resources/
│   ├── semantic-model.json        # 指标 / 维度 / 歧义词
│   ├── decision-schema.json       # 模型输出 Schema
│   ├── policy.txt                 # 规划器系统提示
│   └── static/                    # 问数页面
├── eval/nl2sql/                   # 评测脚本与题库
└── compose.yaml                   # app + redis 编排
```

## 能力边界

- 只读，没有任何写操作入口；也没有鉴权与多租户，属于演示级服务。
- 语义层只覆盖 9 个指标，长尾问题只能澄清或拒绝，不支持自由 SQL。
- `gold_only` 评测不产出 `execution_accuracy`，相关字段写 `null` 保留键位，避免跨模式对比时字段消失。
- 依赖上游数据中台的 ADS 宽表；没有建好数仓就跑不起来。
