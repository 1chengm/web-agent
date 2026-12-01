package com.mcc.webagent.agent.mode;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 多模式处理器注册表，按 {@link AgentModeEnum} 路由至对应模式实现。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class AgentModeRegistry {

    private final Map<AgentModeEnum, AgentModeHandler> handlers = new EnumMap<>(AgentModeEnum.class);

    public AgentModeRegistry(List<AgentModeHandler> handlerList) {
        if (handlerList != null) {
            for (AgentModeHandler handler : handlerList) {
                if (handler == null || handler.mode() == null) {
                    continue;
                }
                AgentModeHandler previous = handlers.put(handler.mode(), handler);
                if (previous != null) {
                    throw new IllegalStateException(
                            "检测到重复的 AgentModeHandler mode=" + handler.mode() + "："
                                    + previous.getClass().getSimpleName() + " 与 "
                                    + handler.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * 获取指定模式的处理器，未落地模式抛出 501 异常。
     *
     * @param mode 交互模式枚举
     * @return 对应模式处理器
     */
    public AgentModeHandler requireHandler(AgentModeEnum mode) {
        AgentModeHandler handler = handlers.get(mode);
        if (handler == null) {
            throw BusinessException.notImplemented("该模式暂未实现：" + mode.getCode());
        }
        return handler;
    }

    /**
     * 查找指定模式的处理器。
     *
     * @param mode 交互模式枚举
     * @return 处理器 Optional
     */
    public Optional<AgentModeHandler> findHandler(AgentModeEnum mode) {
        return Optional.ofNullable(handlers.get(mode));
    }
}
