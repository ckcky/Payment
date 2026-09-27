package com.payment.arch;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleName;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * payment-service 双域治理门禁（spec 041 / FR-014 / INV-003 / INV-009 / INV-010；SC-014）。
 *
 * <p>spec 041 把 payment-service 收敛为 <b>Payment</b> 与 <b>Channel</b> 两个对称领域、各四层。
 * 本测试把这条结构固化成构建期门禁，覆盖五组不变量：</p>
 * <ol>
 *   <li><b>双域</b>（INV-003）：Payment 只见 {@code ChannelGateway}；Channel 只见 {@code PaymentResultPort}。
 *       两侧互为白名单，任何新增的跨域 import 立即变红。</li>
 *   <li><b>四层</b>：{@code api → application → domain ← infra}；api 不得碰 infra，
 *       domain 不得碰外层，application 不得碰持久化。</li>
 *   <li><b>Controller</b>（FR-009 / INV-010）：只做入参校验、委托本域应用入口与响应转换，
 *       不得触达 Repository / Mapper / Entity / infra / 渠道域。</li>
 *   <li><b>Mapper</b>（FR-010）：{@code *Mapper} 只能位于 {@code ..infra.persistence..}，
 *       application 不得直接依赖 Mapper。</li>
 *   <li><b>插件目录</b>（FR-007 / INV-009）：渠道 SDK 只能出现在 {@code channel.infra.plugins..} 内。</li>
 * </ol>
 *
 * <h3>关于「故意违规阳性对照」（SC-014）</h3>
 * <p>本类所有规则都是否定式（{@code noClasses…should…}）。否定式规则有一个天然缺陷：
 * 「真的检查过」与「根本没匹配到任何类」都表现为通过——即<b>假绿</b>。
 * 为此每条规则都配一个<b>阳性对照</b>：把同一条规则作用于<b>必然违规的主体</b>，断言它<b>抛错</b>。
 * 主体来源有二：</p>
 * <ul>
 *   <li><b>换主体</b>：把规则换成另一个包做 {@code that()}，用生产代码里真实存在的违规
 *       （例如「渠道应用层依赖渠道领域层」）来证明禁项在 ArchUnit 依赖模型里可命中；</li>
 *   <li><b>夹具</b>：{@code com.payment.arch.fixture..} 下的自造违规类（{@code MisplacedMapper} /
 *       {@code BadController}），用于「按类名」这类无法靠换主体造假的规则。</li>
 * </ul>
 * <p>统一收敛在 {@link #everyRuleCatchesADeliberateViolation()} 里逐条断言。</p>
 *
 * <p><b>导入方式</b>：各服务经 {@code spring-boot-maven-plugin} 重打包（类在 {@code BOOT-INF/classes}），
 * 无法作为普通依赖被 import；故按目录导入 {@code payment-service/target/classes}，
 * 与 {@link ServiceBoundaryTest} 同口径。</p>
 */
class PaymentServiceGovernanceTest {

    /** 本模块自己的测试产物：阳性对照夹具所在处（{@code com.payment.arch.fixture..}）。 */
    private static final Path OWN_TEST_CLASSES = Paths.get("target", "test-classes");

    /** 渠道 SDK 的 Java 包名（注意：Maven 坐标与 Java 包名不一致，写错会静默空转）。 */
    private static final String[] CHANNEL_SDK_PACKAGES = {
            "com.alipay.api..", "com.wechat.pay.java..", "com.stripe.."
    };

    private static JavaClasses paymentService;
    private static JavaClasses fixtures;

    @BeforeAll
    static void importClasses() {
        paymentService = new ClassFileImporter()
                .importPaths(Paths.get("..", "..", "payment-service", "target", "classes"));
        fixtures = new ClassFileImporter().importPaths(OWN_TEST_CLASSES);
    }

    /**
     * 防空转门禁：否定式规则在被检主体为空时静默通过。先证明 payment 与 channel 两个域
     * 都真的被导入了（否则下面所有规则都是空转的假绿）。
     */
    @Test
    void bothDomainsMustActuallyBeImported() {
        assertThat(countIn("com.payment.payment."))
                .as("com.payment.payment.. 导入的类数量（为 0 说明 target/classes 未找到，规则会空转）")
                .isGreaterThan(20L);
        assertThat(countIn("com.payment.channel."))
                .as("com.payment.channel.. 导入的类数量（为 0 说明 target/classes 未找到，规则会空转）")
                .isGreaterThan(20L);
    }

    // =====================================================================
    // 1. 双域（INV-003）
    // =====================================================================

    /**
     * 出向：Payment 域对渠道域的访问<b>只有</b> {@code ChannelGateway} 一个入口。
     *
     * <p>{@code ChannelGateway} 是 Payment 侧唯一被允许出现的渠道域类型——它是跨域端口
     * （ADR-0084 决策 2：双向端口、跨域 DTO 入 common-dto）。除此之外渠道域的
     * 应用/领域/基础设施类型（含 {@code ChannelOrder}）一律不得出现在 Payment 侧：
     * 「Payment 不得读写 ChannelOrder」是 INV-003 的前半句。</p>
     */
    private static ArchRule outboundDomainRule(String subjectPackage) {
        return noClasses()
                .that().resideInAPackage(subjectPackage)
                .should().dependOnClassesThat(channelTypesExceptGatewayPort())
                .because("Payment 域只能经跨域端口 ChannelGateway 触达渠道域；"
                        + "直接 import 渠道域内部件（含 ChannelOrder）即 INV-003 穿透，"
                        + "渠道单的生命周期会重新泄漏回资金动作域（spec 041 / ADR-0084 决策 2）");
    }

    /**
     * 入向：Channel 域对 Payment 域的访问<b>只有</b> {@code PaymentResultPort} 一个出口。
     *
     * <p>{@code PaymentResultPort}（及其返回类型 {@code PayNotifyOutcome}）由 <b>Payment 定义</b>，
     * 渠道域必须依赖它——这正是「渠道收敛后只经该端口交付结果」成立的前提（FR-006）。
     * 除此之外渠道域不得 import Payment 的任何应用/领域/接入层类型。</p>
     */
    private static ArchRule inboundDomainRule(String subjectPackage) {
        return noClasses()
                .that().resideInAPackage(subjectPackage)
                .should().dependOnClassesThat(paymentTypesExceptResultPort())
                .because("Channel 域只能经 Payment 定义的入向端口 PaymentResultPort 交付结果；"
                        + "反向依赖 Payment 的应用/领域/接入层即边界倒置（INV-003 / FR-006）");
    }

    @Test
    void paymentMustOnlyReachChannelThroughGatewayPort() {
        outboundDomainRule("com.payment.payment..").check(paymentService);
    }

    @Test
    void channelMustOnlyReachPaymentThroughResultPort() {
        inboundDomainRule("com.payment.channel..").check(paymentService);
    }

    /** 渠道域类型（唯一豁免：跨域端口 {@code ChannelGateway}）。 */
    private static DescribedPredicate<JavaClass> channelTypesExceptGatewayPort() {
        return resideInAPackage("com.payment.channel..")
                .and(not(simpleName("ChannelGateway")))
                .as("渠道域类型（唯一豁免 channel.application.port.ChannelGateway）");
    }

    /** Payment 域类型（唯一豁免：入向端口 {@code PaymentResultPort} / {@code PayNotifyOutcome} 子树）。 */
    private static DescribedPredicate<JavaClass> paymentTypesExceptResultPort() {
        return resideInAPackage("com.payment.payment..")
                .and(not(new DescribedPredicate<>(
                        "Payment 定义的入向端口（PaymentResultPort / PayNotifyOutcome 及其嵌套类型）") {
                    @Override
                    public boolean test(JavaClass input) {
                        String name = input.getName();
                        return name.equals("com.payment.payment.application.port.PaymentResultPort")
                                || name.startsWith("com.payment.payment.application.port.PayNotifyOutcome");
                    }
                }))
                .as("Payment 域类型（唯一豁免 payment.application.port.PaymentResultPort）");
    }

    // =====================================================================
    // 2. 四层
    // =====================================================================

    /** 某层不得依赖给定包（四层规则的公共形态；{@code subject} 可换，用于阳性对照）。 */
    private static ArchRule layerRule(String subject, String because, String... forbidden) {
        return noClasses()
                .that().resideInAPackage(subject)
                .should().dependOnClassesThat().resideInAnyPackage(forbidden)
                .because(because);
    }

    private static final String[] INFRA_LAYERS = {
            "com.payment.payment.infra..", "com.payment.channel.infra.."
    };

    private static final String[] OUTER_LAYERS = {
            "com.payment.payment.api..", "com.payment.payment.application..",
            "com.payment.payment.infra..",
            "com.payment.channel.api..", "com.payment.channel.application..",
            "com.payment.channel.infra.."
    };

    private static final String[] PERSISTENCE_PACKAGES = {
            "com.payment.payment.infra.persistence..", "com.payment.channel.infra.persistence.."
    };

    private static ArchRule apiLayerRule(String subject) {
        return layerRule(subject,
                "接入层必须经应用服务进入领域；直连 infra 会绕过事务边界与状态机唯一入口"
                        + "（四层依赖方向：api → application → domain ← infra）",
                INFRA_LAYERS);
    }

    private static ArchRule domainLayerRule(String subject) {
        return layerRule(subject,
                "领域层是最内层：依赖外层（api/application/infra）会让领域被编排与持久化实现绑架，"
                        + "依赖方向必须是外层 → 领域",
                OUTER_LAYERS);
    }

    private static ArchRule applicationPersistenceRule(String subject) {
        return layerRule(subject,
                "读写必须经领域 Repository 端口进入 infra.persistence；"
                        + "应用服务直连持久化实现会让「写入口唯一」退化成「谁都能写」（FR-010 / spec 041 T15 验收项）",
                PERSISTENCE_PACKAGES);
    }

    @Test
    void apiLayerMustNotDependOnInfrastructure() {
        apiLayerRule("com.payment.payment.api..").check(paymentService);
        apiLayerRule("com.payment.channel.api..").check(paymentService);
    }

    @Test
    void domainLayerMustNotDependOnOuterLayers() {
        domainLayerRule("com.payment.payment.domain..").check(paymentService);
        domainLayerRule("com.payment.channel.domain..").check(paymentService);
    }

    /**
     * application 不得依赖 {@code infra.persistence..}（FR-010 的机器化口径）。
     *
     * <p><b>为什么不是「不得依赖 infra..」的整包禁令</b>：{@code com.payment.payment.infra.limit.LimitProperties}
     * 是一个 {@code @ConfigurationProperties} 绑定 POJO，被限额应用服务直接引用（既有形态，
     * 属登记在案的技术债）。整包禁令会为了一个配置 POJO 逼出一次无关的重构，
     * 反而掩盖真正要守的东西——<b>读写必须经领域 Repository 端口</b>。
     * 故本规则只封 {@code infra.persistence..}（持久化实现所在处），
     * 并另立一条 {@code *Mapper} 禁令（见下）把「直接依赖 Mapper」单独钉死。</p>
     */
    @Test
    void applicationLayerMustNotDependOnPersistence() {
        applicationPersistenceRule("com.payment.payment.application..").check(paymentService);
        applicationPersistenceRule("com.payment.channel.application..").check(paymentService);
    }

    // =====================================================================
    // 3. Controller（FR-009 / INV-010）
    // =====================================================================

    /**
     * Controller 的识别口径：<b>类名以 {@code Controller} 结尾</b>。
     *
     * <p><b>为什么不用注解匹配</b>：{@code @RestController} 位于 {@code spring-web}，
     * 而本模块只按目录导入各服务字节码（重打包 jar 无法作为依赖 import），
     * 注解的<b>元注解解析</b>依赖 classpath 上能取到注解类型，在本模块并不保证；
     * 按 {@code @RestController} 字面匹配又漏掉 {@code @Controller}。
     * 类名口径在此处二者等价——全仓 10 个 Controller 全部形如 {@code *Controller}，
     * 且全部位于 {@code ..api..}（另立一条规则钉住「必须在 api 层」）。
     * 它还有一个额外好处：阳性对照夹具 {@code BadController} 也能被同一谓词命中。</p>
     */
    private static DescribedPredicate<JavaClass> controllers() {
        return com.tngtech.archunit.core.domain.JavaClass.Predicates
                .simpleNameEndingWith("Controller")
                .as("Controller（类名以 Controller 结尾）");
    }

    /** 指定 api 包下的 Controller（跨域规则按域分别使用）。 */
    private static DescribedPredicate<JavaClass> controllersIn(String apiPackage) {
        return com.tngtech.archunit.core.domain.JavaClass.Predicates
                .simpleNameEndingWith("Controller")
                .and(resideInAPackage(apiPackage))
                .as("Controller（" + apiPackage + "）");
    }

    /**
     * <b>本工程</b>的持久化 Mapper：类名以 {@code Mapper} 结尾且位于 {@code com.payment..}。
     *
     * <p><b>为什么必须加 {@code com.payment..} 这一段</b>：只按类名后缀匹配会把 Jackson 的
     * {@code ObjectMapper} 一起判成违规（实测 {@code PostingPendingRecorder} 的 4 处命中，
     * 全是 JSON 序列化，与持久化无关）。限定包前缀后，第三方同名的 {@code *Mapper}
     * 一律不再命中——它们本来就不是「表的写入口」。</p>
     */
    private static DescribedPredicate<JavaClass> persistenceMappers() {
        return namedInProject("Mapper").as("本工程的持久化 Mapper");
    }

    /**
     * <b>本工程</b>的持久化实体：类名以 {@code Entity} 结尾且位于 {@code com.payment..}。
     *
     * <p>与 {@link #persistenceMappers()} 同因：只按后缀会命中 Spring 的
     * {@code ResponseEntity} / {@code HttpEntity}（实测 9 处全是 HTTP 响应包装，与持久化无关）。
     * 本工程真正的实体都叫 {@code *Entity} 且在 {@code com.payment..} 下。</p>
     */
    private static DescribedPredicate<JavaClass> persistenceEntities() {
        return namedInProject("Entity").as("本工程的持久化实体");
    }

    /** <b>本工程</b>的领域 Repository 端口/实现（同理排除第三方同名类型）。 */
    private static DescribedPredicate<JavaClass> domainRepositories() {
        return namedInProject("Repository").as("本工程的领域 Repository");
    }

    /** 「位于本工程包内 + 类名以 {@code suffix} 结尾」——避开第三方同名类型的通用形态。 */
    private static DescribedPredicate<JavaClass> namedInProject(String suffix) {
        return resideInAnyPackage("com.payment..")
                .and(com.tngtech.archunit.core.domain.JavaClass.Predicates
                        .simpleNameEndingWith(suffix));
    }

    /**
     * Controller 必须位于 {@code api} 层——四层里「接入层」是它唯一的合法落点。
     *
     * <p>本条只作用于生产代码（夹具 {@code BadController} 故意不在此列）。</p>
     */
    private static ArchRule controllerPlacementRule() {
        return classes()
                .that().haveSimpleNameEndingWith("Controller")
                .should().resideInAnyPackage(
                        "com.payment.payment.api..", "com.payment.channel.api..")
                .because("Controller 只能位于各域的 api 层；出现在别处意味着 HTTP 接入职责"
                        + "渗进了应用/领域/基础设施层（FR-009 / 四层）");
    }

    /**
     * Controller 的<b>域内</b>禁项：持久化实现 / 持久化 Mapper / Repository / Entity。
     *
     * <p>这一条对两个域的 Controller 一体适用——不论哪个域，接入层都不许触达持久化实现。</p>
     */
    private static ArchRule controllerRule() {
        return noClasses()
                .that(controllers())
                .should().dependOnClassesThat().resideInAnyPackage(INFRA_LAYERS)
                .orShould().dependOnClassesThat(persistenceMappers())
                .orShould().dependOnClassesThat(domainRepositories())
                .orShould().dependOnClassesThat(persistenceEntities())
                .because("Controller 只做 HTTP 入参校验、调用单一本域应用入口与响应转换；"
                        + "不得访问 Repository、Mapper、Entity、Plugin 或持久化实现（FR-009 / INV-010）");
    }

    /**
     * Controller 的<b>跨域</b>禁项：Channel 的 Controller 只能用渠道域，反之亦然。
     *
     * <p><b>为什么必须按域分别写</b>：渠道域的 Controller 本来就要调
     * {@code channel.application.ChannelOrderService}——那是<b>本域</b>的应用入口，是合法形态。
     * 若笼统写成「Controller 不得依赖 com.payment.channel..」，渠道域自己的 4 个 Controller
     * 全会被判违规（实测 37 处），门禁立刻变成噪声。真正要守的是<b>跨域</b>那一半。</p>
     */
    private static ArchRule controllerCrossDomainRule(String ownApiPackage,
                                                      DescribedPredicate<JavaClass> forbiddenDomain) {
        return noClasses()
                .that(controllersIn(ownApiPackage))
                .should().dependOnClassesThat(forbiddenDomain)
                .because("Controller 只调<b>本域</b>应用入口；跨域实现一律不得出现在接入层"
                        + "（FR-009 / INV-010）");
    }

    @Test
    void controllersMustNotReachPersistenceOrCrossDomainImplementations() {
        controllerRule().check(paymentService);
    }

    @Test
    void paymentControllersMustNotReachChannelDomain() {
        controllerCrossDomainRule("com.payment.payment.api..",
                resideInAPackage("com.payment.channel..")).check(paymentService);
    }

    @Test
    void channelControllersMustNotReachPaymentDomain() {
        controllerCrossDomainRule("com.payment.channel.api..",
                paymentTypesExceptResultPort()).check(paymentService);
    }

    @Test
    void controllersMustResideInApiLayer() {
        controllerPlacementRule().check(paymentService);
    }

    /** Controller 必须真的存在（防空转：一个都没有说明类名口径或导入失败）。 */
    @Test
    void controllersMustActuallyExist() {
        assertThat(paymentService.stream().filter(controllers()::test).count())
                .as("Controller 数量（为 0 说明类名口径或导入失败，Controller 门禁会空转）")
                .isGreaterThan(3L);
    }

    // =====================================================================
    // 4. Mapper（FR-010）
    // =====================================================================

    private static ArchRule mapperPlacementRule() {
        return classes()
                .that().haveSimpleNameEndingWith("Mapper")
                .should().resideInAnyPackage(
                        "com.payment.payment.infra.persistence..",
                        "com.payment.channel.infra.persistence..")
                .because("Mapper 是持久化适配器，只能位于各域的 infra.persistence..；"
                        + "散落到别处就会出现「同一个表的第二个写入口」（FR-010）");
    }

    @Test
    void mappersMustResideInPersistencePackages() {
        mapperPlacementRule().check(paymentService);
    }

    /** application 不得依赖本工程的持久化 Mapper（{@code subject} 可换，用于阳性对照）。 */
    private static ArchRule applicationMapperRule(String subject) {
        return noClasses()
                .that().resideInAPackage(subject)
                .should().dependOnClassesThat(persistenceMappers())
                .because("应用服务不得直接依赖 Mapper——读写一律经领域 Repository 端口（FR-010）");
    }

    @Test
    void applicationMustNotDependOnMappers() {
        applicationMapperRule("com.payment.payment.application..").check(paymentService);
        applicationMapperRule("com.payment.channel.application..").check(paymentService);
    }

    // =====================================================================
    // 5. 插件目录（FR-007 / INV-009 / SC-008）
    // =====================================================================

    /**
     * 渠道 SDK 只能被 {@code channel.infra.plugins..} 引用（FR-007 / INV-009）。
     *
     * <p><b>包名口径是易错点</b>：支付宝 SDK 的 Maven 坐标是 {@code com.alipay.sdk:alipay-sdk-java}，
     * 但编译出来的 Java 包是 {@code com.alipay.api}；微信是 {@code com.wechat.pay.java..}。
     * 按 Maven 坐标写会得到一条<b>恒通过的假绿门禁</b>——该类事故已在 spec 030 踩过一次，
     * 故这里额外配了阳性对照（见 {@link #sdkConfinementRuleCatchesViolations()}）。</p>
     */
    private static ArchRule sdkConfinementRule(String subjectPackage) {
        return noClasses()
                .that().resideInAPackage(subjectPackage)
                .should().dependOnClassesThat().resideInAnyPackage(CHANNEL_SDK_PACKAGES)
                .because("渠道 SDK / 签名器 / 私有报文必须被专属插件目录独占；"
                        + "泄漏到插件目录之外会让换渠道实现变成全仓扩散（FR-007 / INV-009 / SC-008）");
    }

    @Test
    void channelSdksMustBeConfinedToPluginDirectories() {
        noClasses()
                .that().resideOutsideOfPackages("com.payment.channel.infra.plugins..")
                .should().dependOnClassesThat().resideInAnyPackage(CHANNEL_SDK_PACKAGES)
                .because("渠道 SDK 只能出现在 channel.infra.plugins.. 内（FR-007 / INV-009）")
                .check(paymentService);
    }

    /** 防空转：先证明「SDK 收口主体」真实存在——{@code *SdkGateway} 至少 3 个（支付宝/微信/Stripe）。 */
    @Test
    void sdkAdaptersMustActuallyExist() {
        assertThat(paymentService.stream()
                .filter(c -> c.getSimpleName().endsWith("SdkGateway"))
                .filter(c -> c.getPackageName().startsWith("com.payment.channel.infra.plugins."))
                .count())
                .as("*SdkGateway 数量（为 0 说明插件目录或类名口径变了，SDK 收口门禁会空转）")
                .isGreaterThanOrEqualTo(3L);
    }

    // =====================================================================
    // 6. 阳性对照（SC-014）：每条规则都要能捕获故意违规
    // =====================================================================

    /**
     * 逐条证明「规则真的会红」——否则这些否定式门禁与「没检查过」无法区分（假绿）。
     *
     * <p>对照手法二选一：换一个<b>必然违规的主体</b>重跑同一条规则（用生产代码里真实存在的
     * 违规来证明禁项可命中）；或把它们作用于 {@code com.payment.arch.fixture..} 下的自造违规类。</p>
     */
    @Test
    void everyRuleCatchesADeliberateViolation() {
        // ① 双域出向：换主体为「渠道应用层」——它必然依赖渠道领域层 ⇒ 违规可命中
        assertThatThrownBy(() -> outboundDomainRule("com.payment.channel.application..").check(paymentService))
                .as("双域出向规则的阳性对照：同一规则换到渠道应用层必须报红")
                .isInstanceOf(AssertionError.class);

        // ② 双域入向：换主体为「payment 应用层」——它必然依赖 payment 领域层 ⇒ 违规可命中
        assertThatThrownBy(() -> inboundDomainRule("com.payment.payment.application..").check(paymentService))
                .as("双域入向规则的阳性对照：同一规则换到 payment 应用层必须报红")
                .isInstanceOf(AssertionError.class);

        // ③ 四层：api / domain / application 三条，换主体为「infra.persistence..」或「application..」
        //    ——它们必然触到被禁的包/类名，证明禁项在依赖模型里可命中
        assertThatThrownBy(() -> apiLayerRule("com.payment.payment.infra.persistence..").check(paymentService))
                .as("api 门禁阳性对照：同一规则换到 infra.persistence.. 必须报红")
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> domainLayerRule("com.payment.payment.application..").check(paymentService))
                .as("domain 门禁阳性对照：同一规则换到 application.. 必须报红")
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(
                () -> applicationPersistenceRule("com.payment.payment.infra.persistence..").check(paymentService))
                .as("application 门禁阳性对照：同一规则换到 infra.persistence.. 必须报红")
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(
                () -> applicationMapperRule("com.payment.payment.infra.persistence..").check(paymentService))
                .as("Mapper 禁令阳性对照：infra.persistence.. 确实依赖 *Mapper，必须报红")
                .isInstanceOf(AssertionError.class);

        // ④ Controller：① 换主体为自造夹具（持 Repository / Entity）；② 位置规则同样被夹具触发
        assertThatThrownBy(() -> controllerRule().check(fixtures))
                .as("Controller 门禁阳性对照：BadController 持 BadRepository/BadEntity 必须报红")
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> controllerPlacementRule().check(fixtures))
                .as("Controller 位置门禁阳性对照：BadController 不在 api.. 必须报红")
                .isInstanceOf(AssertionError.class);
        // 跨域规则：把「渠道 Controller 不得依赖渠道域」当作必然违规的主体来跑
        assertThatThrownBy(() -> controllerCrossDomainRule("com.payment.channel.api..",
                resideInAPackage("com.payment.channel..")).check(paymentService))
                .as("Controller 跨域门禁阳性对照：渠道 Controller 必然调本域应用服务，换成本域即报红")
                .isInstanceOf(AssertionError.class);

        // ⑤ Mapper 位置：作用于自造的 MisplacedMapper（不在 infra.persistence 下）
        assertThatThrownBy(() -> mapperPlacementRule().check(fixtures))
                .as("Mapper 位置门禁阳性对照：MisplacedMapper 不在 infra.persistence.. 必须报红")
                .isInstanceOf(AssertionError.class);

        // ⑥ SDK 收口：换主体为「插件目录内」——AlipaySdkGateway 等必然依赖 SDK ⇒ 包名可命中
        assertThatThrownBy(() -> sdkConfinementRule("com.payment.channel.infra.plugins..").check(paymentService))
                .as("SDK 收口门禁阳性对照：插件目录内的类确实依赖 SDK，包名匹配必须命中")
                .isInstanceOf(AssertionError.class);
    }

    private static long countIn(String packagePrefix) {
        return paymentService.stream()
                .filter(c -> c.getPackageName().startsWith(packagePrefix))
                .count();
    }
}
