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