package com.payment.payment;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * payment-service（Feature 015 / P3 合并）：支付域 + 渠道网关域单体部署。
 * 扫描范围同时覆盖 com.payment.payment 与 com.payment.channel
 * （spec 038：渠道网关域独立顶层包；spec 041 / T18：原 com.payment.posting 旁路包已并入
 * com.payment.payment，无需单独登记）。
 */
@SpringBootApplication(scanBasePackages = {"com.payment.payment", "com.payment.channel"})
@EnableFeignClients(basePackages = {"com.payment.payment", "com.payment.channel"})
@EnableScheduling
@MapperScan({"com.payment.payment.infra.persistence", "com.payment.payment.infra.persistence.refund",
        // spec 027 / ADR-0071：限额子域三表 Mapper 与支付域同库，须一并扫描
        "com.payment.payment.infra.persistence.limit",
        // spec 034：出站失败台账 pending_postings Mapper
        "com.payment.payment.infra.persistence.posting",
        // spec 041：渠道单 channel_orders 的 Mapper（随 ChannelOrder 从 payment 域迁入渠道网关域，
        // 包路径从 com.payment.payment.infra.persistence.attempt 变为本包）。
        // ⚠️ 顶层包新增/搬迁时**MUST**在此登记：漏登记不会编译报错，而是启动即
        // NoSuchBeanDefinitionException: ChannelOrderMapper（本类是全仓唯一 MapperScan 声明点）。
        "com.payment.channel.infra.persistence"})
public class PaymentApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentApplication.class, args);
    }
}
