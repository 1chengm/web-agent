package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.strategy.sandbox.DockerSandboxStrategy;
import com.mcc.webagent.common.enums.DeployVersionStatusEnum;
import com.mcc.webagent.common.enums.ModelProviderEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.strategy.site.WindowsCopyLinkStrategy;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 轮次游标解析、沙箱白名单隔离、枚举状态辅助、属性拷贝与 OpenAI 槽位装配单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class TurnServiceCursorAndSandboxTest {

    @Test
    void parsesSseCursorsAndRejectsInvalidValues() {
        assertThat(TurnServiceImpl.parseCursor(null, null)).isZero();
        assertThat(TurnServiceImpl.parseCursor("5", null)).isEqualTo(5);
        assertThat(TurnServiceImpl.parseCursor(null, "3")).isEqualTo(3);
        assertThat(TurnServiceImpl.parseCursor("5", "8")).isEqualTo(8);

        assertThatThrownBy(() -> TurnServiceImpl.parseCursor("not-an-int", null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> TurnServiceImpl.parseCursor(null, "-5"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void sandboxEnvAllowListStripsSecretsAndNodeEnvProduction() {
        WebAgentProperties props = new WebAgentProperties();
        Map<String, String> configured = new LinkedHashMap<>(8);
        configured.put("CI", "1");
        configured.put("NODE_ENV", "production");
        configured.put("DASHSCOPE_API_KEY", "sk-leak");
        configured.put("OPENAI-API", "sk-openai-leak");
        configured.put("SPRING_DATASOURCE_PASSWORD", "dbpass");
        configured.put("CUSTOM_SAFE_FLAG", "yes");
        props.getSandbox().setEnv(configured);

        DockerSandboxStrategy dockerStrategy = new DockerSandboxStrategy(props);
        Map<String, String> env = dockerStrategy.buildAllowListedEnv();

        assertThat(env).containsEntry("CI", "1").containsEntry("CUSTOM_SAFE_FLAG", "yes");
        assertThat(env).doesNotContainKeys("NODE_ENV", "DASHSCOPE_API_KEY", "OPENAI-API", "SPRING_DATASOURCE_PASSWORD");
        assertThat(SandboxProfileEnum.TASK.deriveSessionId(42L)).isEqualTo("task:conv-42");
    }

    @Test
    void windowsCopyLinkStrategySwitchesCurrentVersionCleanly(@TempDir Path siteDir) throws Exception {
        Path v1 = siteDir.resolve("v1");
        Path v2 = siteDir.resolve("v2");
        Files.createDirectories(v1);
        Files.createDirectories(v2);
        Files.writeString(v1.resolve("index.html"), "<h1>V1</h1>", StandardCharsets.UTF_8);
        Files.writeString(v2.resolve("index.html"), "<h1>V2</h1>", StandardCharsets.UTF_8);

        WindowsCopyLinkStrategy strategy = new WindowsCopyLinkStrategy();
        strategy.switchCurrent(siteDir, 1);
        assertThat(Files.readString(siteDir.resolve("current/index.html"))).isEqualTo("<h1>V1</h1>");

        strategy.switchCurrent(siteDir, 2);
        assertThat(Files.readString(siteDir.resolve("current/index.html"))).isEqualTo("<h1>V2</h1>");

        strategy.switchCurrent(siteDir, 1);
        assertThat(Files.readString(siteDir.resolve("current/index.html"))).isEqualTo("<h1>V1</h1>");
        assertThat(Files.readString(siteDir.resolve("v2/index.html"))).isEqualTo("<h1>V2</h1>");
    }

    @Test
    void verifiesEnumsBeanCopyAndOpenAiCompatibleDevModelFactory() {
        assertThat(TurnStatusEnum.isTerminalStatus("DONE")).isTrue();
        assertThat(TurnStatusEnum.isTerminalStatus("STOPPED")).isTrue();
        assertThat(TurnStatusEnum.isTerminalStatus("ERROR")).isTrue();
        assertThat(TurnStatusEnum.isTerminalStatus("RUNNING")).isFalse();
        assertThat(DeployVersionStatusEnum.isPublishableStatus("PREVIEW")).isTrue();
        assertThat(DeployVersionStatusEnum.isPublishableStatus("FAILED")).isFalse();

        UserPO userPO = new UserPO();
        userPO.setId(99L);
        userPO.setEmail("dev@example.com");
        userPO.setNickname("dev_user");
        userPO.setPasswordHash("pbkdf2_secret_hash");
        UserVO userVO = BeanCopyUtils.copy(userPO, UserVO::new);
        assertThat(userVO).isNotNull();
        assertThat(userVO.getId()).isEqualTo(99L);
        assertThat(userVO.getEmail()).isEqualTo("dev@example.com");
        assertThat(userVO.getNickname()).isEqualTo("dev_user");
        UserVO nullCopy = BeanCopyUtils.copy(null, UserVO::new);
        assertThat(nullCopy).isNull();

        WebAgentProperties props = new WebAgentProperties();
        WebAgentProperties.ModelSlot chatSlot = new WebAgentProperties.ModelSlot();
        chatSlot.setProvider(ModelProviderEnum.OPENAI.getCode());
        chatSlot.setModel("qwen-plus");
        chatSlot.setBaseUrl("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1");
        props.getModels().getSlots().put(ModelSlotEnum.CHAT.getCode(), chatSlot);

        WebAgentProperties.ModelSlot pptPlaceholder = new WebAgentProperties.ModelSlot();
        pptPlaceholder.setProvider(ModelProviderEnum.DASHSCOPE.getCode());
        pptPlaceholder.setModel("qwen-plus");
        props.getModels().getSlots().put(ModelSlotEnum.PPT.getCode(), pptPlaceholder);

        MockEnvironment env = new MockEnvironment().withProperty("OPENAI-API", "sk-dev-test-token-123456");
        ModelFactory modelFactory = new ModelFactory(props, env);
        ModelFactory.ResolvedModel chatResolved = modelFactory.resolve(ModelSlotEnum.CHAT);
        assertThat(chatResolved.getSlot()).isEqualTo(ModelSlotEnum.CHAT);
        assertThat(chatResolved.getModel()).isInstanceOf(OpenAIChatModel.class);
        // PPT 占位槽位未配密钥时自动降级到 CHAT
        assertThat(modelFactory.resolve(ModelSlotEnum.PPT).getSlot()).isEqualTo(ModelSlotEnum.CHAT);
    }
}
