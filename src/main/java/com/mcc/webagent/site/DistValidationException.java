package com.mcc.webagent.site;

import java.util.List;

/**
 * 静态站点 dist 产物安全与完整性校验失败异常。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public class DistValidationException extends RuntimeException {

    /**
     * 校验失败明细列表。
     */
    private final List<String> errors;

    public DistValidationException(List<String> errors) {
        super("Dist validation failed: " + String.join("; ", errors));
        this.errors = List.copyOf(errors);
    }

    public List<String> getErrors() {
        return errors;
    }
}
