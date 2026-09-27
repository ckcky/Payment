# PaymentArch 端到端演示（Feature 011）

本目录提供一套**只编排、不伪造**的演示脚本与收银台控制台，用于现场复现支付主链与四个核心正确性场景。

> ⚠️ **验签形态说明（重要）**：渠道回调验签当前为 **ADR-0025 占位空实现**——`ChannelCallbackSignatureFilter` 恒放行，回调**不校验**签名。
> 因此「伪造签名被 403 拒绝」**在当前形态下不可演示**（点下去依旧放行），这是 ADR-0025 占位的诚实结果。
> 收银台页面里的「伪造签名」按钮仅作签名演示（用错误密钥签名），payment 侧不会拒绝。
> 若需演示签名拒绝，须先落地 ADR-0052（见 `docs/adr/0013`），届时两侧对齐 `PAYMENT_CHANNEL_SECRET`。

## 一键入口（推荐）

```bash
# 统一入口：启动 Docker 基础设施 + 本机 Java 服务 + mock-channel-web
bash deployment/demo/start-demo.sh

# 等价旧入口
bash deployment/demo/start-stack.sh
bash deployment/start-all.sh
```

这几个入口都遵循当前决策：

1. 先启动 Docker Compose 基础设施（MySQL / Redis / Prometheus / Grafana / Nacos 等）
2. 再 `./mvnw -q install -DskipTests` 构建依赖
3. 再在本机后台启动 10 个 Java 服务和 mock 收银台
4. 最后打印演示入口 URL 与日志位置

> 这是“基础设施容器化 + Java 微服务本机进程化”。
> 不做全量容器化；本项目仍保留底层 `docker compose` 入口，便于排查与调试。

### Windows / Git Bash 说明

若在 Windows 上遇到 `localhost` 代理、WSL、PATH 解析异常，优先使用：

```powershell
& "C:\Program Files\Git\bin\bash.exe" -lc "cd /c/Users/user/Desktop/GoProj/PaymentArch && bash deployment/demo/start-demo.sh"
```

这可以绕开 WSL 的 `localhost` 代理问题，并保持脚本行为一致。

## 前置条件

1. **Docker Desktop**（MySQL / Redis / Prometheus / Grafana / Nacos 容器）。本机无 Docker 时无法起栈。
2. **Maven 可用**：`deployment/start-all.sh` 用 `./mvnw` 启动各服务。若 `./mvnw` 不可用，请改用本地 Maven
   （如 `export MAVEN_CMD="mvn"` 并相应改造启动命令，或直接 `java -jar` 各服务的 fat-jar）。
3. **服务启动并开启 mock 收银台**：`bash deployment/demo/start-stack.sh`
   - 默认会 `export PAYMENT_MOCK_CASHIER_ENABLED=true`（支付走「收银台跳转」路径，响应带 `payUrl`）。
   - 默认注入演示用 `PAYMENT_ADMIN_TOKEN=demo-admin-token`（UNKNOWN 收敛端点鉴权）。
   - 启动后等待所有服务 `/actuator/health` 返回 200。

## 运行步骤

