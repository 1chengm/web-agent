import type { User } from '@/types/auth';

export function makeTestUser(overrides: Partial<User> = {}): User {
  return {
    id: 7,
    email: 'alice@example.com',
    emailVerified: true,
    phone: null,
    phoneVerified: false,
    nickname: 'alice',
    avatarUrl: null,
    hasPassword: true,
    roles: ['USER'],
    oauthBindings: [],
    ...overrides,
  };
}
