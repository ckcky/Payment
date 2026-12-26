# 041-payment-service-governance — Tasks

> **Status**: In Development（2026-09-26 负责人裁决批准立项 + **Accept ADR-0084**，H-041-1~7 全部批准；T04 起实施中）
> **Spec**: [spec.md](spec.md) ｜ **Plan**: [plan.md](plan.md) ｜ **Acceptance**: [acceptance.md](acceptance.md) ｜ **Migration Map**: [migration-map.md](migration-map.md)
> **Related ADR**: [ADR-0084](../../../adr/0084-payment-channel-governance.md)（🟢 **Accepted**，2026-09-26 负责人裁决接受，即刻生效）

## 0. 决策与迁移基线

- [x] T01 `docs/adr/0084-payment-channel-governance.md`：记录双域边界、一次性 API 替换、开发/测试清库；更新 ADR 索引与追溯。依赖：无。追溯：FR-001/011/012。验收：ADR Accepted。
  - **执行记录（2026-09-26）**：ADR-0084 已起草（Status 🟡 **Proposed**，待负责人 Accept）。七条决策：① 双域对称四层（`channelgateway`→`channel` 正名、`posting` 并入 `payment`、四个旁路包收进四层）；② `ChannelGateway`/`PaymentResultPort` 双向端口 + 跨域 DTO 入 `common-dto`；③ 一次性替换 9 组 HTTP API，禁止兼容层；④ 仅 dev/test 清库重建（`APP_ENV` fail-closed）；⑤ 插件目录自包含；⑥ **Supersedes ADR-0072 §6**（两域不共享事务）；⑦ ArchUnit 双域/四层/Controller/持久化门禁 + 阳性对照。
  - **预检新发现并已登记 ADR-0084「交叉影响」**：X-1 ADR-0072 §6 被旧 041 `57e12c3` 的代码事实推翻（Code ≠ ADR）；X-2 新回调路径 `/callbacks/channels/**` **脱离** ADR-0083 的 `/internal/channels/**` 排除路径 ⇒ 不补即重开「渠道报文含 `sign` 进 ACCESS_LOG」的漏洞；X-4 spec 040 须置 `Superseded by 041`。
  - **双向登记已完成**：`docs/adr/README.md`（索引表 / 完整文件清单 43 文件 / 速查 / 下一可用编号 → 0085）与 `docs/adr/traceability.md` 已同步；`docs/adr/0072-two-layer-channel-architecture.md` 头部与 §6 已补 `Partially Superseded by ADR-0084（仅 §6）`。
  - **遗留**：待负责人 **Accept**（H-041-4~6）。
- [x] T02 `docs/specs/stage-05-channel-and-finance-deepening/041-payment-service-governance/`：完善四件套和需求 checklist；更新 Specs 索引与 Roadmap。依赖：T01。追溯：FR-015。验收：docs lint。
  - **执行记录（2026-09-26）**：四件套状态 `Draft` → `Approved`（H-041-1~3 已裁决；并注明 ADR Accept 前不进 In Development）；spec.md 新增 **§0.5「现状与目标结构的差异」**（8 项实测漂移，防止照字面把目标当现状）；acceptance.md 补实测回归基线与「交付记录」。
  - **遗留**：docs lint 待跑；Roadmap 与 Specs 索引待同步（本轮一并完成）。
- [x] T03 `payment-service/`、上下游服务与 `deployment/`：建立"旧包/类/API/DTO/配置/Schema/调用方→新目标"逐项映射。依赖：T02。追溯：FR-013/015。验收：映射覆盖生产、测试、脚本与文档。
  - **执行记录（2026-09-26）**：产出 [migration-map.md](migration-map.md)，覆盖 5 大类：包/类 → 目标、API 端点 → 新端点（含调用方清单）、配置、Schema、调用方（上下游服务 + deployment）。
  - **统计**：12 个 Controller、4 组端点路径变更、130+ 引用文件（含 docs，非文档约 40）、4 个下游服务、6 处 deployment。

## 1. 契约与目标骨架

- [x] T04 `common/common-dto/src/main/java/com/payment/common/dto/paymentchannel/`：定义 ChannelGateway 命令/回执与 PaymentResultPort 通知 DTO；禁止数值 ID 和私有渠道类型。依赖：T01。追溯：FR-002/003/006，INV-009。验收：DTO 契约测试。
  - **执行记录（2026-09-26）**：**契约已存在，本任务为「确认 + 保留」而非新建**。
    实测 `com/payment/common/dto/channel/` 已有全套跨域契约（ADR-0075 / spec 030 产物）：
    `ChannelPayCommand` / `ChannelPayReceipt` / `ChannelQueryCommand` / `ChannelQuerySnapshot` /
    `ChannelRefundCommand` / `ChannelRefundReceipt`（出向命令与回执）、
    `ChannelPayNotified` / `ChannelRefundNotified`（入向通知）、
    `ChannelPayStatus` / `ChannelRefundStatus`、`CallbackUrls` / `Goods` / `Payer` / `PaymentScene` / `PayCredential`。
  - **INV-009 复核通过**：① 无数值主键（标识全为业务单号 `channelNo` / `paymentNo`，由
    `ChannelContractTest#outboundContractsCarryNoNumericPrimaryKey` 钉死）；② 无渠道私有类型
    （扩展袋是 `Map<String,String>` 的 `channelExtra`，无 SDK / 签名器 / 渠道报文结构）；
    ③ 金额一律 `long` / `Long`（`Long` 的 `null` 表示「渠道未读到」，不等于 0）。
  - 🔶 **有意差异 D-1（登记）**：spec 写的目标包名是 `…dto.paymentchannel`，现状是 `…dto.channel`。
    **沿用既有 `channel`，不新建 `paymentchannel`** —— 前者已由 ADR-0075 确立、被全仓引用，
    改名是零收益churn；且 `common-dto` 下不存在同名冲突（`rpc` 是另一域）。
    **追溯影响**：本项偏离 spec 字面路径，属「包名口径」，不触及契约语义与 FR-002/003/006。
- [x] T05 `payment-service/src/main/java/com/payment/payment/{api,application,domain,infra}/`、`.../channel/{api,application,domain,infra}/`：建包骨架，更新 Spring/Feign/Mapper 扫描。依赖：T04。追溯：FR-001。验收：上下文启动。
  - **执行记录（2026-09-26）**：`com.payment.channelgateway` → **`com.payment.channel`** 整体改名完成
    （`git mv` 目录 + 全量替换）。**实测**：146 个 java 文件 / 506 处引用全部替换，残留 0；
    涉及 main 87 + test 58 + `deployment/architecture-tests` 1（`ServiceBoundaryTest` 白名单正则）。
  - `payment` 域四层**已成立**（`api/application/domain/infra`），本次不动；`channel` 域四层由改名后自然成立。
    **旁路包与 `posting` 的收拢留到 T11/T14/T18**（属于「迁内容」而非「建骨架」）。
  - Spring 组件扫描 / MyBatis Mapper 扫描均以 `com.payment` 为根，改名后**无需改配置**（`application.yml` 中 `channelgateway` 引用数为 0，已复核）。
  - ⚠️ **工具坑记录**：zsh 下 `for f in $(...)` **不做词分割**、`sed -i ''` 参数被吞 —— 批量替换改用 Python 脚本完成（见本节）。
- [x] T06 `channel/application/port/ChannelGateway`、`payment/application/port/PaymentResultPort`：定义并装配两个跨域端口。依赖：T04/T05。追溯：FR-002/003/006，INV-003。验收：端口装配和依赖测试。
  - **执行记录（2026-09-26）**：两个端口均已归位到 `port` 子包。
    - `channel/application/ChannelGateway.java` → **`channel/application/port/ChannelGateway.java`**
    - `payment/application/PaymentNotifyPort.java` → **`payment/application/port/PaymentResultPort.java`**
      （按 spec 正名；实现 `DefaultPaymentNotifyPort` → **`DefaultPaymentResultPort`**，测试类同步改名）
    - `PayNotifyOutcome`（入向端口的返回类型，被 Channel 侧 `ChannelResult` / `AbstractChannelPlugin` /
      `MockChannelAdapter` 消费，属跨域类型）**一并迁入 `payment/application/port/`**
  - **实测**：26 个文件的限定名/类名替换 + 5 个被移动文件的 `package` 声明改写，残留 0。
    补 import 11 处（8 个同包引用因跨包失效：3 个生产 + 5 个测试）。
  - 🔶 **有意差异 D-2（登记）**：`ChannelGateway` 接口上的两个静态工厂 `none()` / `ofSingleChannel()`
    需要 `new DefaultChannelGateway(...)`，导致 **port 包内部反向依赖 `channel.application` 的实现类**。
    **刻意保留这两个工厂在接口上，不移到 `channel.application`** —— 实测两个工厂的 6 个调用点
    **全部在 Payment 侧（其中 4 个是生产代码）**；若移到 `channel.application`，Payment 就必须
    import `com.payment.channel.application.*`，**直接违反 INV-003 / ADR-0084 plan §2**
    「Payment 禁止依赖 Channel 的其他 application 类型」。留在 port 接口上时，Payment 编译期只看见
    `com.payment.channel.application.port.ChannelGateway`，看不到 `DefaultChannelGateway`，边界成立。
    代价（port → impl 的包内反向依赖）属 **Channel 域内部事务，不跨域**，已在源码注释中写明。
  - 🔴 **断言变更（唯一一处，已获负责人放行）**：`PaymentResultPortTest#portIsDefinedByPayment`
    原断言 `.isEqualTo("com.payment.payment.application")` 与「端口落在 `port` 子包」不可兼得。
    全仓扫描同类硬编码包名断言仅 2 条（本条 + `ChannelCallbackHandlerTest:198`，后者当前仍绿）。
    负责人裁决：**按原则同步更新** —— 包路径断言随被断言类的实际落点同步更新为**等值**断言，
    **不得放宽为 `startsWith`**（那会允许任意子包，属弱化断言）。本条改为
    `.isEqualTo("com.payment.payment.application.port")`，语义（定义权归 Payment / 落在渠道包即 INV-2 倒置）
    与 `@DisplayName` 的 INV-2 / FR-012 追溯**逐字保留**，并在源码注释中写明变更缘由。
    该通则对后续 T12 等同类情况一并适用。
  - **验证**：`./mvnw -B -pl payment-service -am test` = **482 / 0F / 0E / BUILD SUCCESS**（与基线逐位相等）。

## 2. Channel 域

- [x] T07 `channel/domain/`：重建 ChannelOrder、状态机、领域错误和 Repository 端口。依赖：T05。追溯：FR-004，INV-002/004/005/007。验收：状态机与幂等单测。
  - **执行记录（2026-09-26）**：**「确认 + 补测」而非重建**。实测四件已在位且质量达标：
    `ChannelOrder`（聚合，`channelNo` 业务单号不可变、`channelCode` 不可变 ⇒ INV-007 强制回原渠道）、
    `ChannelOrderStatus`（五态枚举）、`ChannelOrderErrorType`（领域错误分类）、
    `ChannelOrderRepository`（领域端口，实现在 `channel/infra/persistence/`）。
    - INV-002 复核：状态只经 `accept/succeed/fail/markUnknown` 推进，无 `setStatus`；
      终态（SUCCEEDED/FAILED）吸收迟到/重复/冲突结果（返回 false）。
    - INV-005 复核：`markUnknown` 覆盖 PENDING/ACCEPTED，终态不被未知结果污染。
    - **FR-010 负向检查通过**：`channel/application/` 无任何 Mapper/Entity 引用；
      `ChannelOrderEntity` / `ChannelOrderMapper` / `MybatisChannelOrderRepository` /
      `InMemoryChannelOrderRepository` 全部位于 `channel/infra/persistence/`。
    - **补测**：新增 `channel/domain/ChannelOrderStateMachineTest`（19 用例）——Channel 域此前
      无专属状态机单测（Payment 域已有 `PaymentStateMachineTest` 对照）。锁定 spec §8 迁移图
      （PENDING/ACCEPTED/UNKNOWN → SUCCEEDED/FAILED，终态吸收一切迟到/冲突结果）、
      引用回填边界、无公共 `setStatus`。**新增测试，未触碰任何既有断言。**
  - **验证**：该测试 19 / 0F / 0E；全量门禁在 T08 提交前重跑（见 T08 记录）。
