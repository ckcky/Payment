package com.payment.arch.fixture;

import org.springframework.stereotype.Controller;

/**
 * 阳性对照夹具（spec 041 / SC-014）：一个<b>故意违规</b>的 Controller。
 *
 * <p>它直接持有 {@link BadRepository} 与 {@link BadEntity}——正是 FR-009 明令禁止的形态
 * （「Controller 不得访问 Repository、Mapper、Entity、Plugin 或跨域实现」）。
 * 生产代码里已经不存在这种写法，因此只能靠夹具来证明门禁<b>会红</b>：</p>
 * <pre>
 *   assertThatThrownBy(() -> controllerRule().check(fixtures)) ...
 * </pre>
 *
 * <p><b>为什么用 {@code @Controller} 而不是 {@code @RestController}</b>：前者位于
 * {@code spring-context}（必在测试 classpath 上），后者位于 {@code spring-web}
 * （仅作为传递依赖存在，未必解析得到）。门禁的 {@code controllers()} 谓词两者都认，
 * 因此对「Controller 形态」的覆盖完全等价，但夹具的编译期依赖更少、更稳。</p>
 */
@Controller
public class BadController {

    private final BadRepository repository;

    public BadController(BadRepository repository) {
        this.repository = repository;
    }

    /** 故意直连持久化：真实代码里这会绕过事务边界与状态机唯一入口。 */
    public BadEntity get(String id) {
        return repository.find(id);
    }
}