```bash
# 1) 起栈（Docker + 10 个进程）
bash deployment/demo/start-stack.sh

# 2) 复位并灌种子（重建 8 个业务 Schema + 商户/商品/SKU 种子）
#    ⚠️ APP_ENV 是必需的前置（ADR-0084 决策 4 的 fail-closed 清库门禁）：
#    缺失或非 development/test 一律拒绝且零删除。
APP_ENV=development bash deployment/demo/reset.sh   # 需 Docker（docker exec mysql）；若仅重灌数据可用 deployment/demo/seed.sh

# 3) 跑场景（每个脚本自带断言，失败即非零退出）
bash deployment/demo/scenario-happy-path.sh        # 主链：下单→收银台回调→履约/权益/记账
bash deployment/demo/scenario-routing.sh          # 渠道路由 S1~S6（spec 028：自动选路/显式优先/避开停用/拒绝改道/回原渠道）
bash deployment/demo/scenario-refund.sh           # 退款：累计不超额 + 幂等重放
bash deployment/demo/scenario-limit.sh            # 用户支付限额 L1~L7（spec 027：预占/超限409/幂等流水/TTL 惰性回收）
# 演示 UNKNOWN 需先切换支付场景为 BUSINESS_UNKNOWN：
bash deployment/demo/restart-payment.sh BUSINESS_UNKNOWN
bash deployment/demo/scenario-payment-unknown.sh  # UNKNOWN 权威收敛 + resolve 鉴权
bash deployment/demo/restart-payment.sh SUCCESS   # 切回默认成功路径
bash deployment/demo/scenario-reconciliation.sh   # 对账：跑批→差异→关闭门禁→处理→关账

# 4) 收尾
bash deployment/demo/stop-stack.sh
```

## 控制台（浏览器）

- 演示控制台：`http://localhost:8091/demo` —— 下单 → 打开收银台 → 轮询状态。
- 收银台页：`http://localhost:8091/cashier?paymentNo=...&orderNo=...`（业务单号，ADR-0063） —— 手动触发 SUCCESS / FAILURE / UNKNOWN 回调、
  连点重复回调、改金额、伪造签名（**当前形态下均放行**，见上方说明）。
- 各服务 Swagger：`http://localhost:8084/swagger-ui.html`（端口 8081~8090 同理）。
- Grafana：`http://localhost:3000`（admin/admin，内置「PaymentArch 业务指标」看板）。

## 四个场景断言点

| 场景 | 关键断言 |
| --- | --- |
| happy-path | 下单后支付为 `PROCESSING`（收银台路径）；回调后 `SUCCEEDED`；权益 `AVAILABLE` 且仅一份；账本 balanced 且分录可追溯；**重复回调幂等吸收** |
| refund | 支付 `SUCCEEDED` → 退款 `CREATED`；同幂等键重放返回同一退款；**累计超额被 409 拒（H1 防超额）** |
| routing | `GET /internal/channels` 与 `/route-preview` 快照；**不传渠道自动落 ALIPAY**（priority 最小）；显式 WECHAT 零干预；ALIPAY 置 `DOWN` 后自动绕开；显式指定 DOWN → **409 CHANNEL_UNAVAILABLE 且不落 attempt**；两渠道各自独立落库；退款回原渠道（INV-6，不因优先级改道）；`payment_routing_total` 已暴露 |
| payment-unknown | 支付 `UNKNOWN`（不猜成败落账）；无令牌 resolve 被 `403`；带令牌 resolve 收敛为 `FAILED` 终态 |
| reconciliation | 批次产生差异；**未处理差异时关闭被 400 拒（门禁）**；处理全部差异后关闭 `CLOSED` |
| audit | 注入 F1~F7 演示故障（幂等）；账证核对捕获漏记/孤儿/金额/重复/跨账 5 类差异；**未收口关批被 400 拒**；挂账（AD 单号、LP 记账）→ 调账转出 → SUSPENSE 归零 → 全部差异收口 → `CLOSED`；试算平衡 `balanced=true`；处置台账留痕 |
| limit | 设日限额 ¥150 → 首笔 ¥99 `used=9900`；第二笔 ¥99 **409 LIMIT_EXCEEDED 且 `payments` 无第二行**（INV-3）；重发回调 2 次 `CONFIRM` 恰 1 条（INV-4）；FAILED 支付 `pending` 归零；TTL 到期 `pending` 归零并出 `EXPIRED` 流水（惰性回收）；收尾清除限额配置（守 FR-025） |

## 用户支付限额演示（spec 027 / ADR-0071）

- 入口：`bash deployment/demo/scenario-limit.sh`（**默认不纳入 `run-all.sh`**——会临时设/清限额配置）。
  **live 实测（2026-09-16，容器模式）**：`EXIT=0`，58 条断言全 PASS。