- [x] T08 `channel/infra/persistence/`：实现 Entity、Mapper、Repository 和本地事务写入口。依赖：T07。追溯：FR-010/012，INV-003。验收：真库唯一键/并发测试。
  - **执行记录（2026-09-26）**：**「确认 + 补测」**。实现四件已在位：
    `ChannelOrderEntity` / `ChannelOrderMapper` / `MybatisChannelOrderRepository`（乐观锁，
    冲突抛 CONFLICT）/ `InMemoryChannelOrderRepository`；**本地事务写入口**
    `ChannelOrderServiceImpl` 落在 `infra/persistence`（每写方法自带 `@Transactional`，
    spec 041 / D2 与 payment 侧拆事务——ADR-0084 决策 6 的落点）。
  - **补测**：新增 `channel/infra/persistence/ChannelOrderPersistenceTest`（6 用例，
    渠道域此前无自有持久化测试）：
    roundTrip 全字段映射（含 errorType / extra 模态 / REFUND 类型）、
    `uk_attempts_channel_no` 重复插入被拒、`uk_attempts_channel_reference` 重复插入被拒、
    乐观锁陈旧版本被拒（先到者事实不被覆盖）、**8 线程竞争同一 channelNo 恰好一个赢家**、
    rehydrate 时间戳读回。踩坑两条已记录：① `com.payment.channel.**` 向上找不到
    `@SpringBootConfiguration` ⇒ `@SpringBootTest(classes = PaymentApplication.class)`
    必须显式给；② H2 schema 每次上下文只刷一次 ⇒ 同 paymentNo 跨用例互相污染，
    每用例必须用唯一单号。**新增测试，未触碰任何既有断言。**
  - **验证**：该测试 6 / 0F / 0E。
- [x] T09 `channel/application/`：实现命令校验、ChannelOrder 创建/复用、原渠道查询/退款和标准化结果。依赖：T06/T08。追溯：FR-003/004，INV-004/005/007。验收：应用/插件测试。
  - **执行记录（2026-09-26）**：**「确认」而非重建**——管线四段全部在位且有钉死测试：
    - 命令校验：`PaymentApplicationService` 入口 `INVALID_ARGUMENT`（空命令 / 双单号交叉校验）。
    - 幂等创建/复用：Payment 侧 `PaymentPersistence.insertPending`（业务唯一键幂等）⇒
      Channel 侧 `ChannelOrderService.openChannelOrder`（FIX-3 断言 1:1，复用由幂等键在**建单前**拦下）。
    - 原渠道查询/退款（INV-007）：`ChannelQueryService.resolveRecordedTarget` 按
      `attempt_type=PAYMENT` 行取 `channel_code`（确定性 id 升序，修 S22），找不到即抛
      `INTERNAL_ERROR` **不回落默认渠道**；退款同口径（渠道码由调用方解析传入，接口不回落）。
    - 标准化结果：`ChannelResult` + `converge` 三态收敛（SUCCESS/FAILURE/UNKNOWN），
      UNKNOWN 进 `markUnknown`（INV-005 不猜结果）。
  - **验证**：`ChannelGatewayTest` 11 + `DefaultChannelGatewayDispatchTest` 3 +
    `ChannelOrderServiceContractTest` 7 = **21 / 0F / 0E**。
- [x] T10 `channel/infra/plugins/`：建立模板方法、Factory/Registry、Strategy 和插件结构测试。依赖：T09。追溯：FR-007/008，INV-009。
  - **执行记录（2026-09-26）**：**「确认内核 + 建目录 + 补结构测试」**。
    模板方法 {@code AbstractChannelPlugin}（final 主流程四步：能力校验 → 模态门控 → 模态分派 →
    异常兜底）、{@code ChannelPluginFactory} / {@code ChannelPluginDescriptor} SPI 已在
    `application/spi` 内核侧；Registry（`SpringChannelRegistry`）/ Router（`ConfiguredChannelRouter`）/
    Factory 定位器（`ChannelPluginFactoryLocator`，Spring + ServiceLoader 双路合并）在 infra 根。
    - 新建 `infra/plugins/{alipay,wechat,stripe,douyin,mock}/` 骨架（T11 一并迁入）。
    - **补测**：新增 `ChannelPluginStructureTest`（3 用例）：五家实现全部落在
      `channel.infra.plugins.<vendor>`、模板在内核 `application.spi`、五家均可赋值到模板
      （差异关进笼子的结构判据）。
- [x] T11 `channel/infra/plugins/{alipay,wechat,stripe,douyin,mock}/`：逐渠道迁入 SDK、配置、签名、Gateway、Plugin、回调解析和测试。依赖：T10。追溯：FR-007/008/013。验收：每渠道独立装配测试。
  - **执行记录（2026-09-26）**：**纯机械迁移，零行为变更**（`git mv` + Python 全仓替换，
    吸取 T05 的 zsh sed 教训）：
    - `infra/alipay/` → `plugins/alipay/`（含目录外散件 `AlipayChannelAdapter`、
      `config/AlipaySandboxProperties` 收进同目录，§0.5 登记的半成品补齐）；
      `infra/wechat/` → `plugins/wechat/`；`infra/stripe/` → `plugins/stripe/`；
      扁平件 `DouyinChannelAdapter` → `plugins/douyin/`；
      `MockChannelAdapter` + `AbstractMockChannelAdapter` + `MockCashierProperties` → `plugins/mock/`。
    - 测试同步迁移（alipay/wechat 目录 + 两个扁平测试文件）；45 个 java 文件引用替换，残留 0；
      补 import 6 处（4 个生产：Alipay/Douyin 父类、config 两个 MockCashierProperties 引用；
      2 个测试：ChannelPluginMigrationTest 三个 Adapter、DemoCashierDispatchPolicyTest）+
      2 个扁平测试文件的 package 声明改写。
  - **补测**：新增 `StripeChannelPluginTest`（4 用例）——Stripe 此前<b>无专属测试</b>，
    「每渠道独立装配测试」对它缺席；补齐工厂装配/自描述、能力校验先于网关触达
    （桩网关任何被调即炸）、MOCK 模态零触达、enabled=false 不阻塞 MOCK（C-1 同口径）。
  - **验证**：迁移相关 8 个测试类 79 / 0F / 0E；新增 7 用例（结构 3 + Stripe 4）全绿。
- [x] T12 `channel/api/`、`channel/application/`：实现唯一回调入口及“识别→验签→解析→收敛→PaymentResultPort”流程。依赖：T06/T09/T10。追溯：FR-005/006，INV-008。验收：错误回调不触达 Payment。
  - **执行记录（2026-09-26）**：唯一回调入口落地——三条并行回调面收敛为一条。
    - **端点**：`POST /internal/channels/{channelCode}/callback` → **`POST /callbacks/channels/{channelCode}`**
      （脱离 `/internal/**`，故不受内部服务鉴权管辖，ADR-0024 口径）。
    - **删除两条旧回调面**（B4/B5）：`channel/api/ChannelCallbackController`
      （`/internal/payments/{paymentNo}/channel-callback`）与其 DTO `ChannelCallbackRequest`、
      `RefundController` 的 `/internal/payments/refunds/{refundNo}/channel-callback`。
      ⚠️ 二者**都不是死端点**：`mock-channel-web` 的两个 proxy 正在调用 ⇒ 同步改打新入口。
    - **`ParsedCallback` 改密封接口**（负责人裁决「密封类型两分支」）：
      `ParsedPayCallback`（paymentNo + result + notifiedAmount）/ `ParsedRefundCallback`（refundNo + result），
      `ChannelCallbackHandler` 第 ④ 步按 `switch` 穷举分支分调
      `onChannelPayResult` / `onChannelRefundResult`（FR-006 的退款半边）。
      保留 `of(...)` / `NotifiedAmount` 兼容；三个真实渠道 `parseCallback` 改**协变**返回
      `ParsedPayCallback`，使既有解析测试零改动。
    - **`MockChannelAdapter` 补回调能力**：描述符 `withoutCallback` → `withCallback(CODE, …, CODE)`，
      新增 `parseCallback` 解析平台原生 JSON（`paymentNo`/`refundNo` 判别分支）。
      **这是 mock 族第一次有解析职责**——改造前报文由 payment 域端点的 `@RequestBody` 反序列化。
    - **同步项**：`ChannelCallbackSignatureFilter.CALLBACK_PATH_PATTERN` → `/callbacks/channels/*`；
      `WebConfig` 前缀与过滤器注册合一、删两条 `excludePathPatterns`；
      `RefundResultProcessor.Source` 注释；`AccessLogProperties` 默认排除补 `/callbacks/**`（ADR-0084 **X-2**，
      不补即重开「渠道报文含 `sign` 进 ACCESS_LOG」的漏洞）。
    - **deployment**：`ChannelCallbackProxy` / `RefundCallbackProxy` 改打新入口，`paymentNo`/`refundNo`
      移入报文正文；`e2e-tests/Api.java`、`e2e-tests/README.md` 同步。
  - 🔴 **既有断言变更逐条登记（共 3 处，均获负责人放行）**：
    1. **`ChannelCallbackSecurityTest`**（放行批次①）——路径改为 `/callbacks/channels/MOCK`、
       支付单号由路径参数移入报文正文。**断言零变化**：唯一入口背后新增了
       `DefaultPaymentResultPort` 的「渠道引用归属」串号校验（被删的 `ChannelCallbackController`
       没有这道校验），报文里写死的 `ch-ref-1` 会被正当拒绝；故按「能靠**装配**保住的断言一律保住」
       的处置原则，建单取 `mock-scenario=BUSINESS_UNKNOWN`（受理时渠道未返回引用 ⇒ 校验无从触发），
       报文与断言**一字未改**。
    2. **`InternalServiceAuthTest:98`**（放行批次①）——路径改为 `/callbacks/channels/MOCK`、
       支付单号入正文；断言 `status().isOk()` 未变。新路径不在 `/internal/**` 下，
       该保证由「拦截器显式排除」升级为「路径结构上不重叠」（更强的形式，同一件事）。
    3. **`ChannelPluginMigrationTest:93-95`**（🔴 **新发现，单独上报并获放行**）——原断言
       「纯 mock 渠道 MUST NOT 声明回调路径」与 T12 直接冲突且**不可靠装配保住**
       （唯一入口要求插件 `acceptsCallback()`，而 B4 要求 mock 族回调走该入口）。
       改为**等值**断言 `.isEqualTo("MOCK")`（不放宽为 `isNotBlank`）；`DOUYIN` 的 `isNull()` 保持不变。
    - 另同步两处**样本/注释**（非断言）：`AccessLogFilterTest` 的路由归一化样本 URI
      改指新入口（断言仍是「模式优先于原始 URI」），`AccessLogFilter` 注释同步。
    - 同步收口 ArchUnit 白名单：`ServiceBoundaryTest.LEGACY_GATEWAY_TO_PAYMENT_DEPENDENCIES`
      删除 `ChannelCallbackController` 的死条目（被删类不再反向依赖 payment 应用层），
      白名单由 2 条收敛为 1 条。
  - **补测（TDD：新分支必须有测试）**：
    - `ChannelCallbackHandlerTest` +4 用例（原类**未覆盖退款分支**）：退款只走 `onChannelRefundResult`
      且不碰支付入向、UNKNOWN 原样跨域、应答体同口径、收敛失败异常上抛（端点转 5xx 让渠道重推）。
    - `MockChannelAdapterCallbackParseTest` **新建 10 用例**：支付/退款分支判别、两键并存时退款优先、
      三档映射、缺寻址键/非法状态/空体/非法 JSON 一律拒绝（INV-10）、金额缺省 ⇒ UNKNOWN
      （不把「没读到」当 0 元）、描述符声明回调挂载点。
  - **验证**：`./mvnw -B clean test` = **18/18 模块 BUILD SUCCESS**，全量 **1158** 用例 / 0F / 0E
    （= T11 后基线 1144 + 新增 14）。`payment-service` 528 用例全绿。
