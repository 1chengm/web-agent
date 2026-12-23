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
    key: 'openai',
    providerCode: 'openai-compat',
    displayName: 'OpenAI 兼容',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://api.openai.com/v1',
    description: '兼容 OpenAI Chat Completions 协议的官方接口或中转站',
    suggestedModels: [{ id: 'gpt-4.1', label: 'GPT-4.1', supportsThinking: false }],
  },
  {
    key: 'anthropic',
    providerCode: 'anthropic',
    displayName: 'Anthropic',
    protocol: 'ANTHROPIC',
    baseUrl: 'https://api.anthropic.com',
    description: '兼容 Anthropic Messages 协议的官方接口或中转站',
    suggestedModels: [{ id: 'claude-sonnet-4-5', label: 'Claude Sonnet 4.5', supportsThinking: true }],
  },
];
