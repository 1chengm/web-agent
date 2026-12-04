package com.mcc.webagent.service;

import com.mcc.webagent.model.param.EmailCodeSendParam;
import com.mcc.webagent.model.param.EmailCodeVerifyParam;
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
     */
    EmailCodeSendVO sendCode(EmailCodeSendParam param);

    /**
     * 通过 Redis Lua 脚本原子校验验证码哈希并在匹配时一次性消费删除；
     * 连续输错达到上限时立即删除并抛出超限异常。
     */
    void verifyAndConsume(EmailCodeVerifyParam param);
}