- [x] T13 `channel/api/`：重建渠道订单查询、路由预览和可开关运维端点。依赖：T09。追溯：FR-009/011，INV-010。
  - **现状核对结论：三个端点里只有一个需要收口，另两个已合规**。
    - `GET /internal/channels/orders/{channelNo}` 与 `?paymentNo=`（`ChannelOrderController`）：
      已只依赖 `ChannelOrderService`（application）+ `ChannelOrder`（domain 聚合，不在 FR-009 的
      禁止清单里），每个方法只调一个应用入口 ⇒ **零改动**。
    - `GET /internal/channels` / `GET /internal/channels/route-preview`（`ChannelAdminController`）：
      **越界**——直接注入 `RoutingProperties`（`infra.config`）与 `ConfiguredChannelRouter`（`infra`），
      自己遍历注册表拼视图 ⇒「路由配置怎么解读」同时存在于 infra 与 api 两处，
      改口径要记得改两个地方。
    - `POST /internal/channels/{code}/status` ⇒ **改名**为 `{channelCode}/availability`（migration-map **B6**）。
  - **收口做法（新增应用门面 + infra 实现，与 `ChannelOrderService` 同构）**：
    - 新增 `channel/application/ChannelAdminService`（接口，3 方法 + 5 个返回 record）：
      `routingSnapshot()` / `routePreview()` / `overrideAvailability(channelCode, rawStatus)`。
      返回 record 直接由 HTTP 复用：它们是路由配置的**纯数据投影**，不含 infra 类型
      （`AvailabilityStatus` 已压成 `String` 口径）；在 api 里再抄一层同形 DTO 换不来封装——
      与 `ChannelPluginCallbackController` 直接返回 `ChannelCallbackAck` 是同一种取舍。
    - 新增 `channel/infra/ConfiguredChannelAdminService`（`@Component`）持 `ChannelRegistry` +
      `RoutingProperties` + `ConfiguredChannelRouter`，把路由配置的**解读收到一处**。
      依赖方向 `infra → application`，不违反 ADR-0084 的四层单向约束。
    - `ChannelAdminController` 重写为只持 `ChannelAdminService`；演示覆盖端点**独立成文件**
      `channel/api/ChannelAvailabilityController`（`@Profile("demo")` 不变，端点语义不变）。
      独立成文件的理由：它是本域唯一的**写**入口（INV-010），且「Bean 在不在容器里」是
      启动期可判定的开关——一个永远返回 403 的开关仍会出现在 actuator 的端点清单里，profile 不会。
    - **校验归属**：`AvailabilityStatus` 合法取值清单与「渠道码是否已注册」全部移到门面。
      接入层若自己 `valueOf(...)`，等于把 `RoutingProperties.AvailabilityStatus` 这个 infra 枚举
      泄漏进 api 层（FR-009）。**校验顺序保持原样**（先状态值、后渠道码），
      错误信息与报错优先级不变（demo 脚本与排障习惯依赖它）。
  - 🔴 **一处端点错误契约变化（登记在案）**：`override` 的 `@RequestBody` 由隐式
    `required=true` 改为 `required=false` + 显式 null 判定 ⇒ 空体从「Spring 的
    `HttpMessageNotReadableException` 400」变为「`INVALID_ARGUMENT` 400 且**列出合法取值**」。
    无任何既有断言覆盖空体路径，改动方向是**加强**（错误口径与「非法状态值」统一）。
    若须严格保持旧形态，去掉 `required=false` 与 null 判定即可（其余改动不受影响）。
  - **补测（TDD：先红后绿）**：新建 `channel/api/ChannelApiBoundaryTest`（**8 用例，全绿**）：
    ① 反射实证 4 个 Controller 的字段/构造器参数**不含** `com.payment.channel.infra..`（FR-009）；
    ② `ChannelAdminController` / `ChannelAvailabilityController` 的唯一协作者是 `ChannelAdminService`；
    ③ 改名后端点在册，且旧 `/status` **不得以任何形式保留**（含 `noneMatch(endsWith("/status"))`，
    覆盖 ADR-0084 决策 3 的「不创建转发/别名/`@Deprecated` 兼容层」）；
    ④ 两条只读端点仍在册；⑤ GET 零副作用（`overrideCalls == 0`——排障动作本身不能改路由输入）；
    ⑥ 一次请求只委托一个门面方法；⑦ 入参原样交给门面（大小写归一不在接入层）。
    **红**：`./mvnw -B -pl payment-service -am test-compile` 报
    `constructor ChannelAdminController ... required: ChannelRegistry, RoutingProperties, ConfiguredChannelRouter`
    —— 编译错误本身就是 T13 要消除的缺陷的直接证据。
  - **同步项（不改既有断言）**：`ChannelGatewayTest.GATEWAY_API_ENTRY_POINTS` 加入
    `ChannelAvailabilityController`（防「挪包变绿」清单，**扩充**而非放宽）；
    `ChannelPluginCallbackController` 类注释里 T12 遗留的旧回调路径
    （`/internal/channels/{channelCode}/callback`）改正为 `/callbacks/channels/{channelCode}`。
  - **调用方迁移（FR-011：改名不许留下破损调用方）**：
    `deployment/demo/scenario-routing.sh`（`set_channel_status` + 注释）、
    `deployment/mock-channel-web/.../static/routing.html`（说明 + `PA.api` 调用）、
    `deployment/docker-compose.yml` 注释、`deployment/demo/README.md`；
    活文档 `docs/operations/runbook.md`、`docs/architecture/systems/payment-service.md`、
    `payment-service/src/main/resources/application.yml` 注释。
    **未改**：spec 028 / 030 / 039 的**历史记录型**文档——它们记的是当时的端点口径，属历史事实。
  - **验证**：`./mvnw -B clean test` = **18/18 模块 BUILD SUCCESS**，全量 **1166** 用例 / 0F / 0E
    （= T12 后基线 1158 + 新增 8）。`payment-service` **536**（528 + 8）。

## 3. Payment 域

- [x] T14 `payment/domain/`：重建 Payment、Refund、Limit、PendingPosting 聚合及 Repository 端口，保持状态机语义。依赖：T05。追溯：FR-001，INV-001/002/006。
  - **本 Task 是纯归属迁移（行为零变化）**，按 migration-map §1.4 执行，**只迁包、不改类名与语义**：
    - `com.payment.posting.domain.{PendingPosting, PendingPostingRepository}` →
      `com.payment.payment.domain.*`（表 `pending_postings` 归 Payment；挂账是 Payment 的操作切片，
      不是独立域——ADR-0084 决策 1）。
    - `com.payment.payment.limit.domain.*`（9 个：`UserPaymentLimit` / `UserPaymentLimitRepository` /
      `LimitUsage` / `LimitUsageRepository` / `LimitOperation` / `LimitOperationRepository` /
      `LimitOperationType` / `LimitPeriod` / `LimitExceededException`）→ `com.payment.payment.domain.*`。
    - **`payment/domain` 的 Payment / Refund 一族原地不动**：状态枚举与合法迁移一律不变（spec §8 硬约束）。
    - 共 `git mv` **11 个文件**，改写 **35 个文件**的 `package` / `import`（脚本化批量替换，
      避开 zsh 下 `sed -i ''` 参数被吞的坑）；残留自检 `LEFTOVER: none`。
    - 旧目录 `posting/domain/`、`payment/limit/domain/` 已空（git 不跟踪空目录）。
  - **为什么必须补一条「读包名」的测试**：本 Task 行为零变化 ⇒ **任何行为测试都无法证明迁移发生过**
    （包名是编译期事实，跑一万条业务用例也发现不了「它其实还在旧包里」）。而归属正是 FR-001 的验收对象。
    ⇒ 新建 `payment/domain/PaymentDomainPlacementTest`（**3 用例**）：PendingPosting 一族、
    限额一族、Payment/Refund 一族分别断言 `getPackageName() == "com.payment.payment.domain"`。
    **红证据**（迁移前的包声明，取自 `git show HEAD:…`）：
    `package com.payment.posting.domain;` 与 `package com.payment.payment.limit.domain;`
    —— 两条断言在改造前必红，改完转绿，即本 Task 的红→绿。
  - **刻意不做（登记在案）**：`payment/infra/InMemory{Payment,Refund}Repository` 是**单测用内存替身**
    （被 18 个测试类引用），migration-map **未提及**它们，迁位只会让 18 个测试文件改 import
    而零行为收益 ⇒ 本轮不动，留作后续「测试替身移出 `src/main`」的独立议题。
  - **顺带核实（本 Task 的验收项）**：`payment/application/**` **已无任何 Mapper 依赖**
    （`grep -rn "Mapper" payment/application/` 零命中）⇒ FR-010 在 application 侧已成立，
    T15 只需完成适配器归位。
  - **验证**：`./mvnw -B clean test` = **18/18 模块 BUILD SUCCESS**，全量 **1169** 用例 / 0F / 0E
    （= T13 后基线 1166 + 新增 3）。`payment-service` **539**（536 + 3）。
- [x] T15 `payment/infra/persistence/`：实现上述聚合的 Entity、Mapper、Repository 适配器。依赖：T14。追溯：FR-010/012。验收：application 无 Mapper 依赖。
  - **本 Task 是纯归属迁移（行为零变化）**，按 migration-map §1.2 / §1.4 执行，**只迁包、不改类名与语义**：
    - `com.payment.posting.infra.persistence.{PendingPostingEntity, PendingPostingMapper,
      MybatisPendingPostingRepository}` → `com.payment.payment.infra.persistence.posting.*`。
    - `com.payment.payment.limit.infra.persistence.*`（9 个：三个 Entity / 三个 Mapper /
      三个 `Mybatis*Repository`）→ `com.payment.payment.infra.persistence.limit.*`。
    - 子包名 `posting` / `limit` **对齐既有惯例**（`infra/persistence` 下已有 `payment/` 与 `refund/`），
      不是新造分类。
    - 共 `git mv` **14 个文件**（12 生产 + 2 测试），其中两个持久化测试**随被测对象同行**：
      `LimitPersistenceIT`（原与适配器同包）与 `PendingPostingLedgerRealDbTest`（原 `com.payment.posting`）
      → `payment/infra/persistence/{limit,posting}`。脚本按新目录自动重写 `package` 声明，
      避免「文件搬了、package 没改」这类只在编译期暴露的低级错误。
    - 旧目录 `posting/infra/persistence/`、`payment/limit/infra/persistence/`、
      `test/.../limit/infra/` 均已空。残留自检 `LEFTOVER: none`。
  - 🔴 **`PaymentApplication.@MapperScan` 必须同步（本 Task 唯一有启动期风险的点）**：
    该注解是全仓**唯一**的 MapperScan 声明点，两条包路径随之更新为
    `com.payment.payment.infra.persistence.{limit,posting}`。
    **漏改不会编译报错、单测也不会红**——只在 Spring 装配 Mapper 时炸
    `NoSuchBeanDefinitionException`（这条警告就写在 `PaymentApplication` 自己的注释里，
    却一直没有测试守着）。⇒ 本次把它变成断言（见下）。
  - **补测（TDD：先红后绿）**：新建 `payment/infra/persistence/PaymentPersistencePlacementTest`（**3 用例**）：
    ① 挂账三件套归属 `…persistence.posting`；② 限额九件套归属 `…persistence.limit`；
    ③ **读 `@MapperScan` 注解值，断言含搬迁后的两个包**——把「启动才炸」的坑提前到测试期。
    **红**：迁移前三条断言分别报 `com.payment.posting.infra.persistence`、
    `com.payment.payment.limit.infra.persistence`、以及 MapperScan 里仍是旧路径。
  - **验收项核实（T15 原文）**：`payment/application/**` **无任何 Mapper 依赖**
    （`grep -rnE "Mapper" payment/application/` 零命中）⇒ FR-010 在 application 侧已成立。
  - **刻意不做（登记在案）**：`@MapperScan` 里 `com.payment.payment.infra.persistence.refund`
    与新增的两条其实是**冗余条目**（`…persistence` 已递归覆盖子包，MyBatis 对同名兼容
    BeanDefinition 静默跳过）——沿用既有写法保持最小变更，不在本 Task 顺手做减法。
  - **验证**：`./mvnw -B clean test` = **18/18 模块 BUILD SUCCESS**，全量 **1172** 用例 / 0F / 0E
    （= T14 后基线 1169 + 新增 3）。`payment-service` **542**（539 + 3）。
    日志中 `NoSuchBeanDefinition` / `ConflictingBeanDefinition` **零命中**（MapperScan 搬迁正确）。
