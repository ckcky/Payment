# 041-payment-service-governance — Acceptance

> **Status**: Implemented（2026-09-26 负责人裁决批准立项并 **Accept ADR-0084**；2026-12-26 T28 收口验收全绿，stage-05 交付达标）
> **Spec**: [spec.md](spec.md) ｜ **Plan**: [plan.md](plan.md) ｜ **Tasks**: [tasks.md](tasks.md) ｜ **Migration Map**: [migration-map.md](migration-map.md)

## 1. 验收前置条件

1. 新 ADR 已 Accepted；Feature 已进入 `In Development` 或更高状态。
   - **当前状态（2026-09-26 12:27）**：✅ **已满足**。ADR-0084 已 **🟢 Accepted**；Feature 状态 **In Development**；H-041-1~7 全部裁决完毕。
2. 数据库明确是 development/test，且安全清库；生产、共享验收和未识别环境必须拒绝。
   - **当前状态**：✅ 已落地 `APP_ENV` fail-closed 守卫（T20 / ADR-0084 决策 4），`schema-replay.sh` 与 `demo/run-all.sh` 均经守卫执行；清库/重放仅在隔离环境执行。
3. 旧包/API/DTO/配置/Schema/调用方迁移清单完成；仓内调用方均使用新 API。
   - **当前状态**：✅ 清单（[migration-map.md](migration-map.md)，T03）+ T21~T24 调用方迁移与负向扫描全部完成；`demo/run-all.sh` 七场景实测通过。
4. MySQL、Redis、测试容器和依赖服务可用；CI 的真实库测试不得静默跳过。
   - **当前状态**：✅ `mvnw -o -B clean verify -fae` **1212 / 0F / 0E / 0 skipped** 通过（含 Testcontainers 真库测试，见 §5/§6），依赖服务可用。

## 2. INV 门禁

| INV | 操作 | 通过证据 |
| --- | --- | --- |
| INV-001 | 扫描金额类型；提交正数、零、负数和缺币种命令。 | 无 float/double 金额路径；非法命令零写入。 |
| INV-002 | 对三种聚合注入重复、迟到、冲突和非法状态结果。 | 合法迁移成功；非法迁移拒绝；终态不覆盖。 |
| INV-003 | 运行 Payment/Channel 边界的阴性规则和阳性对照。 | 无跨域表、Repository、Mapper、Entity 访问。 |
| INV-004 | 并发重放支付、退款、渠道命令、回调、账本和 MQ 事件。 | 每类只有一份业务事实和一次资金副作用。 |
| INV-005 | 模拟超时、断连、畸形回执。 | 状态为 UNKNOWN/PENDING；无错误终态/记账。 |
| INV-006 | 模拟账本成功、失败与重放。 | 已确认事实有平衡分录；失败入台账；重放不重复。 |
| INV-007 | 改变当前路由后对既有支付退款、查询、重试。 | 始终调用原渠道；无法解析时显式失败。 |
| INV-008 | 发送验签、渠道、引用、金额、币种错误回调。 | 回调拒绝；Payment/Refund/账本/通知均不变。 |
| INV-009 | 扫描 Payment/common-dto/插件包导入。 | 私有协议与 SDK 只在 `channel/infra/plugins/<code>/`。 |
| INV-010 | 调用全部 GET 并比对调用前后数据库；调用所有写端点。 | GET 零写入；写操作全为显式命令。 |

## 3. Success Criteria 验收矩阵

