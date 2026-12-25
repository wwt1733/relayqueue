# RelayQueue

用关系数据库实现的任务调度与失败重试服务。领取任务会获得一次性租约，只有当前持有者能够续租或确认结果。支持队列隔离、并发配额、延迟、优先级、指数退避、死信和人工重放。

![调度台查看一次写入回执后超时的任务](sample/preview.png)

<a id="run"></a>

## 运行

在 JDK 17+、Maven 3.9 环境运行 `mvn spring-boot:run`。本机模式使用 H2 文件库和内置执行器。打开 [任务调度台](http://127.0.0.1:8112)，在 demo 队列点击“故障演练”。第 7 和第 9 笔回执在业务写入后模拟超时，重试时读取原记录。第 8 笔缺少内容，按永久失败进入死信。第 4 笔延后一分钟。可暂停领取、查看历史、按状态筛选、重放或添加分片计划。

如需分别运行 API、两个执行器和 PostgreSQL，请安装 Docker Compose 与 Python 3 后运行以下命令。控制台使用本地 .env 的 API_KEY 连接。

```sh
python checks/setup_env.py
docker compose up --build -d --scale worker=2
docker compose ps
```

用 `docker compose down` 关闭服务并保留数据。内置执行器默认只处理 demo 队列。外部执行器接口、定时语法、密钥和部署边界见 [接入手册](docs/worker.md)。

## 如何验证

运行 `mvn package` 后可以用 Python 3.12 复现。

| 场景 | 测量结果与入口 |
| --- | --- |
| 执行器在领取后直接退出 | [进程实验](checks/failover.py) 实测接管后的旧回执返回 409。48 个相同提交得到一个任务，24 次并发重放只生成一个关联子任务。[记录](sample/failover.json) |
| 4 个独立进程竞争同一队列 | [HTTP 负载](checks/workload.py) 提交 240 项合成任务，触发 33 次重试，完成 229 项，11 项预设永久错误进入死信。[记录](sample/workload.json) |
| 多个调度线程同时触发 | [计划测试](src/test/java/io/github/wwt1733/relay/PlanTest.java) 从暂停恢复，18 次竞争只发一轮 4 个分片，同时覆盖夏令时跳变。 |
| 业务写入与回执分离 | [执行器测试](src/test/java/io/github/wwt1733/relay/ExecutionTest.java) 模拟业务提交后响应丢失，复核同一业务号只有一笔回执。 |

`python checks/failover.py` 默认在临时库运行。负载测试需设置 BENCH_DATABASE_URL（专用 PostgreSQL 数据库 relay 的 JDBC URL）、DB_USER 和 DB_PASSWORD，运行 `python checks/workload.py`。上表前两项为本机 PostgreSQL 的合成实验。浏览器测试需先运行 `pip install -r checks/requirements.txt` 和 `python -m playwright install chromium`，再运行 `python checks/dashboard.py`。

```mermaid
stateDiagram-v2
    QUEUED --> RUNNING: 领取租约
    RUNNING --> DONE: 当前租约确认
    RUNNING --> RETRY: 超时或临时失败
    RETRY --> RUNNING: 到期再领
    RUNNING --> DEAD: 永久失败或次数耗尽
    RUNNING --> CANCELLED: 取消
    QUEUED --> CANCELLED: 取消
    RETRY --> CANCELLED: 取消
```

## 交付语义

任务可能被执行多次。租约能保护服务端的状态，无法撤销下游已经发生的扣款或通知。执行端应以稳定业务编号约束副作用。重放创建一条关联原任务的记录，不会清除原任务的失败历史。

`mvn test` 使用内存库，JDK 17+。配置 `TEST_DATABASE_URL`、`TEST_DB_USER`、`TEST_DB_PASSWORD` 后可运行 PostgreSQL 集成测试，请使用专用空库 relay_test。
设计参考 [SnailJob](https://github.com/aizuda/snail-job) 及其 [执行组隔离案例](https://github.com/aizuda/snail-job/issues/50)，调度协议与数据模型独立实现。[实现范围](SOURCES.md)
