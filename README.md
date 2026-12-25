# RelayQueue

用关系数据库实现的任务调度与失败重试服务。领取任务会获得一次性租约，只有当前持有者能够续租或确认结果。支持队列隔离、并发配额、延迟、优先级、指数退避、死信和人工重放。

## 交付语义

任务可能被执行多次。租约能保护服务端的状态，无法撤销下游已经发生的扣款或通知。执行端应以稳定业务编号约束副作用。重放创建一条关联原任务的记录，不会清除原任务的失败历史。

`mvn test` 使用内存库，JDK 17+。配置 `TEST_DATABASE_URL`、`TEST_DB_USER`、`TEST_DB_PASSWORD` 后可运行 PostgreSQL 集成测试，请使用专用空库 relay_test。
设计参考 [SnailJob](https://github.com/aizuda/snail-job) 及其 [执行组隔离案例](https://github.com/aizuda/snail-job/issues/50)，调度协议与数据模型独立实现。
