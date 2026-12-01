package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.PptEventEmitter;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.processor.ProcessorExecution;
import com.mcc.webagent.processor.ProcessorUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * PPT 处理器管线编排器：
 * <ul>
 *   <li>构造期调用 {@link ProcessorUtil#processorList(String, List)} 预编译各场景的不可变降序处理器链，
 *       并立即执行 Fail-Fast 校验（每场景非空、同场景内禁止重复 {@code order}）</li>
 *   <li>运行期按 {@link PptPipelineSceneEnum} O(1) 取出已排好序的链串行驱动，遇 {@code SHORT_CIRCUIT} 短路</li>
 *   <li>仅当 {@link PptPipelineSceneEnum#isFailDeckOnError()} 为 {@code true} 时触发 {@code markDeckFailed} 兜底</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Slf4j
@Component
public class PptPipelineProcessorHelper {

    private final Map<PptPipelineSceneEnum, List<PptPipelineProcessor>> sceneChains;
    private final PptDeckManager pptDeckManager;

    public PptPipelineProcessorHelper(
            List<PptPipelineProcessor> processorList,
            PptDeckManager pptDeckManager) {
        this.pptDeckManager = pptDeckManager;
        this.sceneChains = compileAndValidate(processorList);
    }

    public PptPipelineResult execute(PptPipelineContext context) {
        if (context == null || context.getScene() == null) {
            throw BusinessException.badRequest("PPT 管线上下文与场景不能为空");
        }
        PptPipelineSceneEnum scene = context.getScene();
        List<PptPipelineProcessor> processors = sceneChains.get(scene);
        PptPipelineResult result = PptPipelineResult.empty();

        log.debug("PPT pipeline start: scene={}, deckId={}",
                scene.getCode(), context.getDeck() != null ? context.getDeck().getId() : null);

        try {
            for (PptPipelineProcessor processor : processors) {
                ProcessorExecution<PptStageOutcome> execution = ProcessorUtil.execute(context, processor);
                if (!execution.executed()) {
                    continue;
                }
                PptStageOutcome outcome = execution.result();
                String processorName = processor.getClass().getSimpleName();
                result.record(processorName, outcome);
                if (outcome != null && outcome.isShortCircuit()) {
                    log.debug("PPT pipeline short-circuited: scene={}, processor={}, reason={}",
                            scene.getCode(), processorName, outcome.reason());
                    break;
                }
            }
            result.setDeck(context.getDeck());
            log.debug("PPT pipeline end: scene={}, stages={}, shortCircuited={}",
                    scene.getCode(), result.getExecutedStages(), result.isShortCircuited());
            return result;
        } catch (Exception ex) {
            if (scene.isFailDeckOnError() && context.getDeck() != null) {
                String safeMsg = pptDeckManager.markDeckFailed(context.getDeck(), ex);
                PptEventEmitter.emitFailedFrame(context.getEventMapper(), context.getDeck(), safeMsg);
                if (ex instanceof BusinessException be) {
                    throw be;
                }
                throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "PPT 生成失败：" + safeMsg, ex);
            }
            if (ex instanceof RuntimeException re) {
                throw re;
            }
            throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR,
                    "PPT 处理失败：" + PptDeckManager.safeErrorMsg(ex), ex);
        }
    }

    private static Map<PptPipelineSceneEnum, List<PptPipelineProcessor>> compileAndValidate(
            List<PptPipelineProcessor> processorList) {
        Map<PptPipelineSceneEnum, List<PptPipelineProcessor>> chains = new EnumMap<>(PptPipelineSceneEnum.class);
        for (PptPipelineSceneEnum scene : PptPipelineSceneEnum.values()) {
            List<PptPipelineProcessor> matched = ProcessorUtil.processorList(scene.getCode(), processorList);
            if (matched.isEmpty()) {
                throw new IllegalStateException("PPT 管线场景未注册任何处理器：" + scene.getCode());
            }
            Map<Integer, String> seenOrders = new HashMap<>(matched.size());
            for (PptPipelineProcessor processor : matched) {
                int order = processor.order();
                String prev = seenOrders.putIfAbsent(order, processor.getClass().getSimpleName());
                if (prev != null) {
                    throw new IllegalStateException(
                            "PPT 管线场景 [" + scene.getCode() + "] 存在重复排序值 order=" + order
                                    + "：" + prev + " 与 " + processor.getClass().getSimpleName());
                }
            }
            chains.put(scene, matched);
        }
        return Collections.unmodifiableMap(chains);
    }
}
