package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.PptEventEmitter;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.processor.ProcessorExecution;
import com.mcc.webagent.processor.ProcessorUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * PPT 处理器管线编排器：
 * 按 {@link PptPipelineSceneEnum} 过滤并降序驱动注册处理器，遇 {@code SHORT_CIRCUIT} 短路；
 * 仅当 {@link PptPipelineSceneEnum#isFailDeckOnError()} 为 {@code true} 时触发 {@code markDeckFailed} 兜底。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PptPipelineProcessorHelper {

    private final List<PptPipelineProcessor> processorList;
    private final PptDeckManager pptDeckManager;

    public void execute(PptPipelineContext context) {
        if (context == null || context.getScene() == null) {
            throw BusinessException.badRequest("PPT 管线上下文与场景不能为空");
        }
        PptPipelineSceneEnum scene = context.getScene();
        List<PptPipelineProcessor> processors = ProcessorUtil.processorList(scene.getCode(), processorList);
        if (processors.isEmpty()) {
            throw new IllegalStateException("PPT 管线场景未注册任何处理器：" + scene.getCode());
        }

        log.debug("PPT pipeline start: scene={}, deckId={}",
                scene.getCode(), context.getDeck() != null ? context.getDeck().getId() : null);

        try {
            for (PptPipelineProcessor processor : processors) {
                ProcessorExecution<PptStageOutcome> execution = ProcessorUtil.execute(context, processor);
                if (execution.executed() && execution.result() != null && execution.result().isShortCircuit()) {
                    log.debug("PPT pipeline short-circuited: scene={}, processor={}, reason={}",
                            scene.getCode(), processor.getClass().getSimpleName(), execution.result().reason());
                    break;
                }
            }
        } catch (RuntimeException ex) {
            throw handleFailure(context, ex);
        }
    }

    private RuntimeException handleFailure(PptPipelineContext context, RuntimeException ex) {
        if (context.getScene().isFailDeckOnError() && context.getDeck() != null) {
            String safeMsg = pptDeckManager.markDeckFailed(context.getDeck(), ex);
            PptEventEmitter.emitFailedFrame(context.getEventMapper(), context.getDeck(), safeMsg);
            return ex instanceof BusinessException be
                    ? be
                    : BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "PPT 生成失败：" + safeMsg, ex);
        }
        return ex;
    }
}
