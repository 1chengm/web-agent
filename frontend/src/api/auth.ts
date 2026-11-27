import { apiRequest, ApiError } from './client';
import type { AuthResponse, LoginRequest, RegisterRequest, User } from '@/types/auth';

function normalizeUser(raw: unknown): User | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Record<string, unknown>;
  const candidate = (
    obj.user && typeof obj.user === 'object' ? obj.user : obj
  ) as Record<string, unknown>;

  if (candidate.id != null && typeof candidate.username === 'string') {
    const id = Number(candidate.id);
    if (!Number.isNaN(id)) {
      const avatarUrl =
        typeof candidate.avatarUrl === 'string' && candidate.avatarUrl.length > 0
          ? candidate.avatarUrl
          : null;
      return { id, username: candidate.username, avatarUrl };
    }
  }
  return null;
}

export async function login(payload: LoginRequest): Promise<AuthResponse> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/login', {
    method: 'POST',
    body: payload,
    skipAuthRedirect: true,
  });
  const user = normalizeUser(raw);
  if (!user) {
    throw new ApiError(500, 'Invalid login response payload', raw);
  }
  const token = typeof raw.token === 'string' && raw.token.length > 0 ? raw.token : null;
  return { token, user };
}

export async function register(
  payload: RegisterRequest,
): Promise<{ user: User; token: string | null }> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/register', {
    method: 'POST',
    body: payload,
    skipAuthRedirect: true,
  });
  const user = normalizeUser(raw);
  if (!user) {
    throw new ApiError(500, 'Invalid register response payload', raw);
  }
  const token = typeof raw.token === 'string' && raw.token.length > 0 ? raw.token : null;
  return { user, token };
}

export async function logout(): Promise<void> {
  await apiRequest<void>('/api/users/logout', {
    method: 'POST',
    skipAuthRedirect: true,
  });
}

export async function fetchCurrentUser(): Promise<User> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/profile', {
    method: 'GET',
    skipAuthRedirect: true,
  });
  const user = normalizeUser(raw);
  if (!user) {
    throw new ApiError(401, 'Unauthenticated', raw);
  }
  return user;
}
