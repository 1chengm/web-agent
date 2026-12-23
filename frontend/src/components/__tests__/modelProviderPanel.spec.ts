import { beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import ModelProviderPanel from '@/components/ModelProviderPanel.vue';
import * as providerApi from '@/api/provider';

vi.mock('@/api/provider', () => ({
  listModelProviders: vi.fn(),
  saveModelProvider: vi.fn(),
  deleteModelProvider: vi.fn(),
  testModelProvider: vi.fn(),
  fetchAvailableModels: vi.fn(),
}));

describe('ModelProviderPanel BYOK presets, validation and probe', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    vi.mocked(providerApi.listModelProviders).mockResolvedValue([]);
    vi.mocked(providerApi.fetchAvailableModels).mockResolvedValue({
      defaultModelRef: 'platform',
      platformDefault: {
        modelRef: 'platform',
        modelId: 'qwen4-max',
        label: 'qwen4-max',
        protocol: 'OPENAI_COMPAT',
        platformManaged: true,
        supportsThinking: true,
      },
      customGroups: [],
    });
  });

  it('offers only OpenAI-compatible and Anthropic protocols, tests connection and saves provider', async () => {
    vi.mocked(providerApi.testModelProvider).mockResolvedValue({
      success: true,
      latencyMs: 320,
      modelId: 'claude-sonnet-4-5',
      message: '连接成功',
    });
    vi.mocked(providerApi.saveModelProvider).mockResolvedValue({
      id: 11,
      providerCode: 'anthropic-api',
      displayName: 'Anthropic Claude',
      protocol: 'ANTHROPIC',
      baseUrl: 'https://api.anthropic.com',
      apiKeyMasked: 'sk-****9999',
      models: [{ id: 'claude-sonnet-4-5', label: 'Claude Sonnet 4.5', supportsThinking: true }],
      enabled: true,
    });

    const wrapper = mount(ModelProviderPanel, { props: { active: true } });
    await flushPromises();

    // Only OpenAI 兼容 and Anthropic protocol choices are exposed
    expect(wrapper.find('[data-testid="provider-protocol-openai"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="provider-protocol-anthropic"]').exists()).toBe(true);

    // Select Anthropic protocol and fill minimal required fields
    await wrapper.find('[data-testid="provider-protocol-anthropic"]').trigger('click');
    expect(wrapper.find('[data-testid="provider-protocol-anthropic"]').attributes('aria-checked')).toBe('true');

    await wrapper.find('[data-testid="provider-code-input"]').setValue('anthropic-api');
    await wrapper.find('[data-testid="provider-name-input"]').setValue('Anthropic Claude');
    await wrapper.find('[data-testid="provider-url-input"]').setValue('https://api.anthropic.com');
    await wrapper.find('[data-testid="provider-apikey-input"]').setValue('sk-ant-test-key-9999');
    await wrapper.find('[data-testid="provider-model-id-0"]').setValue('claude-sonnet-4-5');

    await wrapper.find('[data-testid="provider-form-test-btn"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="provider-test-result"]').text()).toContain('连接成功');

    // Submit save
    await wrapper.find('form').trigger('submit');
    await flushPromises();
    expect(providerApi.saveModelProvider).toHaveBeenCalledTimes(1);
    expect(wrapper.find('[data-testid="provider-card-anthropic-api"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('sk-****9999');

    wrapper.unmount();
  });

  it('rejects non-HTTPS provider URL on client validation', async () => {
    const wrapper = mount(ModelProviderPanel, { props: { active: true } });
    await flushPromises();

    await wrapper.find('[data-testid="provider-code-input"]').setValue('my-local');
    await wrapper.find('[data-testid="provider-name-input"]').setValue('My Local');
    await wrapper.find('[data-testid="provider-url-input"]').setValue('http://127.0.0.1:8000/v1');
    await wrapper.find('[data-testid="provider-apikey-input"]').setValue('sk-1234567890');
    await wrapper.find('[data-testid="provider-model-id-0"]').setValue('llama3');
    await wrapper.find('form').trigger('submit');
    await flushPromises();

    expect(wrapper.find('[data-testid="provider-form-error"]').text()).toContain('https://');
    expect(providerApi.saveModelProvider).not.toHaveBeenCalled();

    wrapper.unmount();
  });
});