- [x] T16 `payment/application/`：实现创建支付，仅经 ChannelGateway 调渠道并应用结果。依赖：T06/T14/T15。追溯：FR-002，INV-003/004/005/006。
  - **提交① 已完成（`c371a46`）**：支付单改持**业务单号** `channel_no`（原 `current_attempt_id` 数值主键）——
    `Payment.currentChannelNo(String)` + `Payment.start(String channelNo)`；`PaymentEntity` 加
    `@TableField("channel_no")`（字段名 `currentChannelNo` 会被 MyBatis-Plus 推导成 `current_channel_no`，
    与实列不符 ⇒ 必须显式覆盖）；`PaymentPersistence.attachChannelOrder(Long, String)`；
    渠道域补 `ChannelOrderService.converge(String channelNo, ChannelResult, int)` /
    `requireByChannelNo(String)`；4 处调用点（`PaymentApplicationService` / `PaymentResultProcessor:153` /
    `TimeoutScanner` / `PaymentFactsService`）改按 `currentChannelNo` + `findByChannelNo` 取渠道单。
    schema 部分与 T20 合并落地（见 T20 记录）。
  - **提交② 已完成（分支 `feat/041-t16-gateway-contracts`；负责人裁决 A：网关铸造 + 回执回带）**：
    - **共享契约（common-dto）**：`ChannelPayCommand` **去掉** `channelNo` 首分量、末位加 `orderNo`
      ——入向不给渠道单号：单号的形态与生成规则是渠道域内部知识，也是历史上 C-12 / S21
      「把平台单号当渠道单号传」的成因。`ChannelPayReceipt` **加** `channelNo` 为第 2 分量并
      **强制必填**（compact 构造器校验），铸造出的单号由网关**回带**给调用方。
      `ChannelContractTest` **9 条断言零改动**（实测通过：它只钉包名/是 record/首分量/出向无 `Long`）。
    - **渠道域**：新建 `ChargeRetryPolicy`（端口）+ `ChargeRetryProperties`
      （`@ConfigurationProperties("payment.reliability")`，**沿用同前缀**以保住
      `PAYMENT_RELIABILITY_RETRY_*` 环境变量名；与 `ReliabilityConfig` 键集不相交，可共存）。
      `ReliabilityConfig` 移除 `retryMaxAttempts` / `retryBackoff`。
      `ChannelGateway.pay(ChannelPayCommand) → ChannelPayReceipt`；新增 `recordedChannelCode(paymentNo)`
      （Payment 只**读回带**一个渠道码，不再持渠道单仓储）。`DefaultChannelGateway` 扣款**模板方法**：
      幂等开/复用渠道单 → 派发裁决 → **内联重试** → **收敛一次** → 回执；唯一翻译点
      `toChargeRequest` / `toReceipt`（契约与内部件各自演进互不牵制）。新增 6 参显式构造（带 `BusinessMetrics`）。
    - **重试环为何必须下沉（本 Task 的核心论据）**：可重试性只看**通信响应码**，而回执刻意不携带
      任何响应码，且 `UNKNOWN` **同时**覆盖「通信失败（该重试）」与「通信成功但业务无结论
      （不该重试）」两种**相反**语义 ⇒ 只有能看见响应码的渠道域判得了「要不要重放」。
      收敛因此只发生**一次**（携带真实重试轮次），符合 ADR-0013「重试不落库，最终一次性写入」。
    - **支付域**：删除 `PaymentRetryService`；`PaymentApplicationService` 不再持 `retryService` /
      `channelOrderService`，`pay` 流水线只经 `ChannelGateway` 说 common-dto 契约。
      `PaymentResultApplier` / `PaymentPersistence` 新增 `ChannelPayStatus` 重载；旧 `ChannelResult`
      重载**保留给回调路径**（待 T17「统一支付/退款结果」收口）——两条路径的终态语义完全一致，
      不存在双轨行为，javadoc 已写明。
    - **务实折中（登记在案）**：本次只迁移 `pay` 一条链；`refund` / `query` 的跨域契约口径
      （`ChannelRefundCommand/Receipt`、`ChannelQueryCommand/Snapshot`）留到 **T18**——
      它们当前的 4 个调用点都在渠道域内部（`PaymentChannel` 桥接），迁移零功能收益、改造半径大。
    - **测试适配（6 个文件，断言语义逐条保留）**：`PaymentRetryTest` 的观察点从 `RetryOutcome`
      换成「网关回执 + `channel_orders.retry_count` / `error_type`」（`converge` 会落这两个字段，
      故 `errorType` 断言不必丢）；`ReliabilityMetricsTest` 用**独立**渠道单仓储避免与反向路径夹具互扰；
      `PaymentTestStack.fastRetryConfig()` → `fastRetryPolicy()`；`ChannelGatewayTest` 的 `PAYMENT_SIDE`
      清单**减一项**（`PaymentRetryService` 已删，无法再被反射检查）。
      `InMemoryChannelOrderRepository` 同时实现 `ChannelOrderRepository` 与 `ChannelOrderService`
      ⇒ 测试栈可直接把它当网关的渠道单服务用（无需适配器）。
    - **验证**：`payment-service` **542 / 0F / 0E**；全仓 `./mvnw -B clean test` =
      **18/18 模块 BUILD SUCCESS / 1172 用例 / 0F / 0E / 0 skipped**（= T15 后基线，零回归）。
- [x] T17 `payment/application/`：实现 PaymentResultPort，统一支付/退款结果、终态吸收、账本、订单和消息通知。依赖：T06/T16。追溯：FR-006，INV-002/004/006。
  - **目标（本 Task 的真实增量）**：`PaymentResultPort` / `DefaultPaymentResultPort` 已由 spec 037 / T5 建立，
    故 T17 的增量不是「新建端口」，而是**统一支付 / 退款的入向结果口径**——让 Payment 域<b>不再出现</b>
    渠道域内部件 `ChannelResult`，使 ADR-0084 plan §2「Payment 可依赖 `channel.application.port.ChannelGateway`
    与共享 DTO；<b>禁止</b>依赖 Channel 的其他 application 类型」从「靠人守」变成「编译期事实」。
    终态吸收 / 账本 / 订单通知 / MQ 的既有编排**一条不动**，只换入参口径。
  - **入参形状定案**：`(String paymentNo, ChannelPayStatus|ChannelRefundStatus status, String channelReference, String reason)`
    —— 与既有 `ChannelResult` 的三个派生量（`status()` / `channelReference()` / `reason()`）**1:1**，
    故 `ChannelResult.fromNotified(status, ref, reason)` 的翻译在两条路径上**逐字等价**
    （回调路径「通信」必然成功 ⇒ `transportCode` 恒 SUCCESS、`errorType` 由三档结论唯一派生，落库事实不变）。
    支付与退款刻意用**两个**枚举（`ChannelPayStatus` / `ChannelRefundStatus`），与 `ChannelResult` 既有两个
    `fromNotified` 重载同构，不合并。
  - **渠道单收敛的门面化（关键设计收口）**：新增
    `ChannelGateway.convergeChannelOrder(channelNo, status, channelReference, reason, retries) → String channelCode`
    —— 渠道单的载入 / 收敛 / 落库收在渠道域内，并把 `channel_orders.channel_code` 的**权威值**回带
    （账本记账需要渠道身份；让调用方回读渠道单或依赖回调报文自报的渠道码都会引入第二个事实源）。
    此举把 Payment 侧原先「持 `ChannelOrderService` + 读 `ChannelOrder#getChannelCode`」两处越界一并消除。
    **登记在案：这是门面方法的扩充**（不在停工条件内——未改公共 API 路径、未改领域模型 / 状态机 /
    服务边界 / 数据库结构），理由与边界论证写在 `ChannelGateway#convergeChannelOrder` 的 javadoc 与
    `DefaultChannelGateway` 类注释里。
  - **`ChannelOrderService` 加默认方法而非改签名**：
    `default ChannelOrder converge(String channelNo, ChannelPayStatus status, String channelReference, String reason, int retries)`
    内部调既有 `converge(String, ChannelResult, int)`。**生产实现与内存桩零改动**（`ChannelOrderServiceImpl`
    与 `InMemoryChannelOrderRepository` 一行未动）——重载解析在编译期完成，不改任何既有行为。
  - **`RefundAttemptSettlementGateway` 改 4 参签名**：`(String paymentNo, String channelReference,
    ChannelRefundStatus status, String reason)` —— 刻意让入参能直接从 `ChannelResult` 的三个访问器喂进来，
    避免为了「不引入 `ChannelResult`」而多造一个中间类型。
  - **装配环：新边闭合了环 ⇒ `@Lazy` 打断（登记在案，非既有缺陷，是本 Task 的设计后果）**：
    `PaymentResultProcessor` 新增 `ChannelGateway` 依赖后闭合了
    `paymentResultProcessor → defaultChannelGateway → springChannelRegistry → 渠道插件 → PaymentResultPort
    → paymentCallbackService → paymentResultProcessor`。环上每条边都是设计要求的
    （Payment→Channel 是正向边界 FR-007；Channel→`PaymentResultPort` 是唯一允许的反向入向端口 FR-012 / INV-2），
    故**不能靠删边消除**，只能在装配期把「用到才解析」的那段延后：`PaymentResultProcessor` 只在运行时
    （`applyAndNotify`）用门面，装配期用不到 ⇒ 生产主构造的 `channelGateway` 参数加 `@Lazy`，
    **不改变任何运行语义**。处置与 `RefundResultProcessor` 对 `PaymentRefundGateway` 的 `@Lazy` 同因同法。
    实测：未加 `@Lazy` 时 20 个 `@SpringBootTest` 用例全部 `BeanCurrentlyInCreationException` 失败。
  - **生产改动半径（19 个文件）**：渠道侧 3 个——`ChannelOrderService`（默认方法）、
    `port/ChannelGateway`（门面方法）、`DefaultChannelGateway`（实现）；
    支付侧 16 个——`PaymentResultProcessor`、`PaymentResultApplier`、`PaymentPersistence`、
    `PaymentCallbackService`、`PaymentUnknownResolutionService`、`port/DefaultPaymentResultPort`、
    `refund/RefundResultProcessor`、`refund/RefundRpcCallbackService`、`refund/RefundAttemptSettlementGateway`、
    `refund/RefundApplicationService`、`refund/RefundUnknownQueryScheduler`、`RefundAttemptSettlementService`、
    `reliability/ChannelQueryService`、`infra/client/LocalRefundAttemptSettlementGateway`、
    `api/PaymentController`、`api/dto/ResolveRequest`（`toResult()` → `toStatus()`）。
    删除 `ChannelResult` 在 Payment 侧的全部 import。
  - **刻意保留到 T18 的项（登记在案）**：`PaymentRefundService` 的 `TODO(T18)`；
    `RefundUnknownQueryScheduler` / `ChannelQueryService` 里 `channelGateway.query(...)` 的**出向**契约
    （`ChannelQueryCommand/Snapshot`、`ChannelRefundCommand/Receipt` 口径迁移）；`RefundFactsService` /
    `PaymentFactsService` 对 `ChannelOrderRepository`（channel.domain）的直接依赖——三者都属 T18
    「退款 / UNKNOWN 查询 / 事实抽取」的口径迁移范围，本轮只做**入向结果**。
  - **测试适配（18 个文件，既有断言语义逐条保留、零断言放宽）**：三类机械模式——
    ① `new PaymentResultProcessor(payments, attempts, order)` → 传入 `ChannelGateway`
    （`PaymentTestStack` 新增 `gateway` 字段：`new DefaultChannelGateway(null, null, null, attempts, fastRetryPolicy())`，
    无注册表因为收敛只需渠道单服务；`PaymentMetricsTest` / `TerminalConflictTest` / `ReliabilityMetricsTest` /
    `ChannelQueryTest` 各自装配，`ReliabilityMetricsTest` 用**独立**门面避免与扣款路径夹具互扰）；
    ② `applyAndNotify` / `handleCallback` / `resolve` / `convergeRefundAttempt` / `handleChannelCallback` /
    `convergeToTerminal` 的实参按新形状展开（`ChannelResult.success(r)` → `SUCCESS, r, null`；
    `businessFailure(r, reason)` → `FAILURE, r, reason`；`businessUnknown(reason)` → `UNKNOWN, null, reason`）；
    ③ `ChannelCallbackSecurityTest` 的 Mockito `verify` 由 2 参改 4 参，`ArgumentCaptor` 拆成
    「状态 + 渠道引用」两个（原「body 可重复读」的结构性断言**加强**为同时钉住状态与引用）。
    `PaymentCallbackPathParityTest` 的 `@DisplayName` / 注释里对 `ChannelResult` 的指称改为
    「渠道三档结论」（测试已不再引用该类型，文字随之对齐）。
  - **验证**：`payment-service` **542 / 0F / 0E / 0 skipped**（surefire XML 计数口径）；
    全仓 `./mvnw -B clean test` = **18/18 模块 BUILD SUCCESS / 1172 用例 / 0F / 0E / 0 skipped**
    —— 与 T15 / T16 后基线**逐位相同**，零回归。唯一 `[ERROR]` 行仍是已知环境噪声
    （`Surefire is going to kill self fork JVM`）。
