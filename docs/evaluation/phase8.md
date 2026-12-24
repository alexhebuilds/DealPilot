# 第八阶段订单恢复与解锁验收

在仓库根目录的 Windows 终端运行。使用本机离线 Maven 仓库、MySQL 客户端和服务端、`.runtime/redis-server-5.0.14.1-windows-amd64.exe`。先打包以保证演练使用最新业务代码。

```powershell
mvn -o -llr -f hm-dianping/pom.xml -DskipTests package
python -X utf8 docs/evaluation/phase51.py --recovery
```

脚本先运行集成测试，再用临时 MySQL、Redis 和业务 JVM 演练 Redis Stream 恢复。仅对临时库注入故障，仅终止脚本自己启动的进程。此模式单独运行，不与 `--redis7`、`--dual`、`--cache` 组合。

## 两种中断同时发生

用户 43、44 通过 seckill.lua 预扣券 801 的两份库存。临时 MySQL 触发器使订单 80101 插入失败并回滚。临时 Redis 禁用 EXPIRE，订单 80102 已提交，但回执收尾失败，消息未确认。确认两条消息都在 pending 后强制终止消费者和 Redis，撤销故障，使用原 AOF 重启 Redis，再启动新消费者。

| 检查点 | 已提交订单 | MySQL / Redis 余量 | pending | 两份回执 |
| --- | --- | --- | --- | --- |
| 预扣完毕，消费者尚未启动 | 无 | 2 / 0 | 0，仍有未读 | PROCESSING |
| 进程终止前及 AOF 恢复后 | 80102 | 1 / 0 | 2 | PROCESSING |
| 新消费者接管后 | 80101、80102 | 0 / 0 | 0 | SUCCESS |
| 两笔订单各重复投递一次后 | 80101、80102 | 0 / 0 | 0 | SUCCESS |

本次从启动新 JVM 到观测到恢复完成耗时 28.439 秒，包括 JVM 启动和等待消息可接管的时间。消费组已读至流尾，异常队列为空，无库存锁。限购集合仍为 43、44，两人再次领取均被拒绝，回执归属正确。详见[原始快照与构建摘要](order-recovery.json)。

本次使用单机 Redis 5、AOF always，关闭 Kafka。结果仅覆盖本机进程中断且 AOF 完整的场景，未验证持久化文件丢失、主从切换或 Kafka 恢复。单次计时不能用作生产恢复时限。

## 商户解锁

CampaignIntegrationTest 将 Redis 限购集合中的用户 42 换成 43，保持人数不变。复核必须拒绝，保留库存锁并记录 BUYER_MISMATCH。恢复用户 42 后重新申请，符合其余条件才可解锁。

服务端持有数据库库存行锁，按用户 ID 每页最多 512 人逐一核对 Redis 集合。WATCH 监控限购集合和库存锁，若 EXEC 因监控键变化而取消，记录 REVIEW_CHANGED，需重新核对。解锁后仍需单独恢复活动。上述集成用例覆盖错人与恢复，未模拟并发修改触发 EXEC 取消。
