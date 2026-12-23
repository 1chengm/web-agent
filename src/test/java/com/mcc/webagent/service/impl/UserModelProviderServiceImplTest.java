package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.ModelProtocolEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.AesGcmCryptoUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.manager.UserModelProviderManager;
import com.mcc.webagent.model.dto.ProviderModelItemDTO;
import com.mcc.webagent.model.po.UserModelProviderPO;
import com.mcc.webagent.model.request.DeleteModelProviderRequest;
import com.mcc.webagent.model.request.SaveModelProviderRequest;
import com.mcc.webagent.model.vo.ModelProviderVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserModelProviderServiceImpl} 供应商管理、密钥留空保留、上限校验、SSRF 拦截与删除回退单元测试。
 */
class UserModelProviderServiceImplTest {

    private UserModelProviderManager providerManager;
    private UserAccountManager userAccountManager;
    private AesGcmCryptoUtils cryptoUtils;
    private UserModelProviderServiceImpl service;

    @BeforeEach
    void setUp() {
        providerManager = Mockito.mock(UserModelProviderManager.class);
        userAccountManager = Mockito.mock(UserAccountManager.class);
        WebAgentProperties props = new WebAgentProperties();
        props.getSecurity().setCryptoSecret("provider-test-secret-32-bytes-minimum-key");
        cryptoUtils = new AesGcmCryptoUtils(props);
        ModelFactory modelFactory = Mockito.mock(ModelFactory.class);
        service = new UserModelProviderServiceImpl(providerManager, userAccountManager, cryptoUtils, modelFactory);
    }

    @Test
    void saveNewProviderEncryptsKeyMasksOutputAndRejectsPrivateUrl() {
        SaveModelProviderRequest badUrlReq = validRequest("acme", "https://127.0.0.1/v1", "sk-1234567890abcd");
        assertThatThrownBy(() -> service.saveProvider(1L, badUrlReq))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.PROVIDER_URL_INVALID);

        when(providerManager.countByUserId(1L)).thenReturn(0L);
        doAnswer(inv -> {
            UserModelProviderPO po = inv.getArgument(0);
            po.setId(42L);
            return null;
        }).when(providerManager).insertProvider(any());

        SaveModelProviderRequest okReq = validRequest("acme", "https://8.8.8.8/v1/chat/completions", "sk-1234567890abcd");
        ModelProviderVO saved = service.saveProvider(1L, okReq);

        assertThat(saved.getId()).isEqualTo(42L);
        assertThat(saved.getBaseUrl()).isEqualTo("https://8.8.8.8/v1");
        assertThat(saved.getApiKeyMasked()).isEqualTo("sk-****abcd");

        ArgumentCaptor<UserModelProviderPO> poCaptor = ArgumentCaptor.forClass(UserModelProviderPO.class);
        verify(providerManager).insertProvider(poCaptor.capture());
        assertThat(cryptoUtils.decrypt(poCaptor.getValue().getApiKeyCiphertext(), poCaptor.getValue().getApiKeyIv()))
                .isEqualTo("sk-1234567890abcd");
    }

    @Test
    void editProviderWithBlankApiKeyPreservesOriginalCiphertextAndEnforcesLimit() {
        UserModelProviderPO existing = new UserModelProviderPO();
        existing.setId(9L);
        existing.setUserId(1L);
        existing.setProviderCode("magpie");
        existing.setDisplayName("Magpie");
        existing.setProtocol(ModelProtocolEnum.ANTHROPIC.getCode());
        existing.setBaseUrl("https://8.8.8.8");
        AesGcmCryptoUtils.EncryptedPayload enc = cryptoUtils.encrypt("sk-ant-original9999");
        existing.setApiKeyCiphertext(enc.ciphertext());
        existing.setApiKeyIv(enc.iv());
        existing.setApiKeyMasked("sk-****9999");
        when(providerManager.findOwnedById(1L, 9L)).thenReturn(existing);

        SaveModelProviderRequest editReq = validRequest("magpie", "https://8.8.8.8/v1/messages", "");
        editReq.setId(9L);
        editReq.setProtocol("ANTHROPIC");
        ModelProviderVO updated = service.saveProvider(1L, editReq);

        assertThat(updated.getApiKeyMasked()).isEqualTo("sk-****9999");
        assertThat(updated.getBaseUrl()).isEqualTo("https://8.8.8.8");
        assertThat(existing.getApiKeyCiphertext()).isEqualTo(enc.ciphertext());

        when(providerManager.countByUserId(1L)).thenReturn(20L);
        assertThatThrownBy(() -> service.saveProvider(1L, validRequest("extra", "https://8.8.8.8/v1", "sk-1234567890abcd")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.PROVIDER_LIMIT_EXCEEDED);
    }

    @Test
    void deleteProviderResetsUserDefaultModelRefIfMatched() {
        UserModelProviderPO existing = new UserModelProviderPO();
        existing.setId(15L);
        existing.setUserId(7L);
        when(providerManager.findOwnedById(7L, 15L)).thenReturn(existing);

        DeleteModelProviderRequest req = new DeleteModelProviderRequest();
        req.setId(15L);
        service.deleteProvider(7L, req);

        verify(providerManager).deleteOwnedProvider(7L, 15L);
        verify(userAccountManager).clearDefaultModelRefIfMatchesPrefix(eq(7L), eq("provider:15:"));
    }

    private static SaveModelProviderRequest validRequest(String code, String baseUrl, String apiKey) {
        SaveModelProviderRequest req = new SaveModelProviderRequest();
        req.setProviderCode(code);
        req.setDisplayName("Test Provider");
        req.setProtocol("OPENAI_COMPAT");
        req.setBaseUrl(baseUrl);
        req.setApiKey(apiKey);
        req.setModels(List.of(ProviderModelItemDTO.builder()
                .id("deepseek-chat")
                .label("DeepSeek Chat")
                .supportsThinking(true)
                .build()));
        req.setEnabled(true);
        return req;
    }
}
