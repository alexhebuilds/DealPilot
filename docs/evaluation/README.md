# 第五阶段｜抢券压测与消费者停机

2026-12-18 · Windows 11 · i7-10700（16 个逻辑处理器）· Java 21.0.10 · Maven 3.6.1 · Redis 5.0.14.1 · MySQL 8.0.45 · Node 22.22.1

## 测量边界

在同一台开发机上从应用服务层调用 `seckillVoucher`，使用真实 Redis Lua、Stream、MySQL 事务和后台消费者。每次启动独立 Redis 和临时 MySQL schema。未计入浏览器、HTTP、登录、跨机网络和外部模型耗时。临时 Redis 使用默认持久化配置，MySQL 开启 binlog，innodb_flush_log_at_trx_commit 和 sync_binlog 均为 1。测试数据是合成编号。

```mermaid
flowchart LR
  A[并发请求] --> B[Redis 生成订单号]
  B --> C[Lua 校验及预扣]
  C --> D[写入 Stream]
  D --> E[消费者组 g1]
  E --> F[MySQL 锁库存行并提交订单]
  F --> G[Redis 更新回执和 ACK]
  H[测试线程] --> I[比对订单号、用户、库存、回执和 pending]
```

先跑 1 组预热，再跑 3 轮，每轮 4 组。每组发 1,000 次请求、独立新券 100 张。50 用户组每人提交 20 次，另三组每人提交一次。固定线程池同步起跑，线程完成一次再发下一次。32 线程下单、双消费者顺序按轮次交替。预热保留为 round=0，统计时排除。

- 全请求 P95 合并同一场景的 3,000 条记录，以最近秩法计算。成功 P95 仅统计受理成功的请求。每次耗时从调用业务方法开始至返回，单位微秒，展示为毫秒。售罄占多数，不能只看整体 P95。
- 受理完成指起跑至所有请求线程完成。全部落库确认指起跑至测试线程观测到预期订单数且 pending 为零。每 10 ms 左右轮询一次，包含轮询开销，两个时长均取 3 轮中位数。停机等待发生在两组之间，不计入下一组。该指标不是逐单落库 P95。
- 随后逐笔核对受理单号、数据库用户、成功回执，并断言唯一买家、库存守恒、拒绝分类与预期一致。出现未预期错误或超过 60 秒未排空会令测试失败。CSV 只在整次测试通过后写入 target。

## 对照结果

### 修改前