- 网页版：`http://localhost:8091/demo` 左栏「用户限额」disclosure（设置 / 一键演示超限 / 清除）+
  右栏「用户限额」水位卡（日/月/年进度条 = `used` 实心 + `pending` 半透明、超限红条、最近流水）。
- **前置**：Redis（`docker-compose` 的 `redis:7`）已启动——在途占用过期索引依赖它；未启动时降级为
  保守占用（fail-open，不拦截支付）。容器模式下 payment-service 的 Redis 连接由
  `docker-compose.yml` 的 `SPRING_DATA_REDIS_HOST/PORT` 提供。
- **演示用户每轮唯一**：脚本默认用 `limit-demo-user-$RANDOM`（可 `LIMIT_USER=xxx` 覆盖）。
  原因：额度占用是支付事实的投影，**没有清空端点**，`clear_limit` 只删配置不动占用——
  固定用户名会让上一轮的在途 pending 残留进来，导致基线断言随机假红。
- **两套状态字面量别混**：渠道回调用 `SUCCESS` / **`FAILURE`** / `UNKNOWN`（渠道层
  `ChannelResult.Status`）；payment 落库状态是 `SUCCEEDED` / **`FAILED`**（`PaymentStatus`）。
  回调发 `FAILED` 会被 400 INVALID_ARGUMENT 拒收。
- **`0` = 该周期不限**（FR-020）：`set_limit` 传 0 表示**不限制**该周期，而非「额度为零」。
  造超限要用「当前占用 + 1 分」，不能用 0。
- **只有被配了额度（>0）的周期才被预占/记账**：只配日额度时，月/年周期不参与判定也不累计占用。
  演示「月周期是短板」需先给月周期配一个额度让它进入受管态。
- 断言口径：`user_limit_usage` / `limit_operations` 经 `/demo/trace?orderId=` 只读直查
  （`user_limit_usage` 按 `userId`、`limit_operations` 按 `paymentNo`）；
  某支付单的额度流水另有 `GET /internal/limits/payments/{paymentNo}/operations`。

## 渠道路由演示（spec 028 / ADR-0072、ADR-0073）

- 入口：`bash deployment/demo/scenario-routing.sh`（或经 run-all）；网页版：`http://localhost:8091/routing`（门户「渠道路由」入口）。
- **前置：payment-service 必须激活 `demo` profile**。脚本的 S3/S4 依赖 `POST /internal/channels/{channelCode}/availability`
  把渠道置 `DOWN`，该端点标注 `@Profile("demo")`，未激活时不存在（表现为 404/500）。
  容器模式已在 `docker-compose.yml` 设 `SPRING_PROFILES_ACTIVE: demo`；宿主模式经 `start-demo.sh` 同值传递。
- 该端点是**纯内存覆盖，重启即回到配置值**；`demo/reset.sh` 只重建数据库、不碰它。脚本开头有
  `⓪a 复位渠道可用性` 把四个渠道显式置回 `UP`，以避免上轮失败残留导致误报。
- **断言口径**：渠道归属一律读 `channel_orders.channel_code` **列**（经 `/demo/trace?orderId=`），
  **不以渠道引用字符串的形态为准**，也不读 `payments` 表——该表**没有** `channel_code` 列。
  （渠道单表在 spec 041 由 `payment_attempts` 正名为 `channel_orders`。）

## 审计演示（spec 017）

- 入口：`bash deployment/demo/scenario-audit.sh`（或经 run-all）。故障注入使用 `fixtures/audit/audit-faults.sql`（幂等，可重复执行；仅限本地演示库）。
- 演示控制台：`http://localhost:8091/audit` —— MOCK（内置确定性数据）/ LIVE（透传真实 `/internal/audit/**`）双模式，覆盖触发 → 差异 → 挂账 → 调账 → 复核 → 关批 → 试算平衡全流程。
- 结算门禁：审计批有未收口差异时，settlement 建批被 `BLOCK`（fail-closed）；「已挂账」视为留痕放行，结算仍可继续（分级门禁，plan §6.1）。
- `AUDIT_FULL=1 bash deployment/demo/scenario-audit.sh` 追加 ALL scope（账账科目勾稽 / 账实渠道核对 / 账表回算）。