- [x] T18 `payment/application/`、`payment/infra/`：迁移退款、UNKNOWN 查询/重试、限额、挂账重放、MQ、Feign 和配置；所有渠道调用经 ChannelGateway。依赖：T16/T17。追溯：FR-003/012，INV-005/006/007。
  - **目标（本 Task 的真实增量）**：T16 已把 `pay` 一条链下沉进网关，T17 已统一**入向**结果口径。
    T18 的增量是**出向**契约迁移与**旁路包收拢**——而这两件事在实施中被判定为**同一件事**：
    `payment/application` 里有 8 个类直接持有 `channel.domain.ChannelOrderRepository`（读渠道单、
    写退款尝试行），违反 INV-003。要把它们挪进四层，必须先把「读渠道单事实」变成门面能力；
    否则挪包只是把违规换一个位置。故拆为两批提交，语义上不可分。
  - **① 出向退款/查询契约迁移到 common-dto（commit `d1ece94`）**
    - `ChannelGateway#refund/query` 由「渠道域内部件入参」（`RefundRequest` / `QueryStatusRequest`）
      改为 common-dto 契约（`ChannelRefundCommand` / `ChannelQueryCommand` →
      `ChannelRefundReceipt` / `ChannelQuerySnapshot`），并保留 2 个单参 default 方法。
    - `DefaultChannelGateway` 内做**薄委托 + 契约翻译**：插件看到的仍是渠道域内部件
      （INV-009 插件接口零变化）；`toQuerySnapshot` 的金额/币种恒 `null`（契约本就不承诺）。
    - 三个调用点迁移：`ChannelQueryService`、`RefundUnknownQueryScheduler`、`PaymentRefundService`。
      `RecordedTarget` 增第 4 分量 `channelNo`；`ChannelQuerySnapshot.status` 是
      `ChannelPayStatus`，退款查询侧按**枚举值**映射到 `ChannelRefundStatus`——唯一需要跨口径翻译的调用点。
    - `ChannelOrderService` 新增默认方法 `recordRefundAttempt(..., ChannelRefundStatus, ...)`
      承接跨域口径：生产实现与内存桩**零改动**。
    - 顺带修正既有缺陷（登记在案）：`PaymentRefundService` 补 `effective.getChannelReference()`
      （spec 030 / FR-106）与 `receipt.channelTransactionId()` 回填。
    - 断言影响：仅 `ChannelGatewayTest` 2 个用例改说 common-dto（`ChannelRefundCommand` 用完整
      10 参构造），断言语义逐字保留。
  - **② 渠道单事实经门面回带 + 旁路包收进双域四层（commit `c651709`）**
    - **新增 2 个 common-dto 契约**：`ChannelTarget`（渠道单事实载体：渠道单号/支付单号/渠道码/
      渠道引用/发起时间/落库模态，六者同源取自同一条渠道单行）；`ChannelRouteContext`
      （从 `channel.application.RouteContext` **改名迁入**，字段与 `auto()` / `hasRequestedCode()`
      逐字保留、行为零变化，旧类删除）。
    - **门面扩充 8 个方法**（选择规则与 INV 依据写入各自 javadoc）：`recordedPayTarget` /
      `effectivePayTarget` / `recordedRefundTarget` / `succeededRefundTarget` / `channelOrderTarget` /
      `recordedPayChannelReferences` / `recordRefundChannel` / `convergeRefundChannel`。
    - **`RefundChannelConvergence` 迁域**：`payment.application.RefundAttemptSettlementService`
      → `channel.application.RefundChannelConvergence`（静态无状态，依赖只有 `ChannelOrderService`）。
      判据：「在渠道单里找出本次结果对应的那一行并收敛」100% 是**渠道单语义**——匹配规则、
      未收敛态集合、回填渠道引用的时机，没有一条与资金动作域有关；它原先落在 `payment.application`
      只因 `channel_orders` 曾被当作「支付单的附属记录」。同时删除 payment 侧自造的
      `RefundAttemptSettlementGateway` + `LocalRefundAttemptSettlementGateway`（含 `@Component`）。
    - **旁路包四层落点表**（28 文件 `git mv`，34 文件包声明/import 改写）：

      | 原路径 | 新路径 |
      |---|---|
      | `posting/api/PendingPostingAdminController` | `payment/api/PendingPostingAdminController` |
      | `posting/application/*`（5 个） | `payment/application/posting/*` |
      | `posting/infra/*`（2 个） | `payment/infra/posting/*` |
      | `payment/mq/PaymentEventPublisher`、`PaymentMqHandlers` | `payment/application/mq/*` |
      | `payment/mq/PaymentMqConfig` | `payment/infra/mq/PaymentMqConfig` |
      | `payment/limit/application/*`（9 个） | `payment/application/limit/*` |
      | `payment/limit/infra/*`（2 个） | `payment/infra/limit/*` |
      | `payment/limit/web/LimitController` | `payment/api/LimitController` |
      | `payment/web/{ResolveAuthorizationInterceptor, InternalServiceAuthInterceptor, WebConfig}` | `payment/api/*` |
      | `payment/web/CachedBodyHttpServletRequest` | `channel/infra/CachedBodyHttpServletRequest` |
      | `channel/web/ChannelCallbackSignatureFilter` | `channel/infra/ChannelCallbackSignatureFilter` |

      新建 `channel.infra.ChannelCallbackWebConfig` 承接回调验签过滤器 + `RoutingProperties`
      （改造前挂在 `payment.api.WebConfig` 上 = **Payment 侧配置渠道域的 HTTP 入口与配置**，
      违反 ADR-0084 plan §2）；`payment.api.WebConfig` 只剩本域两个拦截器。
      `PaymentApplication.scanBasePackages` 去掉 `com.payment.posting`。空目录全部清除，
      `payment-service/src/main/java/com/payment` 下只剩 `channel` 与 `payment` 两个顶层包。
    - **装配环（本 Task 的第 2 条 `@Lazy`）**：`DefaultPaymentResultPort` 的 `ChannelGateway` 参数加
      `@Lazy`，闭合 `defaultPaymentResultPort → defaultChannelGateway → springChannelRegistry →
      alipayChannelAdapter →(setPaymentResultPort)→ defaultPaymentResultPort`。环上每条边都是设计要求的
      （Payment→Channel 是正向边界 FR-007；Channel→`PaymentResultPort` 是唯一允许的反向入向端口
      FR-012 / INV-2），**不能靠删边消除**，只能在装配期把「用到才解析」的那段延后
      （本类只在回调处理时用门面）。处置与 `RefundResultProcessor` 同因同法。
    - **测试适配（17 文件，既有断言语义逐条保留、零断言放宽）**：4 处 `DefaultPaymentResultPort`
      构造的 `attempts` → `PaymentTestStack.gatewayOver(attempts)`；`PaymentAutoRefundServiceTest`
      改新签名 + 门面参数 + 删掉的本地收敛实现；`RefundMetricsTest` 的 lambda 收敛桩 →
      空渠道单仓储上的门面；`ChannelGatewayTest` 补 `ChannelRouteContext` import；
      `RefundTestStack` 的 `RecordingAttemptSettlementGateway` → `RecordingChannelGateway`
      （`extends DefaultChannelGateway`，只覆写 `convergeRefundChannel`，`Call` record 逐字保留）；
      `ChannelQueryTest` / `ReliabilityMetricsTest` 的渠道码 `"mock"` → `"MOCK"`（**断言语义不变**：
      `requireRegistered` 先验校验要求事实一致，改造前靠 `fallbackChannelCode.toUpperCase()` 隐式对齐，
      现在改为事实对齐）。
    - 可见性放宽（登记在案）：`PaymentMqHandlers#onOrderCancelled` / `paymentSucceededChecker` /
      `refundResultChecker` 由包级私有放宽为 `public`（装配点从同包变为跨 `application.mq` / `infra.mq` 两层）。
  - **③ 装配环 `@Lazy` 全面排查（实证，非推理）**：对全仓 4 个 `@Lazy` 注入点逐个「摘掉 → 跑
    `PaymentApplicationTests.contextLoads` → 还原」，结果**全部 NECESSARY**——每个摘掉都复现
    `BeanCurrentlyInCreationException: Error creating bean with name 'defaultChannelGateway'`：
    `DefaultPaymentResultPort#channelGateway`（本次新增）、`PaymentResultProcessor#channelGateway`、
    `RefundResultProcessor#channelGateway`、`RefundResultProcessor#paymentRefundGateway`。
    即：4 个 `@Lazy` 构成**最小必要集**，无冗余、无遗漏。
    （排查脚本本身踩到本仓已知坑：`-pl payment-service` 不带 `-am` ⇒ 从本地仓库解析到旧
    `common-dto` ⇒ `cannot find symbol` 假错，会误判为「非装配环」；已加 `-am` 后结论才成立。）
  - **④ 死代码清理**：`PaymentRefundService` 的 `resolveEffectiveChannelCode` / `findEffectiveAttempt` /
    `recordRefundChannelAttempt`、`ChannelQueryService` 的 `fallbackChannelCode` 与内联 `RecordedTarget`、
    `RefundUnknownQueryScheduler` 的 `attemptRepository`、`RefundApplicationService` 的死 import
    `com.payment.channel.application.ChannelResult` 全部删除。对本次改写的 15 个文件做
    「未使用 import」扫描，零命中。
  - **验证**：`payment-service` **78 文件 / 542 用例 / 0F / 0E / 0 skipped**（surefire XML 计数口径）；
    全仓 `./mvnw -B clean test` = **18/18 模块 BUILD SUCCESS / 1172 用例 / 0F / 0E / 0 skipped**
    —— 与 T17 后基线**逐位相同**，零回归。唯一 `[ERROR]` 行仍是已知环境噪声
    （`Surefire is going to kill self fork JVM`）。
  - **登记在案（本次未动，属 T25 / T27）**：① `deployment/architecture-tests/ServiceBoundaryTest` 的
    `LEGACY_GATEWAY_TO_PAYMENT_DEPENDENCIES` 白名单条目
    `com.payment.channel.web.ChannelCallbackSignatureFilter` 已成**死条目**（该类迁到 `channel.infra`
    后不再依赖 `payment.web`，反向依赖已彻底消失）；`FORBIDDEN_PAYMENT_LAYERS` 里的
    `com.payment.payment.web..` 亦已无对应包。② `docs/adr/0073-channel-routing.md`、
    `docs/adr/0076-*.md`、`docs/architecture/diagrams/04-payment-flow.puml/.svg` 中 `RouteContext`
    旧名需改为 `ChannelRouteContext`（本次仅类名 + 包名迁移，行为零变化）。
