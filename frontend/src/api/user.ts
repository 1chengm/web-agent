import { apiRequest } from './client';
import type { User } from '@/types/auth';

export interface UpdateUserRequest {
  username?: string;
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

/** 查询当前登录用户资料。 */
export async function fetchProfile(): Promise<User> {
  return apiRequest<User>('/api/users/profile', { method: 'GET' });
}

/** 修改当前登录用户的账号字段（用户名、头像 URL）。 */
export async function updateProfile(payload: UpdateUserRequest): Promise<User> {
  return apiRequest<User>('/api/users/profile/update', { method: 'POST', body: payload });
}

/** 注销当前登录账号（需二次校验密码）。 */
export async function deleteAccount(password: string): Promise<{ userId: number; deleted: boolean }> {
  return apiRequest<{ userId: number; deleted: boolean }>('/api/users/delete', {
    method: 'POST',
    body: { password },
  });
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