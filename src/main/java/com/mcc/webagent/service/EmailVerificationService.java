package com.mcc.webagent.service;

import com.mcc.webagent.common.enums.MailPurposeEnum;
import com.mcc.webagent.model.vo.EmailCodeSendVO;

/**
 * 邮箱验证码发送、风控限流与原子校验消费服务接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public interface EmailVerificationService {

    /**
     * 生成 6 位随机验证码、执行冷却与按日邮箱/IP 限流、写入 Redis 哈希并调用发信策略发送邮件。
     *
     * @param purpose         业务场景（严格隔离）
     * @param normalizedEmail 已标准化（trim + lowercase）的收件人邮箱
     * @param clientIp        清洗后的客户端真实 IP
     * @return 冷却时长与有效时长视图
     */
    EmailCodeSendVO sendCode(MailPurposeEnum purpose, String normalizedEmail, String clientIp);

    /**
     * 通过 Redis Lua 脚本原子校验验证码哈希并在匹配时一次性消费删除；
     * 连续输错达到上限时立即删除并抛出超限异常。
     *
     * @param purpose         业务场景（严格隔离）
     * @param normalizedEmail 已标准化（trim + lowercase）的邮箱
     * @param rawCode         用户提交的 6 位验证码
     */
    void verifyAndConsume(MailPurposeEnum purpose, String normalizedEmail, String rawCode);
}