- [x] T19 `payment/api/`：重建支付、退款、查询、显式 resolve 和事实端点；每 Controller 调单一 facade。依赖：T16/T18。追溯：FR-009/011，INV-010。
  - **目标（本 Task 的真实增量）**：把 `payment/api` 收敛为「**每 Controller 只调一个 facade**」的
    单一入口层。改造前的问题不是路径难看，而是 **Controller 直接持有 Repository/Mapper**
    （违反 FR-009 / SC-009），以及同一业务面被 3 个 Controller 切碎（`RefundController` /
    `PaymentRefundCommandController` / `RefundRpcController`）。本 Task 同时落地 ADR-0084 决策 3
    的权威端点表与 migration-map 的 B1/B2/B4/B7/B8/B9 定案。
  - **端点重建（ADR-0084 决策 3 权威表）**：
    - `PaymentController`（`@RequestMapping("/api/payments")`）四条：
      `POST /api/payments`（201）、`GET /api/payments/{paymentNo}`、`GET /api/payments?transactionNo=`、
      `POST /api/payments/{paymentNo}/resolve`。查询两条走同一 facade 的两个入参口径
      （`queryPayment(paymentNo, null)` / `queryPayment(null, transactionNo)`）。
      **MUST NOT 建转发/别名/`@Deprecated` 兼容层** —— 旧 `POST /payments/pay` 直接消失。
    - `RefundController`：**三合一**，去类级 `@RequestMapping`，方法自带完整路径 ——
      `POST /api/payments/{paymentNo}/refunds`（201）、`GET /api/refunds/{refundNo}`、
      `POST /api/refunds/{refundNo}/resolve`（以上三者来自原 `RefundController`），
      外加 `POST /internal/payments/refund-command`（原 `PaymentRefundCommandController` 的 B3，
      **路径与契约逐字保留**：ADR-0067 TXRF/PMRF 双层互记，`order-service` 是调用方）。
      构造由 4 参收敛为 3 参 `(RefundApplicationService, RefundRpcCallbackService, PaymentAutoRefundService)`。
    - `FactsController`（新建）：合并 `ReconciliationFactsController` 的两条事实端点，
      `GET /internal/payments/confirmed-facts`（保留）+ `GET /internal/refunds/confirmed-facts`
      （**新路径**，原为 `/internal/payments/refunds/confirmed-facts`）。
  - **B1/B2/B4 删除面（3 个旧 Controller 整类删除）**：
    `PaymentRefundCommandController`（B1 `POST /internal/payments/query-amount` +
    内容并入 `RefundController` 的 B3）、`RefundRpcController`（B2 `POST /internal/payments/refund-attempt`，
    全仓零调用方零测试）、`ReconciliationFactsController`（内容并入 `FactsController`）。
    B4 `POST /internal/payments/{paymentNo}/channel-callback` 与 B5 退款回调面在 T12 已收敛到
    `POST /callbacks/channels/{channelCode}`，本次只做负向确认（本仓已无该 Controller）。
  - **Controller 去 Repository（FR-009 / SC-009 硬门禁）**：三个 Controller 改造前直接注入仓储，
    本次各抽出一个 application 服务承接：
    - `UnknownQueueController`：`PaymentRepository` → 新建 `UnknownQueueQueryService`
      （`payment/application/reliability/`），`view(Duration olderThan)` 返回
      `UnknownQueueView(int total, long oldestAgeSeconds, Map<String,Long> buckets, List<UnknownQueueItem> items)`；
      视图上限 `@Value("${payment.unknown.view-limit:100}")`。
    - `PendingPostingAdminController`：`PendingPostingRepository` → 新建 `PostingAdminService`
      （`payment/application/posting/`），`list(String status)` + `replay(String idempotencyKey)`
      返回 `ReplayOutcome(ReplayResult result, PendingPosting posting)`，枚举
      `NOT_FOUND` / `ALREADY_REPLAYED` / `DONE`；Controller 用 `switch (outcome.result())`
      映射 404 / 409 / 200。
    - `LimitController`：`UserPaymentLimitRepository` → 新建 `LimitAdminService`
      （`payment/application/limit/`），`setLimit(...)` / `removeLimit(...)`。
  - **B7 加开关**：`UnknownQueueController` 加
    `@ConditionalOnProperty(name = "payment.ops.unknown-queue.enabled", matchIfMissing = true)` ——
    **默认必须开启**（runbook 与 5 条 Prometheus 告警规则的排障入口），只提供「生产可关闭」能力。
  - **B8 路径零变化**：`/internal/limits/**` 四条（`GET|PUT /users/{userId}`、
    `GET /payments/{paymentNo}/operations`、`GET /diagnostics`）路径与契约均不动
    （ADR-0071 明确其为 ADR-0048 的显式例外），本 Task 只把 Controller 从 `payment/limit/web`
    迁至 `payment/api`（已在 T18② 完成）。
  - **B9 正名为业务单号**：`POST /internal/payments/pending-postings/{id}/replay`
    → `POST /internal/payments/pending-postings/{idempotencyKey}/replay`（ADR-0063：
    数值 `id` 不得跨 HTTP）。`PendingPosting` 的唯一业务键 = `idempotencyKey`（ADR-0077 Ledger 派生），
    实测其字符集 URL 安全 ⇒ **无需**登记 ADR-0063 例外。配套：
    `PendingPostingRepository` 新增 `findByIdempotencyKey(String)`，
    `MybatisPendingPostingRepository` 以 `Wrappers.<PendingPostingEntity>lambdaQuery()`
    实现，`PendingPostingEntity` 补 `getIdempotencyKey()`。
  - **DTO 去数值 ID**：`PaymentResponse` 去 `Long id`，`transactionId` → `transactionNo`
    （**对外命名翻译**，领域字段名不变）；`RefundResponse` 去 `Long id`；
    `PendingPostingResponse` 去 `Long id`。新建 `CreateRefundRequest`
    （`orderNo`/`userId`/`amountMinor`/`currencyCode`/`reason`/`idempotencyKey`，
    带 `@NotBlank` / `@Positive` / `@Size(min=3,max=3)`），替代原先直接吃领域 command 的入参。
  - **路径连带迁移（调用方）**：`order-service/PaymentFeignClient`
    `@PostMapping("/payments/pay")` → `@PostMapping("/api/payments")`；
    `reconciliation-service/RefundFactsFeignClient`
    `@GetMapping("/internal/payments/refunds/confirmed-facts")` → `@GetMapping("/internal/refunds/confirmed-facts")`；
    `payment/api/WebConfig` 的 resolve 拦截路径 `/payments/*/resolve` → `/api/payments/*/resolve`。
  - **既有测试断言的处置（零放宽，逐条留痕）**：
    - `PaymentControllerPayTest#queryDelegatesBothCriteria`：改调 `controller.byPaymentNo("PM-test")`
      （原调用的是已消失的单一 `query` 方法；**断言内容未变**，只是入口方法名随端点拆分而调整）。
    - `InternalServiceAuthTest`：探针 `queryAmount(paymentNo)` → `unknownQueue()`
      （`get("/internal/payments/unknown")`），`validServiceTokenPasses` 断言改为
      `jsonPath("$.total").isNumber()` + `jsonPath("$.buckets").exists()`。
      **依据（重要发现）**：spec 040 FR-016 建议的替代端点
      `GET /internal/payments/refunds/{refundNo}` **在本 Feature 已迁出 `/internal/**`**
      （现为 `GET /api/refunds/{refundNo}`）⇒ 该建议**已失效**。本测试验的是
      「内部鉴权挂点仍被注册」这一结构保证，探针 MUST 落在 `/internal/**` 之下，
      故改选 B7 的 `GET /internal/payments/unknown`。**未删测试、未改断言迎合**，
      仅更换探针端点（040 FR-016 的原意）。
  - **陈旧路径文档同步**：`RefundRepository`、`RefundResultProcessor` 的 javadoc 旧路径
    `/internal/payments/refunds/...` → `/api/refunds/...`。
  - **验证**：`./mvnw -B -q -pl payment-service -am -o compile` 与 `-o test-compile` 零 `[ERROR]`；
    `./mvnw -B -pl payment-service -am -o test` = **EXIT=0 / BUILD SUCCESS**；
    surefire XML 计数口径 `payment-service` = **78 文件 / 542 用例 / 0F / 0E / 0 skipped**
    —— 与 T18 后基线**逐位相同**，零回归。非噪声 `[ERROR]` 行 0。
  - **登记在案（本次未动，属 T21–T24）**：`deployment/mock-channel-web/.../demo.html:774`
    仍调 `GET /payment/internal/payments/refunds/{pmrf}` ⇒ 应改 `/payment/api/refunds/{pmrf}`；
    `deployment/e2e-tests/.../support/Api.java:92-94`、`:111-113`；
    `deployment/demo/start-tunnel.sh:40`、`deployment/start-all.sh:127-137`、
    `deployment/docker-compose.yml:354-366`、`deployment/start-container.sh:56-65` 的
    `PAYMENT_CHANNEL_NOTIFY_URL` 示例仍写 `/internal/channels/ALIPAY/callback`
    ⇒ 应改 `/callbacks/channels/ALIPAY`。

## 4. Schema、调用方、清理与交付

- [x] T20 `deployment/schema/`、`deployment/test-infra/`：重建 payment DDL、基线、H2/真库 replay 与开发环境清库保护。依赖：T08/T15。追溯：FR-012，INV-001/004。验收：双路径 replay，非开发环境拒绝。
  - **DDL / 基线（spec 041 口径）**：
    - `03-payment-schema.sql` + H2 镜像 `payment-service/src/test/resources/schema.sql`：
      `payments.current_attempt_id BIGINT` → `channel_no VARCHAR(32) NULL`（ADR-0063：跨域标识一律业务单号）。
    - 新建增量 `deployment/schema/041-payments-channel-no.sql`（`information_schema` 守卫 + `PREPARE`，幂等）：
      仅当缺列时 `ADD COLUMN channel_no VARCHAR(32) NULL AFTER status`；仅当存在时 `DROP COLUMN current_attempt_id`。
      **`AFTER status` 不可省**：路径 B 快照含 `ordinal_position`，增量加列不带位置会让 S_A≠S_B。
    - `041-channel-orders-rename.sql` 补步骤 ②：清理「新旧并存且旧表 0 行」的空壳 `payment_attempts`
      （非空只打提示、**拒绝**自动删除）——修正**既有**的路径 A 幂等自检红（非本次引入：第三次「全量+增量」时
      `03` 按旧名建出空壳，而 ① 因 `channel_orders` 已存在而 no-op ⇒ 新旧并存）。
    - `demo/reset.sh` 登记新脚本（漏放则存量卷 `payments` 缺 `channel_no`、多出 `current_attempt_id`，
      支付单读写全部报 `Unknown column`）；`demo/truncate-transactional.py` 新旧表名并列；
      `demo/README.md`、`fixtures/audit/audit-faults.sql` 对齐。
  - **清库保护（ADR-0084 决策 4；SC-012「非开发环境拒绝」）**：新建 `deployment/lib-destructive-guard.sh`，提供
    `guard_destructive_operation <script> [<mysql-host>]`，把决策 4 原文机器化——
    「清库工具**必须**显式要求 `APP_ENV=development` 或 `APP_ENV=test`；任一其他值、缺失值或目标库无法识别
    ⇒ **失败且零删除**（fail-closed）」。三处破坏性入口全部接入：`demo/reset.sh`、
    `demo/truncate-transactional.py`、`schema-replay.sh`；三个薄包装（`demo/run-all.sh`、`demo/start-demo.sh`、
    `release/reset-demo.sh`）在**起栈之前**先过门禁，避免跑了一半才发现没声明。
    - 口径：`APP_ENV` **缺失即拒绝**（fail-open 是被明确否掉的形态）；非 `development|test` 拒绝；
      目标主机非本地回环（`localhost/127.0.0.1/::1`）拒绝。**无逃生舱**——决策 4 未授权任何绕过。
    - CI 适配：`.github/workflows/schema.yml`（`schema-replay` job）与 `e2e.yml`（`e2e` job）
      在 **job 级**注入 `APP_ENV: test`；其余行为不变。
    - 文档同步：`demo/README.md`、`performance/README.md`、`performance/R3-distributed-verification.md`、
      `docs/operations/runbook.md` 的复位命令一律补 `APP_ENV=development`。
    - ⚠️ **顺带修正既有缺陷（登记在案）**：`deployment/release/reset-demo.sh` 原 `ROOT_DIR` 取到
      `deployment/release`，却用它拼 `$ROOT_DIR/deployment/demo/reset.sh`——该脚本此前**一直不可用**
      （实测 `No such file or directory`）。本次按「仓库根」口径取两级上级修正。
  - **验证（实测）**：`bash deployment/schema-lint.sh` = 全部通过（L-1/L-2/L-3）；
    `bash deployment/schema-replay.sh 127.0.0.1 <docker临时实例> root root`
    = **EXIT=0** / `S_A == S_A'`（幂等自检通过）/ `S_A == S_B`（双路径一致）/ **678 行**结构事实；
    结构实证：`payments` 第 10~14 列为 `attempt_seq / status / channel_no(varchar(32),YES) / failure_reason /
    query_attempts`；全库扫 `payment_attempts` **0 行**（旧表已消除）。
    守卫五口径实测：`APP_ENV` 缺失拒绝（fail-closed）/ `APP_ENV=prod` 拒绝 / `APP_ENV=development` 放行 /
    `APP_ENV=test` + 远端主机拒绝 / 三脚本（`reset.sh`、`schema-replay.sh`、`truncate-transactional.py`）
    无 `APP_ENV` 时均在**任何连接/删除之前** exit 1；三脚本 `bash -n` 通过，`truncate-transactional.py`
    `py_compile` 通过。
  - **第四道门禁（live e2e `deployment/e2e-tests/run.sh`）未跑**：按纪律「只跑单测，不起全链路」，留给 T28。