## 消息通道演示（spec 029 / ADR-0074）

- 入口：`bash deployment/demo/scenario-mq.sh`（或经 run-all）。需 `payment-redis` 容器可访问（`docker exec payment-redis redis-cli ping`）；
  容器不可达时脚本自动降级为「只跑业务层断言」，队列/位点断言标记 SKIP 而非 FAIL。
- 六个场景（对齐 spec 029 §5）：

  | # | 场景 | 观测点 |
  |---|---|---|
  | D1 | 回滚不投递 | 失败请求后 `mq:stream:order.paid` 队列与 `mq:half:idx` 索引**均不增长**（INV-3） |
  | D2 | 崩溃回查补投 | 手工植入断言半消息 → 5s 内扫描器按真相表分派 COMMIT 补投 / ROLLBACK 仅清索引 |
  | D3 | 下游宕机自愈 | 订单 PAID 不受下游影响；消费组 `entries-read` 追平积压 |
  | D4 | 广播隔离 | `catalog` / `fulfillment` / `trace` 三组各自独立位点，一笔支付各 +1 |
  | D5 | 订单轨迹 | `GET /api/orders/{orderNo}/timeline` 返回含 traceId 的完整时序 |
  | D6 | 死信与告警 | `mq.*` 指标在位；`mq:dlq:{topic}` 长度与 Grafana 面板可见 |

- 手工排障（只读）：
  ```bash
  docker exec payment-redis redis-cli XLEN   mq:stream:order.paid
  docker exec payment-redis redis-cli XINFO GROUPS mq:stream:order.paid
  docker exec payment-redis redis-cli ZCARD  mq:half:idx
  docker exec payment-redis redis-cli XLEN   'mq:dlq:order.paid'
  ```
- 键名约定集中在 `common-redis-mq` 的 `MqKeys`：`mq:stream:{topic}` / `mq:half:{topic}:{msgId}` /
  `mq:half:idx` / `mq:dlq:{topic}` / `mq:half:checks:{topic}:{msgId}`。

## 运行环境开关：本地 mock / 支付宝沙箱（spec 030）

演示控制台 `http://localhost:8091/demo` 的「运行环境」折叠区可在两个环境间切换，**默认本地 mock**：

| 环境 | 建支付单请求 | 渠道行为 | 前置 |
|---|---|---|---|
| **本地 mock**（默认） | `channelCode=MOCK`，不带染色头 | 本地 mock 收银台，离线可演 | `PAYMENT_MOCK_CASHIER_ENABLED=true`（start-all.sh 默认已开） |
| **支付宝沙箱** | `channelCode=ALIPAY` + `X-Dye-Tag: SANDBOX` | **真实**调支付宝沙箱网关，`payUrl` 即沙箱收银台 | 见下 |

两个环境共用**同一套渠道内部契约**（spec 030 FR-101~FR-109）；染色头 `X-Dye-Tag` 只决定**协议实现**，
不参与选路、不当鉴权（FR-120 / FR-296）。切换只影响下单时用的 `channelCode` 与是否带染色头，不改任何业务语义。

### 开启支付宝沙箱环境

密钥一律 env 注入（禁硬编码 / 禁入库 / 禁明文日志，FR-290 / INV-2）。启动时带上三项必需变量：

```bash
PAYMENT_ALIPAY_SANDBOX_ENABLED=true \
PAYMENT_ALIPAY_SANDBOX_APP_ID=<沙箱应用 appId> \
PAYMENT_ALIPAY_SANDBOX_APP_PRIVATE_KEY=<应用私钥> \
PAYMENT_ALIPAY_SANDBOX_ALIPAY_PUBLIC_KEY=<支付宝公钥> \
PAYMENT_CHANNEL_NOTIFY_URL=https://<公网可达域名>/internal/channels/ALIPAY/callback \
  bash deployment/start-all.sh
```

