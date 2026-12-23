import { apiRequest, ApiError } from './client';
import type {
  AuthResponse,
  EmailCodeLoginRequest,
  EmailCodeSendRequest,
  EmailCodeSendResponse,
  LoginRequest,
  OAuthAuthorizeResponse,
  OAuthBinding,
  OAuthCallbackRequest,
  OAuthCallbackResponse,
  RegisterRequest,
  ResetPasswordRequest,
  User,
} from '@/types/auth';

function normalizeOAuthBindings(raw: unknown): OAuthBinding[] {
  if (!Array.isArray(raw)) return [];
  const bindings: OAuthBinding[] = [];
  for (const item of raw) {
    if (!item || typeof item !== 'object') continue;
    const obj = item as Record<string, unknown>;
    if (typeof obj.provider !== 'string' || obj.provider.trim().length === 0) continue;
    bindings.push({
      provider: obj.provider.trim(),
      providerUsername: typeof obj.providerUsername === 'string' ? obj.providerUsername : null,
      providerNickname: typeof obj.providerNickname === 'string' ? obj.providerNickname : null,
      providerAvatar: typeof obj.providerAvatar === 'string' ? obj.providerAvatar : null,
      boundAt: typeof obj.boundAt === 'string' ? obj.boundAt : null,
    });
  }
  return bindings;
}

export function normalizeUser(raw: unknown): User | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Record<string, unknown>;
  const candidate = (
    obj.user && typeof obj.user === 'object' ? obj.user : obj
  ) as Record<string, unknown>;

  if (candidate.id == null) return null;
  const id = Number(candidate.id);
  if (Number.isNaN(id)) return null;

  const email =
    typeof candidate.email === 'string' && candidate.email.trim().length > 0
      ? candidate.email.trim()
      : null;
  const hasNickname =
    typeof candidate.nickname === 'string' && candidate.nickname.trim().length > 0;
  if (!hasNickname && !email) {
    return null;
  }

  const nickname = hasNickname ? (candidate.nickname as string).trim() : (email ?? '未命名用户');
  const avatarUrl =
    typeof candidate.avatarUrl === 'string' && candidate.avatarUrl.length > 0
      ? candidate.avatarUrl
      : null;
  const phone =
    typeof candidate.phone === 'string' && candidate.phone.trim().length > 0
      ? candidate.phone.trim()
      : null;
  const roles = Array.isArray(candidate.roles)
    ? candidate.roles.filter((r): r is string => typeof r === 'string')
    : [];

  const defaultModelRef =
    typeof candidate.defaultModelRef === 'string' && candidate.defaultModelRef.trim().length > 0
      ? candidate.defaultModelRef.trim()
      : undefined;

  const user: User = {
    id,
    email,
    emailVerified: Boolean(candidate.emailVerified),
    phone,
    phoneVerified: Boolean(candidate.phoneVerified),
    nickname,
    avatarUrl,
    hasPassword: Boolean(candidate.hasPassword),
    roles,
    oauthBindings: normalizeOAuthBindings(candidate.oauthBindings),
  };
  if (defaultModelRef !== undefined) {
    user.defaultModelRef = defaultModelRef;
  }
  return user;
}

function parseAuthResponse(raw: Record<string, unknown>, context: string): AuthResponse {
  const user = normalizeUser(raw);
  if (!user) {
    throw new ApiError(500, `Invalid ${context} response payload`, raw);
  }
  const token = typeof raw.token === 'string' && raw.token.length > 0 ? raw.token : null;
  return { token, user };
}

export async function sendEmailCode(
  payload: EmailCodeSendRequest,
): Promise<EmailCodeSendResponse> {
  return apiRequest<EmailCodeSendResponse>('/api/users/email/code', {
    method: 'POST',
    body: payload,
    skipAuthRedirect: true,
  });
}

export async function login(payload: LoginRequest): Promise<AuthResponse> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/login', {
    method: 'POST',
    body: payload,
    skipAuthRedirect: true,
  });
  return parseAuthResponse(raw, 'login');
}

export async function loginWithEmailCode(
  payload: EmailCodeLoginRequest,
): Promise<AuthResponse> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/login/email-code', {
    method: 'POST',
    body: payload,
    skipAuthRedirect: true,
  });
  return parseAuthResponse(raw, 'email-code login');
}

export async function register(payload: RegisterRequest): Promise<AuthResponse> {
  const raw = await apiRequest<Record<string, unknown>>('/api/users/register', {
    method: 'POST',
    body: payload,
    skipAuthRedirect: true,
  });
  return parseAuthResponse(raw, 'register');
}

export async function resetPassword(payload: ResetPasswordRequest): Promise<void> {
  await apiRequest<void>('/api/users/password/reset', {
    method: 'POST',
    body: payload,
    skipAuthRedirect: true,
  });
}

export async function logout(): Promise<void> {
  await apiRequest<void>('/api/users/logout', {
    method: 'POST',
    skipAuthRedirect: true,
  });
}

export async function fetchOAuthAuthorizeUrl(
  provider: string,
  redirect?: string,
): Promise<OAuthAuthorizeResponse> {
  const encodedProvider = encodeURIComponent(provider);
  const query = redirect ? `?redirect=${encodeURIComponent(redirect)}` : '';
  return apiRequest<OAuthAuthorizeResponse>(
    `/api/users/oauth/${encodedProvider}/authorize${query}`,
    {
      method: 'GET',
      skipAuthRedirect: true,
    },
  );
}

export async function completeOAuthCallback(
  provider: string,
  payload: OAuthCallbackRequest,
): Promise<OAuthCallbackResponse> {
  const encodedProvider = encodeURIComponent(provider);
  const raw = await apiRequest<Record<string, unknown>>(
    `/api/users/oauth/${encodedProvider}/callback`,
    {
      method: 'POST',
      body: payload,
      skipAuthRedirect: true,
    },
  );

  const action = raw.action === 'BIND' ? 'BIND' : raw.action === 'LOGIN' ? 'LOGIN' : null;
  const rawAuth =
    raw.auth && typeof raw.auth === 'object' ? (raw.auth as Record<string, unknown>) : null;
  const user = normalizeUser(raw.user ?? rawAuth?.user ?? raw);
  if (!action || !user) {
    throw new ApiError(500, 'Invalid OAuth callback response payload', raw);
  }

  let auth: AuthResponse | null = null;
  if (rawAuth) {
    const authUser = normalizeUser(rawAuth.user ?? rawAuth) ?? user;
    const token =
      typeof rawAuth.token === 'string' && rawAuth.token.length > 0 ? rawAuth.token : null;
    auth = { token, user: authUser };
  }

  const redirect =
    typeof raw.redirect === 'string' && raw.redirect.length > 0 ? raw.redirect : null;

  return { action, redirect, auth, user };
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