- [x] T21 `payment-service` API 契约测试：替换全部 HTTP 端点并删除旧 Controller/DTO/路径。依赖：T12/T13/T19。追溯：FR-011/013，INV-010。
  - **本 Task 的真实增量**：「替换端点」与「删除旧 Controller/DTO/路径」已在 **T19** 落地（3 个旧
    Controller 整类删除、`/payments/pay` 与 `/internal/payments/refunds/confirmed-facts` 直接消失、
    旧 DTO 去数值 ID）。T21 补的是**没有任何测试守着的那一面**：接入层的**形状**
    ——「Controller 手里握着什么」「HTTP 路径长什么样」。域内单测对此完全隐形：
    被删的三个旧 Controller 在域内单测里是绿的（重放规则、查询口径本身没变）。
  - **新建 `payment/api/PaymentApiBoundaryTest`（12 用例，全绿）**，对标 T13 的 `ChannelApiBoundaryTest`
    （同类问题、同一判据），**判据一律用反射实证而非文本 grep**（改个 import 别名不该能绕过门禁）：
    - **① 依赖面（FR-009 / SC-009，3 用例）**：6 个 Controller 的字段与构造器参数（含继承来的）
      不得出现 ① `com.payment.payment.infra..`；② `*Repository` / `*Mapper` / `*Entity`；
      ③ `com.payment.channel..`（跨域实现）。**domain 聚合不在禁止清单里**（本域领域类型允许作为
      方法签名使用），与 FR-009 的原文口径一致。
    - **② 端点表（ADR-0084 决策 3，3 用例）**：每个域 Controller 的路径集合**精确等于**权威表
      （`containsExactlyInAnyOrder` 而非 `contains`——既防漏迁，也防「顺手多加一个」）。
      支付 3 条 / 退款 4 条（含 B3 保留项）/ 事实 2 条。
    - **③ 旧端点不得残留（FR-013，2 用例）**：6 条旧路径逐一断言不存在，另加
      `noneMatch(startsWith("/internal/payments/refunds"))` 与 `noneMatch(endsWith("/channel-callback"))`
      ——覆盖 ADR-0084 决策 3 的「不创建转发 / 别名 / `@Deprecated` 兼容层」；
      并钉住 B7 的 `GET /internal/payments/unknown` 仍在册。
    - **④ 业务单号寻址（ADR-0063 / B9，1 用例）**：台账重放以 `{idempotencyKey}` 寻址，
      且全接入层 `noneMatch(contains("{id}"))`。
    - **⑤ 运维端点开关与路径零变化（B7 / B8，2 用例）**：`UnknownQueueController` 必须带
      `@ConditionalOnProperty(name="payment.ops.unknown-queue.enabled", matchIfMissing=true)`
      （**`matchIfMissing=true` 单独断言**——缺省关闭会让 runbook 与 5 条告警规则依赖的排障入口
      在生产静默消失）；`/internal/limits/**` 三条路径零变化。
    - **⑥ 重放状态映射（1 用例）**：MockMvc standalone，`NOT_FOUND → 404`、
      `ALREADY_REPLAYED → 409`、`DONE → 200`，且 409/200 响应回带 `idempotencyKey`。
  - **阳性对照（红证据取自 `git show 4c23bc2^`）**：
    - 旧 `UnknownQueueController`：`private final PaymentRepository paymentRepository;`
      ⇒ `controllersHoldNoPersistencePorts` 必红。
    - 旧 `PendingPostingAdminController`：`private final PendingPostingRepository repository;`
      + `@PostMapping("/{id}/replay")` ⇒ 依赖面与 B9 两条断言必红。
    - 旧 `LimitController`：`private final UserPaymentLimitRepository limitRepository;` ⇒ 必红。
    - 旧 `PaymentController`：类级 `@RequestMapping("/payments")` + `@PostMapping("/pay")`
      ⇒ `/payments/pay` 在册、权威端点表两条断言必红。
    即：本类在改造前**必然失败**，且失败原因正是 T19 要消除的缺陷——门禁不是空转。
  - **一处实施细节（记录，避免后人重复踩）**：`allPaths` 必须**去重**
    （`LinkedHashSet`）——`GET`/`PUT` 同路径（`/internal/limits/users/{userId}`）与
    `POST`/`GET` 同路径（`/api/payments`）会各出现两次。首轮未去重，2 条断言红；
    本类钉的是**端点集合**而非「方法数」，去重是语义正确的修法（非放宽断言）。
  - **验证**：`./mvnw -B -pl payment-service -am -o test` = **EXIT=0 / BUILD SUCCESS**；
    surefire XML 口径 `payment-service` = **79 文件 / 554 用例 / 0F / 0E / 0 skipped**
    （= T19 基线 542 + 新增 12）。唯一 `[ERROR]` 行仍是已知环境噪声
    （`Surefire is going to kill self fork JVM`）。
- [x] T22 `order-service/`、`reconciliation-service/`、`fulfillment-service/`、`entitlement-service/`：迁移 Feign/HTTP 调用方。依赖：T21。追溯：FR-011。验收：调用方契约测试。
  - **生产调用方迁移（3 条边，全部落在 T19 的同一提交里）**：
    - `order-service/infra/client/PaymentFeignClient`：`createPayment` 由
      `@PostMapping("/payments/pay")` → `@PostMapping("/api/payments")`；
      `refund` 仍打 B3 的 `/internal/payments/refund-command`（**路径与契约零变化**，ADR-0067）。
    - `reconciliation-service/infra/client/RefundFactsFeignClient`：
      `@GetMapping("/internal/payments/refunds/confirmed-facts")` →
      `@GetMapping("/internal/refunds/confirmed-facts")`。
    - `reconciliation-service/infra/client/PaymentFactsFeignClient`：**路径零变化**
      （`/internal/payments/confirmed-facts` 不在改名范围）。
  - **`fulfillment-service` / `entitlement-service` 无 payment 调用方**：按 `@FeignClient` 全仓抽取，
    fulfillment 只调 `entitlement-service`（`EntitlementFeignClient`），entitlement 无任何 Feign 客户端；
    按路径串扫描亦零命中。**本 Task 对这两个模块是「确认无待改」而非「跳过」**（登记为负向结论）。
  - **新建 2 个调用方契约测试（TDD：先红后绿）**：
    - `order-service/infra/client/PaymentFeignClientContractTest`（**3 用例**）：
      ① 反射读 `@PostMapping`，方法名 → 路径**精确等于**权威表两条；
      ② 旧路径 `/payments/pay` 与 `/payments` 不得残留；
      ③ 每个声明的 Feign 方法都必须带 `@PostMapping`（漏注解的 Feign 方法只在**启动期**才炸，
      编译与单测都不会发现）。
    - `reconciliation-service/infra/client/FactsFeignClientContractTest`（**4 用例**）：
      ① 支付事实路径零变化；② 退款事实路径已正名；③ 旧前缀
      `/internal/payments/refunds/**` 不得残留；④ 两个客户端各用独立 `contextId`
      （`paymentFactsClient` / `refundFactsClient`）——Feign 子上下文串味会让 resilience 配置互相污染。
    - **为什么必须是独立测试**：Feign 路径是**字符串注解**，改错了既不编译报错、也不让本服务任何单测变红；
      要等请求真的打到 payment-service 才 404。对账尤其危险——它是**批处理**，错了会静默少拉一整个期间的事实。
  - **顺带修正（登记在案）**：`RefundFactsFeignClient` 的类 javadoc 仍把
    `/internal/payments/refunds/**` 描述为**当前**前缀（spec 038 时期的口径），
    与代码里的 `@GetMapping` 已不一致 ⇒ 改写为 041 口径，并保留 015/P3 与 038 的历史沿革叙述。
  - **验证**：`./mvnw -B -pl order-service,reconciliation-service -am -o test` = **EXIT=0 / BUILD SUCCESS**；
    surefire XML 口径 `order-service` = **19 文件 / 76 用例 / 0F / 0E**（含新增 3）、
    `reconciliation-service` = **28 文件 / 161 用例 / 0F / 0E**（含新增 4）。
    唯一 `[ERROR]` 行仍是已知环境噪声。