| SC | 前置条件 | 操作 | 期望结果 | 证据（2026-12-26 T28 实测） |
| --- | --- | --- | --- | --- |
| SC-001 | 源码迁移完成 | 包扫描与 ArchUnit | 所有生产代码在目标双域四层，旧散落包为零。 | `find payment-service/src/main/java/com/payment -maxdepth 2 -type d` 仅 `channel.{api,application,domain,infra}` + `payment.{api,application,domain,infra}`；`PaymentServiceGovernanceTest` 16/16（双域/四层/目录门禁）。 |
| SC-002 | 合法支付命令 | `POST /api/payments`，检查依赖和数据 | Payment 仅经 ChannelGateway 调用渠道，无 Channel 持久化访问。 | `PaymentServiceGovernanceTest` 双域出向门禁 + 阳性对照；`demo/run-all.sh` happy-path 与 routing 实测建单/收款闭环。 |
| SC-003 | 每个插件可装配 | 分别执行 pay/refund/query 正常与失败流 | ChannelOrder 在 Channel 内创建/收敛，仅输出标准结果。 | `ChannelOrderServiceContractTest`、`RefundChannelConvergenceTest`、各 `*ChannelPluginTest` 全绿；`demo/scenario-routing.sh` 六场景 PASS。 |
| SC-004 | 合法渠道回调 | `POST /callbacks/channels/{channelCode}` | Channel 处理回调，PaymentResultPort 收到标准通知。 | `ChannelCallbackHandler` 四步模板 + `DefaultPaymentResultPort` 单测；`demo/scenario-happy-path.sh` 回调 → `SUCCEEDED` → order `PAID` 实测。 |
| SC-005 | 同一命令/事件 | 并发重复请求与重放 | Payment、Refund、ChannelOrder、账本、通知均不重复。 | `FundsIdempotencyConcurrencyTest` 5/5（8 线程同幂等键建单/退款、撞键回放、回调 3 次吸收 + 不同键反证）；真库并发用例全绿。 |
| SC-006 | 超时渠道 | 发起命令后查询/显式 resolve | 初始 UNKNOWN/PENDING；仅权威查询/合法回调/人工命令收敛。 | `demo/scenario-payment-unknown.sh` PASS（UNKNOWN → 无令牌 403 → 带令牌权威收敛 FAILED），状态机单测。 |
| SC-007 | 成功支付、路由变化 | 退款、重试、主动查询 | 调用记录仍为原 channelCode。 | `demo/scenario-routing.sh` S1~S6 PASS（断言 `channel_orders.channel_code`）；`ChannelOrder` 原渠道寻址单测。 |
| SC-008 | 插件已编译 | 扫描依赖 | Payment 与 common-dto 无 SDK、签名器、配置或私有报文。 | `rg -l "com\.alipay\.api|com\.wechat\.pay" payment-service/src/main/java/` 仅命中 `channel/infra/plugins/{alipay,wechat}/`；`PaymentServiceGovernanceTest` SDK 收口门禁 + 阳性对照。 |
| SC-009 | Controller 迁移 | 运行 MVC 与边界测试 | Controller 不依赖持久化/插件，单请求委托一个 application facade。 | `PaymentServiceGovernanceTest` Controller 位置/依赖/跨域三条门禁 + `BadController` 阳性对照；`PaymentApiBoundaryTest` 契约测试。 |
| SC-010 | 持久化迁移 | 检查 application/infra 依赖 | Mapper 仅在 infra.persistence，application 只见 Repository 端口。 | `PaymentServiceGovernanceTest` Mapper 位置与 application 禁令 + 阳性对照；`ServiceBoundaryTest` 18/18。 |
| SC-011 | 调用方迁移 | 覆盖支付、退款、查询、resolve、回调、订单查询、运维 API | 新 API 可用；旧路径文本和运行时调用为零。 | `e29710f` API 契约与调用方契约测试；`b4e5264` 调用方迁移；`demo/run-all.sh` 七场景全 PASS。 |
| SC-012 | 空开发库 | 执行清库保护、lint、双路径 replay | 非开发环境拒绝；空库可初始化；唯一键/索引正确。 | `bash deployment/schema-lint.sh` 全过；`APP_ENV=test bash deployment/schema-replay.sh` 隔离 MySQL 8.0 上 S_A == S_A' == S_B（678 行结构事实）；清库守卫用例全绿。 |
| SC-013 | 删除完成 | 执行旧符号/API/配置负向扫描 | 无旧包、API、DTO、配置、兼容垫片或旧测试。 | `7459acd` T24 负向扫描 24 条判据（12 条真零命中，11 处真残留已修，2 处登记在案：详见 `tasks.md` T24）；编译器与 1212 用例全绿。 |
| SC-014 | 门禁已加入 | 运行规则及故意违规阳性对照 | 每条规则既验证正常代码，也能捕获违规。 | `PaymentServiceGovernanceTest` 11 条阳性对照 + `com.payment.arch.fixture..` 故意违规夹具；架构门禁 **39/39**。 |
| SC-015 | 所有验证完成 | `mvnw clean verify`、replay、容器 Demo、docs lint | 构建和文档全绿；任一资金 INV 失败即未完成。 | `./mvnw -o -B clean verify -fae` **17/17 SUCCESS，1212 tests / 0F / 0E / 0 skipped**；`APP_ENV=development bash deployment/demo/run-all.sh` 七场景全 PASS；`docs-lint.py` 16/16 PASS；PR #17 CI 五项全绿（verify / contract-snapshot / real-db / schema-lint / schema-replay）。 |

## 4. 可复现演示

1. 空开发库初始化并启动依赖服务。
2. 创建支付，展示 Payment、ChannelOrder、账本分别归属各领域。
3. 重复提交相同支付，证明无重复扣款、记账、消息或渠道订单。
4. 将渠道设为超时，展示 UNKNOWN；再用合法回调或显式查询收敛。
5. 用错误签名、金额、币种回调，证明所有资金事实不变。
6. 修改默认路由后退款，证明退款仍回原渠道。
7. 展示一个插件目录的完整渠道资产，并展示 Payment 无渠道私有导入。
8. 验证所有新 API；旧路径均不存在，demo/E2E 均使用新路径。

## 5. 回归基线（2026-09-26 实测，禁止抄 spec 里的数字）

**命令**（本机默认 `java` 是 JDK 11，必须显式覆盖）：

```bash
export JAVA_HOME=/usr/local/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
./mvnw -B clean test     # 必须 clean：target/surefire-reports/ 会残留已删除类的旧 XML，直接加总得到虚高数字
```

**实测结果**（master `5ce4853`，18 reactor 模块）：**1112 tests / 0 Failures / 0 Errors / BUILD SUCCESS**（6 分 37 秒）

