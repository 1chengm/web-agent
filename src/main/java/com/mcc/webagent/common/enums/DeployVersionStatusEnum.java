package com.mcc.webagent.common.enums;

import java.util.Optional;

/**
 * 站点部署版本状态枚举（对应 {@code deploy_version.status}）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum DeployVersionStatusEnum {

    /**
     * 待暂存状态。
     */
    PENDING("PENDING", false),

    /**
     * 已落盘为不可变预演版本，可预览且允许发布上线。
     */
    PREVIEW("PREVIEW", true),

    /**
     * 当前正在线上提供服务的生效版本（{@code current} 指向此版本）。
     */
    ACTIVE("ACTIVE", true),

    /**
     * 构建或校验失败，不允许发布。
     */
    FAILED("FAILED", false),

    /**
     * 曾经线上生效、后被回滚替换的历史版本（仍允许再次回滚切回）。
     */
    ROLLED_BACK("ROLLED_BACK", true);

    private final String code;
    private final boolean publishable;

    DeployVersionStatusEnum(String code, boolean publishable) {
        this.code = code;
        this.publishable = publishable;
    }

    public String getCode() {
        return code;
    }

    public boolean isPublishable() {
        return publishable;
    }

    /**
     * 判断数据库持久化状态码对应的版本是否允许执行发布或回滚。
     *
     * @param raw 状态编码
     * @return 允许发布或回滚返回 {@code true}
     */
    public static boolean isPublishableStatus(String raw) {
        return fromCode(raw).map(DeployVersionStatusEnum::isPublishable).orElse(false);
    }

    /**
     * 根据持久化状态码解析部署版本状态枚举。
     *
     * @param raw 状态编码
     * @return 匹配的枚举
     */
    public static Optional<DeployVersionStatusEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        for (DeployVersionStatusEnum status : values()) {
            if (status.code.equals(raw)) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }
}