| 线程/消费者/用户 | 受理数 | 重复拒绝 | 售罄拒绝 | 全请求 P95 (ms) | 成功 P95 (ms) | 最慢 (ms) | 受理完成 (ms) | 全部落库确认 (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 8/1/1000 | 300 | 0 | 2700 | 2.041 | 10.038 | 17.836 | 151 | 8130 |
| 32/1/50 | 150 | 2850 | 0 | 11.844 | 22.469 | 23.185 | 134 | 3906 |
| 32/1/1000 | 300 | 0 | 2700 | 7.902 | 30.127 | 32.773 | 109 | 7286 |
| 32/2/1000 | 300 | 0 | 2700 | 7.385 | 25.809 | 28.306 | 118 | 7802 |

### 修改后

| 线程/消费者/用户 | 受理数 | 重复拒绝 | 售罄拒绝 | 全请求 P95 (ms) | 成功 P95 (ms) | 最慢 (ms) | 受理完成 (ms) | 全部落库确认 (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 8/1/1000 | 300 | 0 | 2700 | 1.757 | 5.457 | 9.679 | 125 | 8913 |
| 32/1/50 | 150 | 2850 | 0 | 7.485 | 50.753 | 65.114 | 114 | 4169 |
| 32/1/1000 | 300 | 0 | 2700 | 7.213 | 17.174 | 18.255 | 115 | 7936 |
| 32/2/1000 | 300 | 0 | 2700 | 7.478 | 11.161 | 14.227 | 114 | 7581 |

## 发现与取舍

两个版本各执行 12,000 次正式请求，各受理 1,050 单、拒绝重复 2,850 次、售罄 8,100 次。所有分组均无超卖、重复落单或最终库存差异。未覆盖 Redis 丢失持久化数据、网络分区或跨机故障。

原实现停机时立即中断线程。两次从两个消费者退回一个消费者后，紧接着的批次耗时分别为 31.847 秒（第 2 轮 8 线程）和 34.678 秒（第 2 轮 32 线程）。其中后一组曾停在 99 单。可能是阻塞读取在客户端中断后仍分配到消息，等待空闲 30 秒后才被其他消费者认领。该解释与时间吻合，未采集逐消息认领轨迹，无法确定具体原因。

修改后先停止后续循环，最多等待 5 秒完成当前读取与确认，超时再中断。对应批次耗时为 8.589 秒和 8.530 秒。单测另外验证普通停机时正在处理的批次能执行完。强制退出仍依赖原有 pending 恢复机制。两次实验中其他批次也有明显波动，不能把变化全部归因于停机逻辑。

32 线程、1,000 个独立用户的同券场景中，单消费者和双消费者整批确认中位耗时分别为 7.936 秒和 7.581 秒，三轮中有一轮双消费者更慢。当前维持单消费者。先按多券分散写入和单券热点分别测量锁等待与事务提交耗时，再决定是否扩容。此轮没有测门店读请求，不能据此判断 Caffeine 的收益，也没有证据支持迁移 Kafka。

## 复查与复现

直接在项目根目录复算，脚本会校验记录数量、重复买家、各类结果、P95、最大耗时、订单数量和库存。原始 CSV 只保留合成用户编号和时间，不含账号、订单凭证或会话。

```powershell
node docs/evaluation/summarize.mjs docs/evaluation/interrupted
node docs/evaluation/summarize.mjs
```

[修改前逐请求记录](interrupted/requests.csv) · [修改前分组数据](interrupted/summary.csv) · [修改后逐请求记录](requests.csv) · [修改后分组数据](summary.csv)

重新运行需要本机准备好离线 Maven 依赖、MySQL 8 命令行和 Windows Redis 可执行文件。以下命令从项目根目录运行。测试沿用第一阶段隔离库，必须使用全新的临时目录和空闲端口，勿指向业务实例。第一个 PowerShell 窗口启动仅监听回环的临时 MySQL，记下输出的目录。

```powershell
$dir = Join-Path $env:TEMP ("hmdp-load-" + [guid]::NewGuid().ToString("N"))
Write-Output $dir
mysqld --no-defaults --initialize-insecure "--datadir=$dir"
if ($LASTEXITCODE -ne 0) { throw "初始化失败" }
mysqld --no-defaults --port=33380 --bind-address=127.0.0.1 --mysqlx=OFF "--datadir=$dir" --console
```

第二个窗口核对输出的目录和第一个窗口一致后再运行 Maven。测试自行创建和清理随机 schema，独立 Redis 由测试在随机端口启动和关闭。

```powershell
mysql --no-defaults -h127.0.0.1 -P33380 -uroot -NB -e "SELECT @@datadir"
Set-Location .\hm-dianping
$redis = (Resolve-Path ..\.runtime\redis-server-5.0.14.1-windows-amd64.exe).Path
mvn -o -B -gs ../.runtime/guide-settings.xml -s ../.runtime/guide-settings.xml "-Dphase1.mysqlPort=33380" "-Dredis.exe=$redis" "-Dtest=VoucherOrderLoadTest,VoucherOrderIntegrationTest,VoucherOrderTest,SeckillRedisTest" package
if ($LASTEXITCODE -eq 0) { node ../docs/evaluation/summarize.mjs target }
mysqladmin --no-defaults -h127.0.0.1 -P33380 -uroot shutdown
```

复跑默认使用修改后的停机实现。历史对照仅在独立测试副本中将 VoucherOrderConsumer.stop() 方法体替换为 `worker.shutdownNow();` 后运行 VoucherOrderLoadTest。每次运行会覆盖 target 目录中的同名 CSV，归档文件保持不变。
