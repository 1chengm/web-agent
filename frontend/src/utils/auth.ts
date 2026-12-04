import type { User } from '@/types/auth';

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export function isValidEmail(email: string): boolean {
  return EMAIL_PATTERN.test(email.trim());
}

export function isValidEmailCode(code: string): boolean {
  return /^\d{6}$/.test(code.trim());
}

export function safeRedirect(target: unknown): string {
  if (typeof target !== 'string') return '/';
  if (/[\u0000-\u001f\u007f\\]/.test(target) || !/^\/(?![/\\])/.test(target)) {
    return '/';
  }
  try {
    const parsed = new URL(target, 'http://localhost');
    if (
      parsed.origin !== 'http://localhost' ||
      !/^\/(?![/\\])/.test(parsed.pathname)
    ) {
      return '/';
    }
    return target;
  } catch {
    return '/';
  }
}

export function getUserDisplayName(user: User | null | undefined, unauthenticatedFallback = '未登录'): string {
  if (!user) return unauthenticatedFallback;
  const nickname = user.nickname?.trim();
  if (nickname) return nickname;
  const email = user.email?.trim();
  if (email) return email;
  return '未命名用户';
}

export function getUserInitial(user: User | null | undefined): string {
  if (!user) return 'U';
  const label = user.nickname?.trim() || user.email?.trim() || 'U';
  return label[0].toUpperCase();
}

export function redirectToExternalUrl(url: string): void {
  if (typeof window !== 'undefined') {
    window.location.assign(url);
  }
}
