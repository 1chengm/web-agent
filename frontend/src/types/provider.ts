export type ModelProtocol = 'OPENAI_COMPAT' | 'ANTHROPIC';

export interface ProviderModelItem {
  id: string;
  label?: string;
  supportsThinking?: boolean;
}

export interface ModelProvider {
  id: number;
  providerCode: string;
  displayName: string;
  protocol: ModelProtocol;
  baseUrl: string;
  apiKeyMasked: string;
  models: ProviderModelItem[];
  enabled: boolean;
  createdAt?: string | null;
  updatedAt?: string | null;
}

export interface SaveModelProviderPayload {
  id?: number;
  providerCode: string;
  displayName: string;
  protocol: ModelProtocol;
  baseUrl: string;
  apiKey?: string;
  models: ProviderModelItem[];
  enabled?: boolean;
}

export interface TestModelProviderPayload {
  providerId?: number;
  protocol?: ModelProtocol;
  baseUrl?: string;
  apiKey?: string;
  modelId?: string;
}

export interface TestModelProviderResult {
  success: boolean;
  latencyMs: number;
  modelId: string;
  message: string;
}

export interface AvailableModelOption {
  modelRef: string;
  modelId: string;
  label: string;
  protocol: ModelProtocol | string;
  platformManaged: boolean;
  supportsThinking: boolean;
}

export interface AvailableModelGroup {
  providerId: number;
  providerCode: string;
  displayName: string;
  protocol: ModelProtocol | string;
  models: AvailableModelOption[];
}

export interface AvailableModelsData {
  defaultModelRef: string;
  platformDefault: AvailableModelOption;
  customGroups: AvailableModelGroup[];
}

export interface ProviderPreset {
  key: string;
  providerCode: string;
  displayName: string;
  protocol: ModelProtocol;
  baseUrl: string;
  description: string;
  suggestedModels: ProviderModelItem[];
}

export const PROVIDER_PRESETS: ReadonlyArray<ProviderPreset> = [
  {
    key: 'deepseek',
    providerCode: 'deepseek-api',
    displayName: 'DeepSeek API',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://api.deepseek.com/v1',
    description: '官方 DeepSeek 对话与推理模型',
    suggestedModels: [
      { id: 'deepseek-chat', label: 'DeepSeek Chat', supportsThinking: false },
      { id: 'deepseek-reasoner', label: 'DeepSeek Reasoner', supportsThinking: true },
    ],
  },
  {
    key: 'openai',
    providerCode: 'openai-api',
    displayName: 'OpenAI',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://api.openai.com/v1',
    description: 'OpenAI GPT 系列官方接口',
    suggestedModels: [
      { id: 'gpt-4.1', label: 'GPT-4.1', supportsThinking: false },
      { id: 'o4-mini', label: 'o4-mini', supportsThinking: true },
    ],
  },
  {
    key: 'anthropic',
    providerCode: 'anthropic-api',
    displayName: 'Anthropic Claude',
    protocol: 'ANTHROPIC',
    baseUrl: 'https://api.anthropic.com',
    description: 'Claude Messages 原生协议接口',
    suggestedModels: [
      { id: 'claude-sonnet-4-5', label: 'Claude Sonnet 4.5', supportsThinking: true },
      { id: 'claude-opus-4-1', label: 'Claude Opus 4.1', supportsThinking: true },
    ],
  },
  {
    key: 'openrouter',
    providerCode: 'openrouter',
    displayName: 'OpenRouter',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://openrouter.ai/api/v1',
    description: '聚合多家主流模型的统一 OpenAI 网关',
    suggestedModels: [
      { id: 'anthropic/claude-sonnet-4.5', label: 'Claude Sonnet 4.5', supportsThinking: true },
      { id: 'openai/gpt-4.1', label: 'GPT-4.1', supportsThinking: false },
    ],
  },
  {
    key: 'siliconflow',
    providerCode: 'siliconflow',
    displayName: '硅基流动',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://api.siliconflow.cn/v1',
    description: '国内高速 DeepSeek / Qwen 托管推理接口',
    suggestedModels: [
      { id: 'deepseek-ai/DeepSeek-V3', label: 'DeepSeek V3', supportsThinking: false },
      { id: 'deepseek-ai/DeepSeek-R1', label: 'DeepSeek R1', supportsThinking: true },
    ],
  },
  {
    key: 'moonshot',
    providerCode: 'moonshot',
    displayName: '月之暗面 Kimi',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://api.moonshot.cn/v1',
    description: 'Kimi OpenAI 兼容接口',
    suggestedModels: [
      { id: 'kimi-k2-0711-preview', label: 'Kimi K2', supportsThinking: false },
    ],
  },
  {
    key: 'zhipu',
    providerCode: 'zhipu',
    displayName: '智谱清言 GLM',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://open.bigmodel.cn/api/paas/v4',
    description: '智谱 GLM 系列开放平台',
    suggestedModels: [
      { id: 'glm-4.5', label: 'GLM-4.5', supportsThinking: true },
    ],
  },
];
