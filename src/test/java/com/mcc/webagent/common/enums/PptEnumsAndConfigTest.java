package com.mcc.webagent.common.enums;

import com.mcc.webagent.config.WebAgentProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PptEnumsAndConfigTest {

    @Test
    void pptModeModelSlotAndOrthogonalEnumsAreDefined() {
        assertThat(AgentModeEnum.PPT.isMvpEnabled()).isTrue();
        assertThat(AgentModeEnum.fromCode("ppt")).contains(AgentModeEnum.PPT);
        assertThat(ModelSlotEnum.PPT.getCode()).isEqualTo("ppt");
        assertThat(ArtifactKindEnum.PPT.getCode()).isEqualTo("ppt");
        assertThat(ArtifactKindEnum.PPT_FILE.getCode()).isEqualTo("ppt_file");
        assertThat(EventSourceEnum.PPT_MAKER.getCode()).isEqualTo("ppt-maker");

        assertThat(PptDeckStatusEnum.values()).extracting(PptDeckStatusEnum::getCode)
                .containsExactly("OUTLINE_DRAFT", "RUNNING", "PAUSED", "READY", "FAILED");
        assertThat(PptStageEnum.values()).extracting(PptStageEnum::getCode)
                .containsExactly("OUTLINE", "SLIDES", "IMAGES", "RENDER");
        assertThat(PptSlideStatusEnum.values()).extracting(PptSlideStatusEnum::getCode)
                .containsExactly("PENDING", "READY", "FALLBACK", "FAILED");
    }

    @Test
    void pptPropertiesHaveSafeDefaults() {
        WebAgentProperties props = new WebAgentProperties();
        assertThat(props.getPpt().getSlideConcurrency()).isGreaterThanOrEqualTo(2);
        assertThat(props.getPpt().getMaxSlideRepairAttempts()).isEqualTo(1);
        assertThat(props.getPpt().getDefaultThemeId()).isEqualTo("editorial");
        assertThat(props.getPpt().getMaxSlides()).isEqualTo(20);
    }
}
