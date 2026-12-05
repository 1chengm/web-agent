import { apiRequest } from './client';
import type { ChannelBindCodeResponse, ChannelBindingItem } from '@/types/channel';

/** 为当前登录用户生成一次性 8 位去易混字符反向 /bind 绑定码（TTL 默认 300s）。 */
export async function generateChannelBindCode(): Promise<ChannelBindCodeResponse> {
  return apiRequest<ChannelBindCodeResponse>('/api/channels/bind-code', {
    method: 'POST',
  });
}

/** 查询当前登录用户已绑定的 IM 渠道列表（飞书 / QQ 私聊 / QQ 群聊等）。 */
export async function listChannelBindings(): Promise<ChannelBindingItem[]> {
  const raw = await apiRequest<unknown>('/api/channels/bindings', {
    method: 'GET',
  });
  return Array.isArray(raw) ? (raw as ChannelBindingItem[]) : [];
}

/** 解绑指定的 IM 渠道绑定记录（独立于 OAuth 登录方式，不触发防锁死限制）。 */
export async function unbindChannel(bindingId: number): Promise<void> {
  await apiRequest<void>(`/api/channels/bindings/${encodeURIComponent(String(bindingId))}/unbind`, {
    method: 'POST',
  });
}
