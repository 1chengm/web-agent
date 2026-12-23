import { apiRequest } from './client';
import type {
  AvailableModelsData,
  ModelProvider,
  SaveModelProviderPayload,
  TestModelProviderPayload,
  TestModelProviderResult,
} from '@/types/provider';

/** 查询当前用户的全部自定义模型供应商。 */
export async function listModelProviders(): Promise<ModelProvider[]> {
  return apiRequest<ModelProvider[]>('/api/model-providers', { method: 'GET' });
}

/** 新增或编辑自定义模型供应商。 */
export async function saveModelProvider(payload: SaveModelProviderPayload): Promise<ModelProvider> {
  return apiRequest<ModelProvider>('/api/model-providers/save', {
    method: 'POST',
    body: payload,
  });
}

/** 删除自定义模型供应商。 */
export async function deleteModelProvider(id: number): Promise<void> {
  await apiRequest<void>('/api/model-providers/delete', {
    method: 'POST',
    body: { id },
  });
}

/** 实时测试模型供应商连通性。 */
export async function testModelProvider(
  payload: TestModelProviderPayload,
): Promise<TestModelProviderResult> {
  return apiRequest<TestModelProviderResult>('/api/model-providers/test', {
    method: 'POST',
    body: payload,
  });
}

/** 查询当前用户在对话输入框可选的全部模型（平台默认 + 已启用自定义分组）。 */
export async function fetchAvailableModels(): Promise<AvailableModelsData> {
  return apiRequest<AvailableModelsData>('/api/models/available', { method: 'GET' });
}
