package com.payment.arch.fixture;

/**
 * 阳性对照夹具（spec 041 / SC-014）：一个<b>故意放错位置</b>的 Mapper。
 *
 * <p>{@code *Mapper} 只能位于 {@code ..infra.persistence..}（FR-010：Mapper 是持久化适配器）。
 * 本类放在 {@code com.payment.arch.fixture} 下，用于证明「Mapper 位置」门禁真的会红：</p>
 * <pre>
 *   assertThatThrownBy(() -> mapperPlacementRule().check(fixtures)) ...
 * </pre>
 */
public interface MisplacedMapper {

    /** 夹具方法：没有实现，也不需要——门禁只看类型所在包与类名后缀。 */
    void selectSomething();
}
