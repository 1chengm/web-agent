export interface OAuthBinding {
  provider: string;
  providerUsername?: string | null;
  providerNickname?: string | null;
  providerAvatar?: string | null;
  boundAt?: string | null;
}

export interface User {
  id: number;
  email?: string | null;
  emailVerified: boolean;
  phone?: string | null;
  phoneVerified?: boolean;
  nickname: string;
  avatarUrl?: string | null;
  defaultModelRef?: string | null;
  hasPassword: boolean;
  roles: string[];
  oauthBindings: OAuthBinding[];
}

export type EmailCodePurpose = 'REGISTER' | 'LOGIN' | 'RESET_PASSWORD';

export interface EmailCodeSendRequest {
  email: string;
  purpose: EmailCodePurpose;
}

export interface EmailCodeSendResponse {
  cooldownSeconds: number;
  expireSeconds: number;
}

export interface LoginRequest {
  account: string;
  password: string;
}

export interface EmailCodeLoginRequest {
  email: string;
  code: string;
}

export interface RegisterRequest {
  email: string;
  code: string;
  password: string;
  nickname?: string;
}

export interface ResetPasswordRequest {
  email: string;
  code: string;
  newPassword: string;
}

export interface UpdatePasswordRequest {
  oldPassword?: string;
  newPassword: string;
}

export interface BindEmailRequest {
  email: string;
  code: string;
}

export interface AuthResponse {
  token: string | null;
  user: User;
}

export interface OAuthAuthorizeResponse {
  authorizeUrl: string;
  state: string;
}

export interface OAuthCallbackRequest {
  code: string;
  state: string;
}

export interface OAuthCallbackResponse {
  action: 'LOGIN' | 'BIND';
  redirect?: string | null;
  auth?: AuthResponse | null;
  user: User;
}
