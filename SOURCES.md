# 来源和工作边界

参考 [SnailJob](https://github.com/aizuda/snail-job) 的分组重试场景和 [同机不同组的历史案例](https://github.com/aizuda/snail-job/issues/50)。这里的队列模型、租约协议、时区调度、控制台和实验工具独立实现，未导入上游源码。任务格式和接口与 SnailJob 不互通。

初版工程、测试与合成负载由 AI 辅助生成。执行结果记录在 [sample](sample/)，不包含真实订单或线上流量。依赖及版本见 [pom.xml](pom.xml)、[Compose 文件](compose.yaml) 和 [浏览器测试依赖](checks/requirements.txt)。
