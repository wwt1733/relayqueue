# 接入执行器

## 连接与身份

服务默认在 127.0.0.1:8112 监听。本地未配置密钥时写请求带 X-API-Key: local 即可。其他监听地址必须设置不同的 API_KEY 和 WORKER_KEY，各至少 24 字符。worker 路径只接受执行器密钥，控制台路径只接受操作员密钥。内置 worker 直接访问同一个 PostgreSQL 数据库。HTTP worker 可参考 [测试客户端](../checks/fixture.py)。

这是单一可信组织模型，队列提供调度隔离。共享的 worker 密钥可从所有队列取任务。若需跨组织使用，应划分数据库或部署独立服务，并在外层配置 TLS、身份鉴别、队列级授权、请求体上限和限流。不要将密钥和敏感数据写入 payload 或 detail。

## 提交和确认

1. 操作端发送 POST /api/lanes/default/jobs。请求编号在队列内唯一，重发相同内容得到原任务，同号不同内容返回 409。

```json
{"key":"receipt-01","delayMs":0,"work":{"handler":"delivery.record","payload":{"order":"order-01","content":"received"},"priority":5,"maxAttempts":4,"backoffMs":1000}}
```

2. 执行端发送 POST /api/worker/default/claim，正文为 `{"worker":"node-7","count":2}`。返回数组包含 job 和 leaseId。空数组表示当前没有可领任务，请退避轮询。领取即消耗一次尝试，不要预取超过本地容量的任务。
3. 按租约时间三分之一的间隔向 POST /api/worker/jobs/{id}/heartbeat 提交 worker 和 leaseId。返回新的 deadlineMs。业务完成后 POST /api/worker/jobs/{id}/settle。下例中的 leaseId 需取自本次领取结果。

```json
{"proof":{"worker":"node-7","leaseId":"677ea3fe-d2d0-4879-a912-717f0ff98aba"},"success":true,"permanent":false,"detail":"receipt stored"}
```

4. 旧租约的结果返回 409。若成功上报后连接中断，操作端可以查询 GET /api/jobs/{id}/history。执行端不可盲目重复写入下游。业务键应由业务提供，不能使用随每次尝试变更的 leaseId。
5. 短暂失败用 success=false 和 permanent=false。退避上界每次翻倍，最高一小时，实际等待从上界的一半到上界随机取值。永久失败直接进 DEAD。修复下游后，操作端通过 POST /api/jobs/{id}/replay 创建一个子任务，重复调用返回同一子任务。原请求本身不合法时应改正数据并提交新编号。

## 队列控制与定时任务

- PUT /api/lanes/{name} 使用 capacity、leaseMs、paused 和 expectedRevision。初建版本填 0。暂停后不再发新租约，已领任务可继续完成。降低并发上限不会中断在途执行。
- PUT /api/lanes/{name}/plans/{id} 的 cron 为含秒的六段表达式，zone 为 IANA 时区。每个计划每次最多 32 个分片，payload 自动附加 _shard、_shards 两项。长时间停机恢复后只补发一次，再按当前时间计算下一次触发。
- POST /api/jobs/{id}/cancel 需携带 expectedRevision。取消会拒绝后续回执，无法撤销已经生效的外部操作。
- GET /api/lanes/{name}/workers 中的 lastSeenMs 代表最近轮询或心跳时间，历史节点保留。GET /api/stats 按队列和状态汇总。

## 故障与容量边界

领取时先锁队列行，按当前在途数计算余量，再用 FOR UPDATE SKIP LOCKED 领取可执行任务。提交和分派在同一队列内有串行部分，热点队列可按业务分片。优先级长期偏斜可能饿死低优先级任务。超时回收每轮最多处理 100 项，配合 relay.leases.expired 观察积压。调度端使用 PostgreSQL 时钟，H2 仅供本地练习。上线前需规划历史归档和幂等键保留期，部署外部认证、日志采集、备份恢复和数据库高可用。
