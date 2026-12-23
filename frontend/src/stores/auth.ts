import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import type {
  AuthResponse,
  EmailCodeLoginRequest,
  LoginRequest,
  RegisterRequest,
  User,
} from '@/types/auth';
import { useConversationStore } from './conversation';
import { useModelStore } from './model';
import { usePptStore } from './ppt';
import { useSelectionStore } from './selection';
import { useSiteStore } from './site';
import { useTurnStore } from './turn';

let inFlightHydration: Promise<User | null> | null = null;

export const useAuthStore = defineStore('auth', () => {
  const user = ref<User | null>(null);
  const token = ref<string | null>(null);
  const hydrated = ref(false);
  const loading = ref(false);
  const error = ref<string | null>(null);
  let authEpoch = 0;
  let hydrationNonce = 0;

  const isAuthenticated = computed(() => user.value !== null);

  function clearSession(): void {
    authEpoch += 1;
    inFlightHydration = null;
    user.value = null;
    token.value = null;
    error.value = null;
    hydrated.value = true;

    useTurnStore().detachStream();
    useConversationStore().resetState();
    useSiteStore().resetCanvas();
    usePptStore().resetCanvas();
    useSelectionStore().reset();
    useModelStore().resetState();
  }

  function applyAuthSession(auth: AuthResponse): User {
    authEpoch += 1;
    inFlightHydration = null;
    user.value = auth.user;
    token.value = auth.token;
    error.value = null;
    hydrated.value = true;
    return auth.user;
  }

  async function hydrateSession(force = false): Promise<User | null> {
    if (hydrated.value && !force) {
      return user.value;
    }
    if (inFlightHydration && !force) {
      return inFlightHydration;
    }

    const capturedEpoch = authEpoch;
    const capturedHydrationNonce = ++hydrationNonce;
    let promise: Promise<User | null> | null = null;
    promise = (async () => {
      try {
        const currentUser = await authApi.fetchCurrentUser();
        if (authEpoch !== capturedEpoch || hydrationNonce !== capturedHydrationNonce) {
          return user.value;
        }
        user.value = currentUser;
        hydrated.value = true;
        return currentUser;
      } catch {
        if (authEpoch !== capturedEpoch || hydrationNonce !== capturedHydrationNonce) {
          return user.value;
        }
        user.value = null;
        token.value = null;
        hydrated.value = true;
        return null;
      } finally {
        if (inFlightHydration === promise) {
          inFlightHydration = null;
        }
      }
    })();

    inFlightHydration = promise;
    return promise;
  }

  async function login(payload: LoginRequest): Promise<User> {
    loading.value = true;
    error.value = null;
    try {
      const res = await authApi.login(payload);
      return applyAuthSession(res);
    } catch (err) {
      error.value =
        err instanceof ApiError
          ? err.message
          : err instanceof Error
            ? err.message
            : '登录失败';
      throw err;
    } finally {
      loading.value = false;
    }
  }

  async function loginWithEmailCode(payload: EmailCodeLoginRequest): Promise<User> {
    loading.value = true;
    error.value = null;
    try {
      const res = await authApi.loginWithEmailCode(payload);
      return applyAuthSession(res);
    } catch (err) {
      error.value =
        err instanceof ApiError
          ? err.message
          : err instanceof Error
            ? err.message
            : '验证码登录失败';
      throw err;
    } finally {
      loading.value = false;
    }
  }

  async function register(
    payload: RegisterRequest,
  ): Promise<{ autoLoggedIn: boolean; user: User }> {
    loading.value = true;
    error.value = null;
    try {
      const res = await authApi.register(payload);
      if (res.token) {
        applyAuthSession(res);
        return { autoLoggedIn: true, user: res.user };
      }
      return { autoLoggedIn: false, user: res.user };
    } catch (err) {
      error.value =
        err instanceof ApiError
          ? err.message
          : err instanceof Error
            ? err.message
            : '注册失败';
      throw err;
    } finally {
      loading.value = false;
    }
  }

  async function logout(): Promise<void> {
    authEpoch += 1;
    inFlightHydration = null;
    loading.value = true;
    try {
      await authApi.logout();
    } catch {
      // Clear local session regardless of server response
    } finally {
      loading.value = false;
      clearSession();
    }
  }

  /** 本地更新当前用户信息（改昵称 / 换头像 / 安全设置变更后同步工作台）。 */
  function setUser(next: User | null): void {
    if (next) {
      user.value = next;
    }
  }

  return {
    user,
    token,
    hydrated,
    loading,
    error,
    isAuthenticated,
    clearSession,
    applyAuthSession,
    hydrateSession,
    login,
    loginWithEmailCode,
    register,
    logout,
    setUser,
  };
});

export function resetAuthHydrationCache(): void {
  inFlightHydration = null;
}
