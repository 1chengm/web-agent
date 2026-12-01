package com.mcc.webagent.processor;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProcessorUtilTest {

    private record TypedStub(String name, int orderVal, String[] types, boolean accepted)
            implements PipelineProcessor<String, String>, ProcessorTypeAware {
        @Override
        public String[] type() {
            return types;
        }

        @Override
        public int order() {
            return orderVal;
        }

        @Override
        public boolean accept(String context) {
            return accepted;
        }

        @Override
        public String process(String context) {
            return name + ":" + context;
        }
    }

    private record UntypedStub(String name, int orderVal) implements PipelineProcessor<String, String> {
        @Override
        public int order() {
            return orderVal;
        }

        @Override
        public boolean accept(String context) {
            return true;
        }

        @Override
        public String process(String context) {
            return name + ":" + context;
        }
    }

    @Test
    void executeHonorsAcceptPredicateAndValidatesNonNullArguments() {
        PipelineProcessor<String, String> accepted = new TypedStub("A", 100, new String[]{"S1"}, true);
        PipelineProcessor<String, String> skipped = new TypedStub("B", 100, new String[]{"S1"}, false);

        ProcessorExecution<String> exec1 = ProcessorUtil.execute("hello", accepted);
        assertThat(exec1.executed()).isTrue();
        assertThat(exec1.result()).isEqualTo("A:hello");

        ProcessorExecution<String> exec2 = ProcessorUtil.execute("hello", skipped);
        assertThat(exec2.executed()).isFalse();
        assertThat(exec2.result()).isNull();

        assertThatThrownBy(() -> ProcessorUtil.execute(null, accepted))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.INVALID_PARAM);
        assertThatThrownBy(() -> ProcessorUtil.execute("hello", null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.INVALID_PARAM);
    }

    @Test
    void typeMatchesDefendsAgainstNullArrayEmptyArrayNullElementsAndBlankType() {
        ProcessorTypeAware nullTypes = () -> null;
        ProcessorTypeAware emptyTypes = () -> new String[0];
        ProcessorTypeAware mixedTypes = () -> new String[]{null, "SCENE_A", "SCENE_B"};

        assertThat(ProcessorUtil.typeMatches("SCENE_A", nullTypes)).isFalse();
        assertThat(ProcessorUtil.typeMatches("SCENE_A", emptyTypes)).isFalse();
        assertThat(ProcessorUtil.typeMatches("SCENE_A", null)).isFalse();
        assertThat(ProcessorUtil.typeMatches("  ", mixedTypes)).isFalse();
        assertThat(ProcessorUtil.typeMatches(null, mixedTypes)).isFalse();
        assertThat(ProcessorUtil.typeMatches("SCENE_B", mixedTypes)).isTrue();
        assertThat(ProcessorUtil.typeMatches("SCENE_C", mixedTypes)).isFalse();
    }

    @Test
    void processorListFiltersByTypeKeepsUntypedProcessorsAndSortsDescendingByOrder() {
        PipelineProcessor<String, String> pLow = new TypedStub("low", 100, new String[]{"S1"}, true);
        PipelineProcessor<String, String> pHigh = new TypedStub("high", 900, new String[]{"S1", "S2"}, true);
        PipelineProcessor<String, String> pOther = new TypedStub("other", 800, new String[]{"S2"}, true);
        PipelineProcessor<String, String> pNullType = new TypedStub("nullType", 700, null, true);
        PipelineProcessor<String, String> pUntyped = new UntypedStub("untyped", 500);

        List<PipelineProcessor<String, String>> result = ProcessorUtil.processorList(
                "S1", Arrays.asList(pLow, null, pOther, pNullType, pUntyped, pHigh));

        assertThat(result).containsExactly(pHigh, pUntyped, pLow);
    }
}
