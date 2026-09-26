package com.payment.payment.infra.persistence;

import com.payment.payment.PaymentApplication;
import com.payment.payment.infra.persistence.limit.LimitOperationEntity;
import com.payment.payment.infra.persistence.limit.LimitOperationMapper;
import com.payment.payment.infra.persistence.limit.MybatisLimitOperationRepository;
import com.payment.payment.infra.persistence.limit.MybatisLimitUsageRepository;
import com.payment.payment.infra.persistence.limit.MybatisUserPaymentLimitRepository;
import com.payment.payment.infra.persistence.limit.UserLimitUsageEntity;
import com.payment.payment.infra.persistence.limit.UserLimitUsageMapper;
import com.payment.payment.infra.persistence.limit.UserPaymentLimitEntity;
import com.payment.payment.infra.persistence.limit.UserPaymentLimitMapper;
import com.payment.payment.infra.persistence.posting.MybatisPendingPostingRepository;
import com.payment.payment.infra.persistence.posting.PendingPostingEntity;
import com.payment.payment.infra.persistence.posting.PendingPostingMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Payment 域<b>持久化适配器的归属与 MapperScan 登记</b>（spec 041 / T15 / FR-010、FR-012）。
 *
 * <h3>① 归属（与 T14 同理，行为零变化 ⇒ 必须直接读包名）</h3>
 * <p>T15 把挂账与限额的 Entity / Mapper / Repository 适配器从
 * {@code com.payment.posting.infra.persistence} 与
 * {@code com.payment.payment.limit.infra.persistence} 归入
 * {@code com.payment.payment.infra.persistence.{posting,limit}}（对齐既有的
 * {@code persistence/payment} 与 {@code persistence/refund} 子包惯例）。
 * 迁移本身不改变任何行为，所以只有读包名才能证明它发生过。</p>
 *
 * <h3>② MapperScan 登记（本类真正防的那个坑）</h3>
 * <p>{@link PaymentApplication} 是全仓<b>唯一</b>的 {@code @MapperScan} 声明点。
 * 包路径搬迁时若漏改这里，<b>编译不会报错、单测也不会红</b>——
 * 它只在 Spring 启动装配 Mapper 时炸 {@code NoSuchBeanDefinitionException}。
 * 这条注释就写在 {@code PaymentApplication} 自己身上（「漏登记不会编译报错，而是启动即…」），
 * 却一直没有测试守着它。本类把它变成一条编译期之后、启动期之前的断言。</p>
 *
 * <p>（穷尽版「{@code *Mapper} 只许出现在 {@code infra.persistence}」门禁属 T25 的 ArchUnit 规则；
 * 本类只钉 T15 自己搬动了什么，不重复造那套机器。）</p>
 */
class PaymentPersistencePlacementTest {

    private static final String PERSISTENCE_ROOT = "com.payment.payment.infra.persistence";

    @Test
    @DisplayName("挂账持久化三件套归属 infra.persistence.posting（原 com.payment.posting.infra.persistence）")
    void postingPersistenceAdaptersBelongToPaymentPersistence() {
        List<Class<?>> posting = List.of(
                PendingPostingEntity.class,
                PendingPostingMapper.class,
                MybatisPendingPostingRepository.class);

        assertThat(posting)
                .as("挂账三表与支付域同库；适配器必须与 Payment 的其余适配器同处一层（FR-010）")
                .allMatch(type -> (PERSISTENCE_ROOT + ".posting").equals(type.getPackageName()));
    }

    @Test
    @DisplayName("限额持久化九件套归属 infra.persistence.limit（原 payment/limit/infra/persistence）")
    void limitPersistenceAdaptersBelongToPaymentPersistence() {
        List<Class<?>> limit = List.of(
                UserPaymentLimitEntity.class,
                UserPaymentLimitMapper.class,
                MybatisUserPaymentLimitRepository.class,
                UserLimitUsageEntity.class,
                UserLimitUsageMapper.class,
                MybatisLimitUsageRepository.class,
                LimitOperationEntity.class,
                LimitOperationMapper.class,
                MybatisLimitOperationRepository.class);

        assertThat(limit)
                .as("旁路包 payment/limit 的持久化部分必须收进 payment/infra/persistence（FR-001 / FR-010）")
                .allMatch(type -> (PERSISTENCE_ROOT + ".limit").equals(type.getPackageName()));
    }

    @Test
    @DisplayName("MapperScan 已登记搬迁后的包（漏登记只在启动时炸 NoSuchBeanDefinitionException）")
    void mapperScanCoversRelocatedPackages() {
        MapperScan scan = PaymentApplication.class.getAnnotation(MapperScan.class);

        assertThat(scan)
                .as("PaymentApplication 是全仓唯一的 @MapperScan 声明点，注解本身不得被摘掉")
                .isNotNull();
        assertThat(scan.value())
                .as("包路径搬迁 MUST 同步改 MapperScan：漏了不会编译报错，而是启动即炸")
                .contains(PERSISTENCE_ROOT + ".posting", PERSISTENCE_ROOT + ".limit");
    }
}