- [x] T23 `deployment/mock-channel-web/`、`deployment/e2e-tests/`、`deployment/demo/`、`deployment/performance/`：迁移 API 调用、回调和演示脚本。依赖：T21。追溯：FR-011/015。
  - **为什么这一层不能漏**：deployment 是**唯一的真实调用方集合**——单测里没有任何一条会打到
    HTTP 路径，Feign 路径也只在运行时才解析。路径改错的表现是「demo 脚本 404 / 沙箱回调打不进来」，
    而 CI 全绿。本 Task 的判据是**字符串级负向扫描**（见下方复核），不是「看起来改了」。
  - **① 回调入口改名（B4/B5 的部署侧连带）**：`/internal/channels/{CODE}/callback`
    → `/callbacks/channels/{CODE}`，共 6 个文件 12 处：
    - `demo/start-tunnel.sh`（4 处：说明、回调地址、`PAYMENT_CHANNEL_NOTIFY_URL` 示例、curl 探针）
    - `demo/stripe-listen.sh`（`CALLBACK_PATH`）
    - `demo/README.md`（4 处：启动参数、隧道动线、curl 探针、沙箱动线）
    - `start-all.sh`、`start-container.sh`（缺值时的提示文案）
    - `docker-compose.yml`（`PAYMENT_CHANNEL_NOTIFY_URL` 示例）
    - **未改**：`mock-channel-web` 的两个 `*CallbackProxy` 在 T12 已改（`/callbacks/channels/MOCK`）。
  - **② payment 域端点重建的部署侧连带**（**T19 的路径一次性替换没有回头改这些**）：
    | 文件 | 旧 | 新 |
    |---|---|---|
    | `demo/scenario-payment-unknown.sh`（2 处） | `$PAYMENT_URL/payments?paymentNo=X` | `$PAYMENT_URL/api/payments/X` |
    | `demo/scenario-payment-unknown.sh`（2 处） | `$PAYMENT_URL/payments/X/resolve` | `$PAYMENT_URL/api/payments/X/resolve` |
    | `demo/scenario-refund.sh`（2 处） | `$PAYMENT_URL/payments?paymentNo=X` | `$PAYMENT_URL/api/payments/X` |
    | `demo/scenario-routing.sh`（1 处） | `$PAYMENT_URL/payments?paymentNo=$1` | `$PAYMENT_URL/api/payments/$1` |
    | `demo/traffic-gen.sh`（1 处 + 1 注释） | `${PAYMENT_URL}/payments/X/resolve` | `${PAYMENT_URL}/api/payments/X/resolve` |
    | `demo/scenario-refund.sh`（2 处） | `$PAYMENT_URL/internal/payments/refunds/X` | `$PAYMENT_URL/api/refunds/X` |
    | `demo/scenario-routing.sh`（1 处） | 同上 | 同上 |
    | `e2e-tests/support/Api.java` | `GET /payments?paymentNo=` | `GET /api/payments/{paymentNo}` |
    | `e2e-tests/support/Api.java` | `POST /payments/{ref}/resolve` | `POST /api/payments/{ref}/resolve` |
    | `e2e-tests/support/Api.java` | `GET /internal/payments/refunds/{pmrf}` | `GET /api/refunds/{pmrf}` |
    | `performance/*-loadgen.js` | `GET {REFUND_URL}/internal/payments/refunds/{pmrf}` | `GET {REFUND_URL}/api/refunds/{pmrf}` |
    | `mock-channel-web/static/demo.html` | `GET /payment/payments?paymentNo=` | `GET /payment/api/payments/` |
    | `mock-channel-web/static/demo.html` | `GET /payment/internal/payments/refunds/` | `GET /payment/api/refunds/` |
    - **未改**：`demo/scenario-*.sh` 里 `$ORDER_URL/orders/{orderNo}/payments`（order-service 端点，
      不在本 Feature 范围）；`mock-channel-web/routing.html` 与 `demo/scenario-routing.sh` 的
      `/internal/channels/**`（B6/B8 路径零变化）；`GET /internal/payments/unknown`
      与 `/internal/limits/**`（B7/B8 保留）。
  - **③ `performance/order-payment-refund-k6.js` 的两处修正（登记在案：修正既有缺陷）**：
    该脚本（k6 变体）的退款创建仍打 `POST /internal/payments/refunds` —— 这个路径
    **自 spec 038 起就没有创建映射**（`RefundController` 只有 GET / resolve / callback / facts），
    即脚本早已 404。同源的 `order-payment-refund-loadgen.js:155` 的注释**明确记录过这个缺陷并修好**，
    k6 变体被漏掉。本次按 041 权威表修正：创建 → `POST /api/payments/{paymentNo}/refunds`
    （`paymentNo` 从 body 移到路径，body 去掉 `items` 冗余字段，字段集与 `CreateRefundRequest` 对齐），
    收敛 → `POST /api/refunds/{refundNo}/resolve`。`performance/generate-chain-report.js`
    的两条阶段标签同步。
  - **④ SLO 排除路径同步（ADR-0084 X-2 的最后一处）**：`deployment/prometheus/rules/slo-recording.yml`
    - **SLO-3（资金入口可用性）**：选择器是 `job=~"order|payment", method="POST"`，**没有 uri 正向过滤**
      ⇒ 回调改名后 `/callbacks/channels/**` 的 5xx 会被算进 payment 的错误预算（**这是回归，不是遗漏**：
      旧排除 `uri!~"/internal/channels.*"` 对回调失效）。4 条表达式全部补 `|/callbacks/.*`。
    - **SLO-1/SLO-2（延迟）**：选择器是 `uri=~"/internal/.*"`，回调改名后**天然不在其中**
      ⇒ 表达式无需改，只更新文件头注释与 SLO-3 段落注释（原文「排除 /internal/channels/**」已不准确）。
    - `deployment/grafana/dashboards/payment-arch.json` 的 SLI 面板描述同步（并做 JSON 合法性校验）。
    - **未改**：`payment-alerts.yml` —— 其表达式只引用 `GET /internal/payments/unknown`（B7 路径不变）。
  - **⑤ 复核（负向扫描）**：对 `deployment/**`（排除 `target/` 与 `logs/`）扫
    `internal/payments/refunds`、`internal/channels/{CODE}/callback`、`/payments?paymentNo`、
    `/payments/pay`、`internal/payments/query-amount`、`internal/payments/refund-attempt`
    ⇒ **零命中**（唯一命中来自 `deployment/logs/payment-service.log` 的历史运行日志，
    该目录已被 `.gitignore` 的 `logs/` 忽略，非源码）。
  - **⑥ 语法与构建校验**：8 个改动 `.sh` 全部 `bash -n` 通过；3 个改动 `.js` 全部 `node --check` 通过；
    `./mvnw -B -pl deployment/e2e-tests,deployment/mock-channel-web -am -o test`
    = **EXIT=0 / BUILD SUCCESS**，非噪声 `[ERROR]` 行 0。
  - **登记在案（属 T27 活文档 sweep）**：`CHANGELOG.md`、`docs/operations/runbook.md`、
    `docs/architecture/systems/{payment,reconciliation}-service.md` 里的旧端点表述。
- [x] T24 旧源码/资源：删除旧顶层包、API、DTO、配置、兼容垫片和对应测试。依赖：T11–T23。追溯：FR-013。验收：负向 `rg` 与编译。
  - **删除本身在 T14/T15/T18/T19 已完成**（T24 是**验收 Task**，不是「再删一遍」）。
    本 Task 的实际增量是：把 migration-map §6 的删除清单**逐项机器化**成负向扫描，
    然后**修掉扫描出的真缺陷**——扫描只做「删干净了吗」，修缺陷才是交付。
  - **① 负向扫描（脚本化，活代码范围）**：覆盖 `common/**` + 9 个服务模块 + `deployment/**`
    （扩展名 `.java/.yml/.yaml/.xml/.properties/.sql/.sh/.js/.html/.py/.json`），
    排除 `target/`、`logs/`、`node_modules/`、`docs/`（历史记录型文档与活文档 sweep 属 T27）。
    24 条判据逐项输出「OK / HIT + 文件:行」。
  - **② 真·零命中的判据（12 条）**：旧包声明 `com.payment.{channelgateway,posting,refund}`、
    旧包 import、旧端点 `/payments?paymentNo=`、已删类
    `LocalRefundAttemptSettlementGateway`、`ChannelCallbackRequest` —— 全部 0。
  - **③ 逐项判定（把「HIT」分成三类）**：
    - **真残留 ⇒ 已修（本 Task 的缺陷修正，登记在案）**：
      1. **活代码 javadoc 以旧表名描述现状（6 处）**：`common-core/.../DyeContext.java`、
         `common-dto/.../{PayCredential（2 处）,ChannelRefundCommand,ChannelPayCommand,
         ChannelPayNotified,ChannelQueryCommand}.java` 里 `payment_attempts.<列>` 改为
         `channel_orders.<列>`。**这是缺陷不是措辞**：`common-dto` 是**跨域共享契约**，
         它写错表名会让下游按错误假设去读渠道单；且这 6 处描述的是**当前**落点
         （「MUST 从 … 还原」「持久化渠道标识恒为 …」），不是历史叙事。
      2. **测试夹具常量仍是旧回调路径（4 处）**：`AlipaySandboxNotifyScenarioTest`（含其
         javadoc 的「现打通用端点」表述）、`Wechat{CallbackParse,ChannelPlugin,StubServer}Test`
         的 `NOTIFY`/`NOTIFY_URL` 常量改为 `/callbacks/channels/{CODE}`。
         **断言语义零变化**：这些断言一律是**自反**形态（`capturedNotifyUrl == NOTIFY_URL`、
         `setNotifyUrl(NOTIFY)` 后回读），改常量值不改变「透传 / 透存」这一被验证命题
         ——即属于「能靠口径选择消掉的差异」，不是放宽断言。
      3. **运维告警描述指向旧寻址（1 处）**：`deployment/prometheus/rules/payment-alerts.yml`
         的 ABANDONED 台账告警写 `POST /internal/*/pending-postings/{id}/replay`；
         按 B9，payment-service 已是 `{idempotencyKey}`。改为写明 payment-service 的正确路径，
         并注明 reconciliation/settlement 仍为 `{id}`（B9 明确限定「范围只限 payment-service」）。
    - **历史叙事 ⇒ 保留（刻意不改）**：`RefundController`/`FactsController` 的
      「原 X 已并入本类」javadoc、`RefundChannelConvergence`/`ChannelOrderServices` 的
      「从 X 迁入」注释、`RefundResultProcessor` 的「改造前这里是 X」注释、
      `ChannelCallbackSecurityTest`/`ServiceBoundaryTest` 对已删 `ChannelCallbackController`
      的历史说明、`deployment/schema/*.sql` 的迁移脚本本体（旧表名是**迁移对象**）、
      `03-payment-schema.sql` + `baseline/033.sql` 按旧名建表再由 rename 脚本收敛、
      `demo/truncate-transactional.py` 新旧表名并列（清理存量卷两种形态）、
      `schema.sql` / `demo/README.md` 的「原 payment_attempts」说明。
      **判据**：文本描述的是**当时**的事实且明确标注了时点 ⇒ 历史记录，改它反而抹掉沿革。
    - **正则假阳性 ⇒ 记录**：`(?<!Channel)RouteContext` 因 `ChannelRouteContext` 的
      词尾匹配而误报；`/payments/pay`、`query-amount`、`refund-attempt`、
      `/internal/payments/refunds`、`channel-callback`、`{id}/replay` 的多数命中落在
      **负向断言**（`PaymentApiBoundaryTest` 正是断言「这些不得存在」）与历史叙事上。
  - **④ 兼容垫片**：`payment-service/src` + `common/*/src` 内**除一处**（`ParsedCallback` 的
    `@Deprecated` 兼容重载，属渠道插件 SPI 的既有形态、非本 Feature 引入）**零 `@Deprecated`**；
    转发 / 别名层零。ADR-0084 决策 3 的「MUST NOT 创建兼容层」成立。
  - **⑤ 登记在案（两处未动，各有明确归属）**：
    1. **`UnknownQueueController` 未按 §6 删除清单「并入后」执行**（偏差登记）。
       清单原文写 `UnknownQueueController（并入后）`，但：ADR-0084 决策 3 的权威端点表
       **不含** `/internal/payments/unknown`（它是 B7 明确**保留**的运维端点，非重建 API 面）；
       SC-009 的判据是「Controller 不依赖持久化/插件，单请求委托一个 application facade」
       —— 本类 T19 已改为只持 `UnknownQueueQueryService` 并**满足**该判据；
       且 B7 的验收只要求「路径保留 + 默认开启开关」。合并它需要新造一个「payment 运维 Controller」
       去同时承载 unknown 队列与 pending-postings，属**新增设计**而非删除旧物。
       ⇒ 判定为「§6 的括注被 ADR-0084 决策 3 的权威端点表取代」，保留现状并登记。
    2. **`deployment/architecture-tests/ServiceBoundaryTest` 的 2 条死条目**：
       `LEGACY_GATEWAY_TO_PAYMENT_DEPENDENCIES = "com\\.payment\\.channel\\.web\\.ChannelCallbackSignatureFilter"`
       （该类已迁 `channel.infra`，反向依赖彻底消失）与 `FORBIDDEN_PAYMENT_LAYERS` 里的
       `com.payment.payment.web..`（无对应包）；另有其 javadoc 里的旧类名 `RouteContext`。
       属 **T25**（ArchUnit 门禁 + 阳性对照）。
  - **验证**：`./mvnw -B -pl payment-service -am -o test` = **EXIT=0 / BUILD SUCCESS**，
    非噪声 `[ERROR]` 行 0。surefire XML 口径 `payment-service` 维持
    **79 文件 / 554 用例 / 0F / 0E / 0 skipped**（本 Task 只改注释与夹具常量值，未增删用例）。
- [x] ✅ T25 `deployment/architecture-tests/`：新增双域、四层、Controller、Mapper、插件目录门禁及阳性对照。依赖：T24。追溯：FR-014，INV-003/009/010。
  - **实况**：`PaymentServiceGovernanceTest`（16 用例，含 11 条故意违规阳性对照 + 夹具 `com.payment.arch.fixture..`）于 `292143e` 落地；连同 `ServiceBoundaryTest` 18、`AccountingVocabularyBoundaryTest` 2、`RpcEdgeAllowListTest` 2、`MetricsCardinalityTest` 1，架构门禁合计 **39/39 全绿**。
- [x] ✅ T26 相关 `src/test/`：补支付、退款、ChannelOrder、回调、UNKNOWN、账本、MQ、限额与并发幂等用例。依赖：T12/T17/T18/T20。追溯：FR-002–006，INV-001–008。
  - **实况**：并发幂等回归 `FundsIdempotencyConcurrencyTest`（5 用例）落地；该用例暴露 `RefundApplicationService.createRefund` 撞 `uk_refunds_idempotency_key` 后仍 `process()` / `attemptRefund()` 的真实缺口，已按 `PaymentPersistence.insertNew` 同口径修为「撞键立即回放库内退款单并结束受理」。`payment-service` **559 用例 / 0F / 0E / 0 skipped**。
- [x] ✅ T27 `docs/architecture/`、`docs/operations/`、`docs/specs/README.md`、Demo 文档：同步 L0 与运行文档。依赖：T21–T24。追溯：FR-015。验收：docs lint/链接检查。
  - **实况**：`dd86178` 完成 L0 与运行文档同步；本轮补齐 `docs/specs/README.md` / `docs/architecture/roadmap.md` 的 041 状态与 stage-05 收口条目；`deployment/docs-lint.py` **16/16 PASS**。
- [x] ✅ T28 全仓：执行 replay、架构测试、payment 测试、`mvnw clean verify`、容器 demo，在 acceptance 回填 SC-001–015。依赖：T25–T27。追溯：所有 FR/INV/SC。
  - **实况**：`schema-lint.sh` 全过；`schema-replay.sh` 在隔离 MySQL 8.0 上双路径一致（678 行结构事实，S_A == S_A' == S_B）；`./mvnw -o -B clean verify -fae` **17/17 模块 BUILD SUCCESS，1212 tests / 0F / 0E / 0 skipped**（架构 39/39、payment 559/0）；`APP_ENV=development bash deployment/demo/run-all.sh` 七场景全 PASS；`docs-lint.py` 16/16 PASS；SC-001~015 已回填 [acceptance.md](acceptance.md) §3/§6。

