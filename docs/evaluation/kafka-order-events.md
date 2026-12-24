# Kafka 订单事件接入（Outbox + 手工 ACK 幂等消费）

本改造保留 Redis Stream 作为秒杀订单落库的受理队列，不替换原有预扣与补偿链路；在其之上增加 **Kafka 订单成功事件的异步投递**（审计/通知/统计投影），用于验证事务 Outbox、Kafka 生产者/消费者组、手动 ACK 与消费幂等。

## 链路

```text
seckill.lua 预扣 + XADD
        │
VoucherOrderConsumer ──► VoucherOrderServiceImpl.createVoucherOrder（MySQL 事务）
                               ├─ 锁库存行、条件扣减、保存 tb_voucher_order
                               └─ INSERT order_event_outbox（同事务）
        │
OrderEventPublisher（每 1s 轮询 PENDING，最多 50 条）
        └─ KafkaTemplate.send(hmdp.order.events, eventKey, payload)
              ├─ 发送成功：outbox.status = DONE
              └─ 发送失败：retry_count + 1、记录 last_error，下一轮重试
        │
OrderEventKafkaConsumer（group: hmdp-order-event-audit）
        ├─ INSERT IGNORE order_event_consumed(event_key PK, ...)
        └─ ack.acknowledge() 手动确认
```

- 订单创建事务提交成功才可能产生事件；事务回滚不会留下 Outbox 记录。
- Kafka 投递是 at-least-once：崩溃/重试可能重复投递，消费者用 `event_key = order:{orderId}:created` 唯一键幂等去重。
- 消费成功后手动 ACK；失败不 ACK，由 Kafka 重新投递。

## 新增内容

- 配置：[application.yaml](../../hm-dianping/src/main/resources/application.yaml) 中 `spring.kafka.*` 与 `hmdp.kafka.*`，默认 `hmdp.kafka.enabled=true`。
- 依赖：`hm-dianping/pom.xml` 增加 `spring-kafka`（Boot 2.7.4 管理版本 2.8.9，kafka-clients 3.1.2）。
- 迁移：[phase5.sql](../../hm-dianping/src/main/resources/db/phase5.sql) 新建 `order_event_outbox`、`order_event_consumed` 两张表。
  **已有数据库启动前需要执行一次该迁移脚本。**
- 代码：`com.hmdp.event` 下 `OrderEventOutbox`、`OrderEventPublisher`、`OrderEventKafkaConsumer`、`KafkaOrderEventConfig`。
- 测试：`OrderEventKafkaIntegrationTest`，验证订单事务写 Outbox、事件经 Kafka 投递为 DONE、消费者幂等写入一条记录、订单重放不产生重复事件。

## 本地 Kafka

已安装 Kafka 3.9.1（KRaft 单节点，无 ZooKeeper）到 `E:\tools\kafka_2.13-3.9.1`：

```powershell
# 启动
E:\tools\kafka_2.13-3.9.1\bin\windows\kafka-server-start.bat E:\tools\kafka_2.13-3.9.1\config\kraft\server-local.properties

# 停止
E:\tools\kafka_2.13-3.9.1\bin\windows\kafka-server-stop.bat

# 查看 topic
E:\tools\kafka_2.13-3.9.1\bin\windows\kafka-topics.bat --bootstrap-server 127.0.0.1:9092 --list
```

- 监听：`127.0.0.1:9092`
- 数据目录：`E:\tools\kafka-data\kraft-combined-logs`
- 日志：`E:\tools\kafka-data\kafka.out.log` / `kafka.err.log`

## 验证命令

在 hm-dianping 模块目录执行（使用临时 MySQL 端口和本机 Redis）：

```powershell
mvn -B -o -gs ..\.runtime\guide-settings.xml -s ..\.runtime\guide-settings.xml `
  "-Dphase1.mysqlPort=33390" `
  "-Dredis.exe=E:\code\hm-dianping\.runtime\redis-server-5.0.14.1-windows-amd64.exe" `
  "-Dkafka.bootstrap=127.0.0.1:9092" `
  "-Dtest=OrderEventKafkaIntegrationTest" test
```

## 边界

- 该链路当前定位为订单成功事件的异步消费投影（审计/通知/统计），**不替代** Redis Stream 的订单落库；若要把秒杀落库整体迁移为 Kafka，需要额外处理 Lua 预扣与 Kafka 发送之间的双写一致性（事务 Outbox/中继 + 消费幂等 + 压测/故障演练）。
- 当前 Kafka 配置为本地单节点、PLAINTEXT；未做分区扩容、鉴权、多副本和跨机故障演练。
