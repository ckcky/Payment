package com.payment.arch.fixture;

/**
 * 阳性对照夹具（spec 041 / SC-014）：一个<b>故意违规</b>的仓储。
 *
 * <p>类名以 {@code Repository} 结尾，用于命中 Controller 门禁的禁项
 * 「Controller 不得依赖 {@code *Repository}」（FR-009 / INV-010）。</p>
 *
 * @see BadEntity 同组夹具
 */
public interface BadRepository {

    /** 故意让夹具 Controller 引用，从而制造一条真实违规。 */
    BadEntity find(String id);
}
