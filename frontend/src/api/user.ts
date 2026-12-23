import { normalizeUser } from './auth';
import { ApiError, apiRequest } from './client';
import type {
  BindEmailRequest,
  EmailCodeSendResponse,
  OAuthAuthorizeResponse,
  UpdatePasswordRequest,
  User,
} from '@/types/auth';
import type { UserDailyUsage } from '@/types/conversation';
import type { UserPage, UserSummary } from '@/types/quota';
import { normalizeUserDailyUsage } from '@/utils/telemetry';

export interface UpdateUserRequest {
  nickname?: string;
  avatarUrl?: string;
}

export interface FileUploadResult {
  objectKey: string;
  url: string;
  contentType: string;
  size: number;
}

export interface DailyMemoryItem {
  filename: string;
  date: string;
  content: string;
  updatedAt?: string | null;
}

export interface UserMemoryData {
  content: string;
  maxChars: number;
  updatedAt?: string | null;
  dailyFiles: DailyMemoryItem[];
}

function requireNormalizedUser(raw: unknown, context: string): User {
  const user = normalizeUser(raw);
  if (!user) {
    throw new ApiError(500, `Invalid ${context} response payload`, raw);
  }
  return user;
}

/** 查询当前登录用户资料。 */
export async function fetchProfile(): Promise<User> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/profile', { method: 'GET' });
  return requireNormalizedUser(raw, 'profile');
}

/** 修改当前登录用户的账号资料（昵称、头像 URL）。 */
export async function updateProfile(payload: UpdateUserRequest): Promise<User> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/profile/update', {
    method: 'POST',
    body: payload,
  });
  return requireNormalizedUser(raw, 'profile update');
}

/** 修改或设置当前账号密码。 */
export async function updatePassword(payload: UpdatePasswordRequest): Promise<User> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/password/update', {
    method: 'POST',
    body: payload,
  });
  return requireNormalizedUser(raw, 'password update');
}

/** 发送绑定/换绑邮箱验证码。 */
export async function sendBindEmailCode(email: string): Promise<EmailCodeSendResponse> {
  return apiRequest<EmailCodeSendResponse>('/api/users/email/bind-code', {
    method: 'POST',
    body: { email },
  });
}

/** 提交绑定/换绑邮箱。 */
export async function bindEmail(payload: BindEmailRequest): Promise<User> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/email/bind', {
    method: 'POST',
    body: payload,
  });
  return requireNormalizedUser(raw, 'email bind');
}

/** 获取已登录态绑定第三方 OAuth 账号的授权地址。 */
export async function createOAuthBindUrl(provider: string): Promise<OAuthAuthorizeResponse> {
  return apiRequest<OAuthAuthorizeResponse>(
    `/api/users/oauth/${encodeURIComponent(provider)}/bind-url`,
    {
      method: 'POST',
    },
  );
}

/** 解绑第三方 OAuth 账号。 */
export async function unbindOAuthProvider(provider: string): Promise<User> {
  const raw = await apiRequest<Record<string, unknown>>(
    `/api/users/oauth/${encodeURIComponent(provider)}/unbind`,
    {
      method: 'POST',
    },
  );
  return requireNormalizedUser(raw, 'oauth unbind');
}

/** 通用文件上传：返回 MinIO 完整访问 URL。 */
export async function uploadFile(file: File, dir = 'avatars'): Promise<FileUploadResult> {
  const formData = new FormData();
  formData.append('file', file);
  return apiRequest<FileUploadResult>(`/api/files/upload?dir=${encodeURIComponent(dir)}`, {
    method: 'POST',
    body: formData,
  });
}

/** 查询当前用户的 User 级长期记忆（MEMORY.md + 按日归档列表）。 */
export async function fetchUserMemory(): Promise<UserMemoryData> {
  return apiRequest<UserMemoryData>('/api/users/memory', { method: 'GET' });
}

/** 手动保存或清空当前用户的核心长期记忆（MEMORY.md）。 */
export async function updateUserMemory(content: string): Promise<UserMemoryData> {
  return apiRequest<UserMemoryData>('/api/users/memory/update', {
    method: 'POST',
    body: { content },
  });
}

/** 删除当前用户的单条按日归档记忆文件（memory/YYYY-MM-DD.md）。 */
export async function deleteDailyMemory(filename: string): Promise<UserMemoryData> {
  return apiRequest<UserMemoryData>('/api/users/memory/daily/delete', {
    method: 'POST',
    body: { filename },
  });
}

/** 查询当前用户近 N 天的每日 Token 用量聚合统计（默认 14 天，服务端限幅 1..90）。 */
export async function fetchUserDailyUsage(days = 14): Promise<UserDailyUsage> {
  const safeDays = Math.min(90, Math.max(1, Math.round(days)));
  const raw = await apiRequest<unknown>(`/api/users/usage/daily?days=${safeDays}`, {
    method: 'GET',
  });
  return normalizeUserDailyUsage(raw);
}

/** 更新当前登录用户的默认模型偏好（platform 或 provider:{id}:{modelId}）。 */
export async function updateModelPreference(modelRef: string): Promise<User> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/model-preference', {
    method: 'POST',
    body: { modelRef },
  });
  return requireNormalizedUser(raw, 'model preference');
}

/** 通用用户管理分页列表（受 AdminRoleInterceptor 守卫）。 */
export async function listUsers(params: {
  q?: string;
  tier?: number | null;
  status?: number | null;
  page?: number;
  size?: number;
}): Promise<UserPage> {
  const qs = new URLSearchParams();
  if (params.q && params.q.trim()) qs.set('q', params.q.trim());
  if (params.tier !== undefined && params.tier !== null) qs.set('tier', String(params.tier));
  if (params.status !== undefined && params.status !== null) qs.set('status', String(params.status));
  qs.set('page', String(params.page ?? 1));
  qs.set('size', String(params.size ?? 20));
  return apiRequest<UserPage>(`/api/users?${qs.toString()}`, { method: 'GET' });
}

/** 启用或禁用目标用户账号（受 AdminRoleInterceptor 守卫）。 */
export async function updateUserStatus(userId: number, status: 0 | 1): Promise<UserSummary> {
  return apiRequest<UserSummary>('/api/users/status', {
    method: 'POST',
    body: { userId, status },
  });
}