- `enabled=true` 而任一密钥缺失 ⇒ `start-all.sh` **提前中止**，payment-service 亦会**启动期 FAIL FAST** 并列出全部缺失项（FR-134）。
- 未开启而页面染色 `SANDBOX` ⇒ 建支付单返回 **`400 INVALID_ARGUMENT`**，**绝不静默回落 mock**（FR-241 / INV-8）——
  静默回落会让「在测沙箱」成为假象。
- 可选覆盖：`PAYMENT_ALIPAY_SANDBOX_GATEWAY_URL`（默认 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`）、
  `PAYMENT_ALIPAY_SANDBOX_HTTP_TIMEOUT_MS`（默认 `10000`，**MUST < `payment.reliability.timeout`(30s)**，FR-140）。

**`PAYMENT_CHANNEL_NOTIFY_URL` 是沙箱动线的第 5 个必需项**（spec 030 FR-103 / tasks Q5「配置单值」）：

- notify 是**资金事实的唯一权威来源**，页面跳回（`returnUrl`）不承载资金事实、不得驱动支付状态；
- 未配置 ⇒ 沙箱 `charge` **直接 `400 INVALID_ARGUMENT`**（`sandbox charge requires callbackUrls.notifyUrl`），
  **不静默降级**为 mock（INV-8）；本地 mock 动线不受影响；
- 该地址**必须公网可达**——填 `localhost` 支付宝回调不到，支付会一直停 `PROCESSING`。
  本地演示用内网穿透拿到公网域名：

  ```bash
  # 推荐：ngrok 固定域名（脚本封装了下面三个本机坑）
  bash deployment/demo/start-tunnel.sh          # 前台常驻，Ctrl-C 停止
  # 固定域名 chance-eligibly-mutiny.ngrok-free.dev（NGROK_DOMAIN= 可覆盖）
  ```

  对应的 payment-service 变量：

  ```bash
  export PAYMENT_CHANNEL_NOTIFY_URL=https://chance-eligibly-mutiny.ngrok-free.dev/internal/channels/ALIPAY/callback
  export PAYMENT_CHANNEL_RETURN_URL=https://chance-eligibly-mutiny.ngrok-free.dev/cashier/return
  ```

  也可用 cloudflared（临时随机域名，每次重启都变）：

  ```bash
  cloudflared tunnel --url http://127.0.0.1:8084     # 输出 https://xxxx.trycloudflare.com
  ```

  **⚠️ 隧道三个本机坑（全部实测踩过）**：

  1. **必须清代理变量**：ngrok 免费版把「agent 走 http/s 代理」当付费功能，检测到 `http_proxy`
     直接失败 `ERR_NGROK_9009`。`start-tunnel.sh` 已 `unset`。
  2. **必须前台阻塞运行，不能 `nohup ... &`**：本机沙箱会在命令结束时回收子进程，
     后台化的 ngrok 会被静默杀掉——**表现为隧道「启动成功」但公网立刻返回
     `ERR_NGROK_3200`（endpoint offline）**。判断依据：本地 `127.0.0.1:4040/api/tunnels`
     有隧道，但公网域名返回 ngrok 的 404 页。
  3. ngrok 3.39 起 `--domain` 已废弃，用 `--url`。

  **验证隧道真通**（返回 `403 signature verification failed` 就是通了——空报文验签必然失败，这是对的）：
  ⚠️ 但它**不能证明「验签口径正确」**——空报文本来就该 403，既证明不了密钥对得上，
  也证明不了待签串拼装正确。2026-09-20 的 F3 缺陷（真实回调 100% 验签失败）**正是被这个 403 掩盖了一整轮**。
  **判据必须是一条真实的渠道报文**（见 `acceptance.md` §3.2.1）。

  ```bash
  curl -s --noproxy '*' -X POST -d 'out_trade_no=probe' \
    https://chance-eligibly-mutiny.ngrok-free.dev/internal/channels/ALIPAY/callback
  ```

  ⚠️ 探针**必须带 `-d`（或显式 `Content-Type: application/x-www-form-urlencoded`）**。
  不带 body 时 curl 不设 Content-Type，端点的 `consumes=application/x-www-form-urlencoded`
  会在**进入方法之前**拒绝，得到 **500**（而非 403）——极易被误判成「验签有 bug」。
  同理，`ERR_NGROK_3200` 与「500」都不是 403，别把它们当成验签结论。

  **⚠️ `returnUrl` 目前指向不存在的端点**：`/cashier/return` 在 payment-service 上**没有映射**
  （实测 404）。买家付款后浏览器会跳回该地址看到 404（还会叠一层 ngrok 警告页），
  **这不代表支付失败**——`returnUrl` 不承载资金事实，以 demo 页/接口查到的支付单状态为准（FR-103）。

  ⛔ **穿透＝把 payment-service 暴露公网**，而 `/internal/**` 鉴权（ADR-0024）与 JSON 回调验签（ADR-0025）
  仍为空实现（仅本次新增的支付宝 notify 端点自带 RSA2 验签）。**只在临时演示时开启，用完即关**，
  详见 `docs/operations/runbook.md` §4.4。

### 两条动线的预期结果

- **本地 mock 动线**：下单 → 自动建 `MOCK` 支付单（无染色）→ 打开 mock 收银台 → 支付 → 回调 → 订单 `PAID`、
  履约/权益发放。全链路零外部依赖，`demo/reset.sh` 后可重复演示。
- **支付宝沙箱动线**：下单 → 建 `ALIPAY` 支付单（`X-Dye-Tag: SANDBOX`）→ `charge` 真实调 `alipay.trade.page.pay`
  拿回**自动提交表单 HTML**（`PayCredential.FORM_HTML`，⚠️ **不是 URL** —— 详见下方「沙箱收银台怎么付」）→
  浏览器打开**支付宝沙箱收银台** → 用沙箱买家账号付款 →
  支付宝异步通知打到 `POST /internal/channels/ALIPAY/callback` → 三段式校验（验签 → 渠道引用/金额/币种 → 收敛）
  通过后收敛 `SUCCEEDED`，订单 `PAID`。沙箱下单后 `charge` 阶段 payment 停 `PROCESSING`（凭证待支付，INV-6）。

### 沙箱收银台怎么付（⚠️ 踩坑高发区）

沙箱收银台（`openapi-sandbox.dl.alipaydev.com`）呈现的是**沙箱专用交易码**，**真实支付宝 App 扫不了**
（会提示无法识别 / 账户异常）。官方给出的两条官方路径：

| 路径 | 怎么做 | 前置 |
|---|---|---|
| **A. PC 端沙箱账号登录支付**（推荐，不用手机） | 在收银台页面上改用**沙箱买家账号**登录并支付 | 沙箱控制台 → 沙箱账号 → **买家**：账号 + 登录密码 + 支付密码 |
| **B. 沙箱版客户端扫码** | 用**支付宝客户端沙箱版**的「扫一扫」扫收银台二维码 | 沙箱 App **仅支持 Android**（iOS 不支持）；须用**买家账号**登录沙箱 App |

**公共约束（官方文档）**：

- 沙箱**只支持余额支付**，不支持银行卡 / 余额宝；买家账号余额可在控制台点「充值」。
- 沙箱 App 与真实支付宝 App **可共存**；务必确认 App 内处于「沙箱环境」。
- **买卖家同号**会报 `AE150003030`「系统有点儿忙，一会儿再试试」⇒ 换买家账号。
- 沙箱数据**每日凌晨重置**。
- 本项目网关默认 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`（**新沙箱**）；若 `appId`/密钥
  取自**老沙箱**，会报 `invalid-app-id` 或「系统繁忙」⇒ 到 <https://open.alipay.com/develop/sandbox/app>
  点「升级沙箱环境」并换成新沙箱的应用/网关/账号信息。

**「在哪里登录」= 收银台右半边（2026-09-20 抓真实页面核对）**：

收银台（`excashier-sandbox.dl.alipaydev.com/standard/auth.htm`）是个**两栏页**：

- **左栏**「扫码支付」= 二维码（沙箱码真实 App 扫不了，见上）；
- **右栏**「登录支付宝账户付款」= 账号密码登录区，字段**只有两个**：
  **账户名**（placeholder「手机号码/邮箱」，填买家 `xxxx@sandbox.com`）+ **支付密码**
  （页面原话「请输入账户的**支付密码**，不是登录密码」）。
  提交后进「确认付款」页（余额支付）→ 再输一次支付密码 → 完成。

⚠️ **窗口太窄就只能看见二维码**：该页 `document.body.style.minWidth = '990px'`，窄窗口下右栏被挤出可视区。
**先拉宽窗口 / 全屏**，再谈登录。

⚠️ **别用收款方账号登录**：收银台「收款方」显示的是**卖家** `xxxx@sandbox.com`（本单实测
`qcfbvf8519@sandbox.com`），拿它登录会因买卖家同号报 `AE150003030`。买家账号是**另一个** `@sandbox.com`。

> 🔧 **这条动线可用真实 Chromium 全自动化走通**（填账号 + 支付密码 → 确认付款）。
> 2026-09-20 实测一轮「建单 → 收银台 → 付款 → 回调 → 收敛 → 记账」全闭环：
> 支付单由 `UNKNOWN` 收敛 `SUCCEEDED`、订单 `PAID`、ledger 出 `PAYMENT:{paymentNo}` 借贷平衡分录。

> ⚠️ **`notify_url` 仍需公网可达**（否则支付会一直停 `PROCESSING`，INV-6）。隧道域名一变，
> 必须同步更新 `PAYMENT_CHANNEL_NOTIFY_URL` 并**重启 payment-service**，否则回调打不进来。

> 🔴 **改动 notify 验签前必读（F3，2026-09-20 实测缺陷）**：`AlipaySdkGateway.verifyNotify` **必须**用
> `AlipaySignature.rsaCheckV1`，**不能**用 `rsaCheckV2`——本 SDK 版本（`4.40.996.ALL`）里 V2 的待签串
> **保留了 `sign_type`**，而支付宝给通知签名时不含它 ⇒ 真实回调**必然 403**、支付单永远收敛不了。
> 回归测试 `AlipayNotifySignatureVerificationTest`（含「`sign_type` 参与签名必须失败」的阳性对照）
> 会拦住改回 V2 的提交。完整证据链见
> [`acceptance.md` §3.2.1](../../docs/specs/stage-05-channel-and-finance-deepening/030-channel-contract-sandbox-callback/acceptance.md)。

> 💡 **只想验证「下单 → 收银台 → 回调 → 收敛 → 记账」闭环时，不必碰沙箱**：把运行环境切回
> **本地 mock**（默认，不染色）即可 —— 零外部依赖、零手机、零公网穿透。

> 回调三段式任一段不通过即**拒绝且不改任何状态**（INV-10，验签失败 → `403`）；成功响应体**恰为纯文本 `success`**（FR-206）。


`payment.channel.mock-scenario` 是**构造期注入**的，运行期不可热切换。需要换场景时重启支付服务：

```bash
bash deployment/demo/restart-payment.sh BUSINESS_UNKNOWN   # 渠道不给结论 → UNKNOWN 路径
bash deployment/demo/restart-payment.sh SUCCESS            # 恢复默认成功路径
```

可选值：`SUCCESS` / `FAILURE` / `TIMEOUT` / `TRANSPORT_ERROR` / `BUSINESS_UNKNOWN`。