| 模块 | 测试数 | 模块 | 测试数 |
|---|---|---|---|
| common-core | 70 | entitlement-service | 28 |
| common-dto | 15 | reconciliation-service | 157 |
| common-redis-mq | 22 | settlement-service | 55 |
| merchant-service | 10 | ledger-service | 73 |
| catalog-service | 49 | deployment/mock-channel-web | 11 |
| order-service | 73 | deployment/test-infra | 19 |
| **payment-service** | **482** | deployment/architecture-tests | 23 |
| fulfillment-service | 25 | **合计** | **1112** |

- `common-mybatis`、`deployment/e2e-tests` 无 surefire 报告（前者无测试；后者 live 栈默认跳过），计 0。
- **自洽校验**：`payment-service` 源码级 `@Test|@ParameterizedTest|@RepeatedTest` 注解数 = **496**，
  执行数 = **482**，差 14（参数化用例展开、条件装配与依赖 Testcontainers 的用例计入源码但不计入本 profile）。
  本 Feature 结束时**必须重跑同一口径**并给出「增量 = 新增用例数」的对照。

**收口实测（2026-12-26，T28，同一 XML 口径）**：`./mvnw -o -B clean verify -fae` **17/17 模块 BUILD SUCCESS，1212 tests / 0 Failures / 0 Errors / 0 skipped**（`payment-service` **559**、`architecture-tests` **39**、`order-service` 76、`reconciliation-service` 161、`ledger-service` 73 等）。相对开工前基线 1112 净增 **100 用例**（含 T25 架构门禁 +16、T26 并发幂等 +5 等），INV-001~010 无失败。

> ⚠️ **统计口径（2026-09-26 修正，务必沿用）**：测试数**只能**用 surefire 的 **XML**（`tests="N"` 属性）求和，
> **不能用 `.txt` 的 `Tests run:` 行**求和。实测同一份报告：XML = **482**，`.txt` awk = **456**，
> 后者**少算 26 且这个差值不稳定**（本轮首次踩到，曾据此误判「基线比 037 时期低 26 是旧 041 造成的」——
> **该结论已作废**：037 收口记录的 482 / 1112 与本轮 XML 口径**逐位相等**，基线从未变化）。
>
> ```bash
> # ✅ 正确口径
> grep -ho 'tests="[0-9]*"' <module>/target/surefire-reports/TEST-*.xml | grep -oE '[0-9]+' \
>   | awk '{s+=$1} END {print s+0}'
> # ❌ 错误口径（少算）
> grep -h "^Tests run:" <module>/target/surefire-reports/*.txt | awk -F'[:,]' '{s+=$2} END {print s+0}'
> ```

## 6. 交付记录

| 项目 | 结果 | 证据/命令 | 备注 |
| --- | --- | --- | --- |
| 全量单测基线（开工前） | ✅ **1112 / 0F / 0E** | `./mvnw -B clean test`（master `5ce4853`） | 见 §5；收口实测 1212 / 0F / 0E（+100） |
| Schema lint 与双路径重放 | ✅ **PASS** | `bash deployment/schema-lint.sh`；`APP_ENV=test bash deployment/schema-replay.sh`（隔离 MySQL 8.0） | L-1~L-3 全过；S_A == S_A' == S_B，678 行结构事实 |
| Payment/Channel 单元与真库测试 | ✅ **559 / 0F / 0E** | `payment-service` surefire XML | T26 补齐并发幂等 5 用例并修退款撞键回放缺口 |
| ArchUnit 与阳性对照 | ✅ **39 / 39** | `deployment/architecture-tests` | T25 新增 16 用例（双域/四层/Controller/Mapper/插件目录 + 11 条阳性对照） |
| HTTP 契约与仓内调用方 | ✅ **PASS** | `e29710f` 契约测试 + `7459acd` 24 条负向扫描 | 旧路径文本和运行时调用为零（2 处登记在案见 tasks T24） |
| 全 reactor verify | ✅ **17/17 SUCCESS，1212 / 0F / 0E / 0 skipped** | `./mvnw -o -B clean verify -fae` | 含 Testcontainers 真库测试；PR #17 五项 CI 全绿 |
| 容器关键 Demo | ✅ **七场景全 PASS** | `APP_ENV=development bash deployment/demo/run-all.sh` | 主链/审计/MQ/对账/路由/退款/UNKNOWN 收敛；修复 `scenario-happy-path.sh` 旧回调解析漂移 |
| 文档 lint/链接检查 | ✅ **16/16 PASS** | `python deployment/docs-lint.py` | ADR/链接/状态/四件套全过 |
| **ADR-0084 Accept** | ✅ **Accepted（2026-09-26）** | `docs/adr/0084-payment-channel-governance.md` | H-041-1~7 全部批准；实施门禁已解除并闭环 |

## 7. 已知限制

- 仅开发/测试环境允许清库；真实数据迁移、灰度、旧 API 兼容不在范围内。
- 不新增真实渠道能力；现有渠道能力以迁移前已验收行为为基线。
- 实施中若需改变状态机、资金模型、服务边界、账本契约或生产部署策略，必须停止并取得新的负责人决策，不能以“重构”名义隐式交付。
