package com.payment.arch.fixture;

/**
 * 阳性对照夹具（spec 041 / SC-014）：一个<b>故意违规</b>的持久化实体。
 *
 * <p>它不参与任何业务逻辑，也不被任何生产代码引用；存在的唯一目的是让
 * {@code PaymentServiceGovernanceTest} 的 Controller / Mapper 门禁能被证明「真的会红」——
 * 否定式 ArchUnit 规则在没有命中目标时与「没检查过」无法区分（假绿）。</p>
 *
 * <p>类名以 {@code Entity} 结尾，即可命中 Controller 门禁的禁项
 * 「不得依赖 {@code *Entity}」。放在 {@code com.payment.arch.fixture} 包下，
 * 确保它只出现在<b>夹具</b>导入集里，不会被生产规则误伤。</p>
 */
public class BadEntity {

    private String id;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }
}
