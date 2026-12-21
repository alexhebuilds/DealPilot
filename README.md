# DealPilot · 智能商户营销与导购

基于 Spring AI 的智能商户营销中台与导购智能体，集成高并发秒杀、优惠券试算、RAG 混合检索、工具调用与多轮会话记忆。

商户配置和发布单店代金券，消费者通过自然语言查找门店、核对条款并试算优惠。用户主动确认后，业务后端执行抢券，订单结果可查询。模型只使用只读工具。

## 项目结构

| 目录 | 功能 |
|---|---|
| [hm-dianping](hm-dianping/) | Spring Boot、MyBatis-Plus、MySQL、Redis Lua 与 Stream，负责交易和商户活动 |
| [guide-service](guide-service/) | Spring AI、DeepSeek、SSE、工具调用、会话记忆与本地混合检索 |
| [前端](nginx-1.18.0/html/hmdp/) | 导购、商户后台、试算、门店与抢券页面 |
| [评测记录](docs/evaluation/) | 抢券压力测试、原始数据与复算脚本 |

## 本地运行顺序

1. 准备 MySQL 8、Redis 6.2+（推荐 Redis 7）、JDK 17 或更高版本、Maven 和 Nginx。仅在空白演示库使用根目录的 `hmdp.sql`，初始化脚本包含删表语句。用户样例已匿名化。
2. 按[交易部署](第一阶段部署与验收.md)和[商户活动部署](第二阶段部署与验收.md)依次执行增量迁移（含 `hm-dianping/src/main/resources/db/phase3.sql`）、创建消费组并配置测试门店归属。
3. 使用环境变量 `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME`、`SPRING_DATASOURCE_PASSWORD`、`SPRING_REDIS_HOST`、`SPRING_REDIS_PORT` 和 `SPRING_REDIS_PASSWORD` 配置业务后端，从 hm-dianping 目录启动 HmDianPingApplication（8081）。
4. 按[导购服务](第三阶段部署与验收.md)及[规则检索](第四阶段部署与验收.md)准备模型环境变量、Node、Python 和本地模型，从 guide-service 目录启动导购（8082）。密钥仅在运行环境设置。
5. 将仓库中的 Nginx 配置与前端资源配合本机 Nginx 使用。访问 [智能导购](http://127.0.0.1:8080/guide.html) 或 [商户后台](http://127.0.0.1:8080/merchant.html)。演示登录仅用于隔离的本机环境。

[全阶段改造计划](黑马点评全阶段改造计划.md) · [初始设计](黑马点评智能导购改造方案.md) · [第五阶段压测报告](docs/evaluation/README.md)

项目基于黑马程序员 Redis 实战课程配套项目（cs001020/hmdp 后端及课程前端资源）改造。[原课程说明](hm-dianping/README.md)。本机运行目录、编译产物、个人上传文件和模型权重未随仓库分发。
