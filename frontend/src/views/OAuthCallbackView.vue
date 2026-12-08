<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import { AlertCircle, ArrowLeft, Loader2 } from 'lucide-vue-next';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import BrandLogo from '@/components/BrandLogo.vue';
import FurrowCanvas from '@/components/FurrowCanvas.vue';
import IcpFooter from '@/components/IcpFooter.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useAuthStore } from '@/stores/auth';
import '@/styles/furrow-auth.css';
import { safeRedirect } from '@/utils/auth';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();

const processing = ref(true);
const errorMessage = ref<string | null>(null);

const provider = computed(() => String(route.params.provider ?? '').trim().toLowerCase());
const providerLabel = computed(() => {
  if (provider.value === 'github') return 'GitHub';
  if (provider.value === 'qq') return 'QQ';
  return provider.value ? provider.value.toUpperCase() : '第三方账号';
});

const fallbackPath = computed(() => (authStore.isAuthenticated ? '/' : '/login'));
const fallbackLabel = computed(() => (authStore.isAuthenticated ? '返回工作台' : '返回登录'));

function readQueryString(value: unknown): string | null {
  if (typeof value === 'string' && value.trim().length > 0) {
    return value.trim();
  }
  if (Array.isArray(value) && typeof value[0] === 'string' && value[0].trim().length > 0) {
    return value[0].trim();
  }
  return null;
}

onMounted(async () => {
  const oauthError = readQueryString(route.query.error);
  const oauthErrorDescription = readQueryString(route.query.error_description);

  if (oauthError) {
    errorMessage.value =
      oauthError === 'access_denied'
        ? `你已取消 ${providerLabel.value} 授权。`
        : oauthErrorDescription || `第三方授权失败（${oauthError}）`;
    processing.value = false;
    return;
  }

  const code = readQueryString(route.query.code);
  const state = readQueryString(route.query.state);
  if (!provider.value || !code || !state) {
    errorMessage.value = '授权回调参数不完整或已失效，请重新发起授权。';
    processing.value = false;
    return;
  }

  try {
    const result = await authApi.completeOAuthCallback(provider.value, { code, state });

    if (result.action === 'LOGIN') {
      if (result.auth) {
        authStore.applyAuthSession(result.auth);
      } else {
        authStore.applyAuthSession({ token: null, user: result.user });
      }
      await router.replace(safeRedirect(result.redirect));
      return;
    }

    // BIND mode: keep current session intact, refresh user profile, and return to workspace
    authStore.setUser(result.user);
    await router.replace({
      path: '/',
      query: { oauthBound: provider.value },
    });
  } catch (err) {
    errorMessage.value =
      err instanceof ApiError
        ? err.message
        : err instanceof Error
          ? err.message
          : `${providerLabel.value} 授权验证失败，请稍后重试。`;
    processing.value = false;
  }
});
</script>

<template>
  <div class="furrow-page relative flex min-h-dvh flex-col">
    <header class="furrow-topbar relative z-20 shrink-0">
      <div class="mx-auto flex h-14 w-full max-w-6xl items-center justify-between gap-4 px-5 sm:px-8">
        <div class="flex items-center gap-2.5">
          <BrandLogo size-class="h-7 w-7 rounded-md" />
          <span
            class="text-base font-semibold tracking-tight"
            style="font-family: var(--fr-font-display); color: var(--fr-ink)"
          >
            Epsilon
          </span>
        </div>

        <ThemeToggle />
      </div>
    </header>

    <main class="relative flex flex-1 flex-col justify-between overflow-x-clip">
      <FurrowCanvas variant="centered" />

      <div class="relative z-10 mx-auto flex w-full max-w-[420px] flex-1 items-center px-5 py-10">
        <div class="furrow-entry w-full">
          <div class="furrow-entry-head">
            <div class="mb-2 flex items-center justify-between gap-2 text-xs">
              <span class="inline-flex items-center gap-2 font-medium opacity-90">
                <svg viewBox="0 0 10 10" class="h-2 w-2 shrink-0" aria-hidden="true">
                  <circle cx="5" cy="5" r="4" style="fill: var(--fr-accent)" />
                </svg>
                <span>第三方授权</span>
              </span>
              <span class="furrow-num opacity-70">ε / OAUTH</span>
            </div>

            <h1 class="text-xl leading-tight font-semibold tracking-tight" style="font-family: var(--fr-font-display)">
              {{ processing ? `正在完成 ${providerLabel} 授权` : `${providerLabel} 授权未完成` }}
            </h1>
          </div>

          <div class="furrow-notebook-well p-6 text-center">
            <div
              v-if="processing"
              data-testid="oauth-callback-loading"
              role="status"
              class="space-y-3 py-4"
            >
              <Loader2
                class="mx-auto h-7 w-7 animate-spin"
                style="color: var(--fr-ink)"
                aria-hidden="true"
              />
              <p class="text-sm leading-relaxed" style="color: var(--fr-muted)">
                请稍候，正在验证授权信息并同步你的工作台账号…
              </p>
            </div>

            <div
              v-else
              data-testid="oauth-callback-error"
              role="alert"
              class="space-y-4 py-2"
            >
              <div class="furrow-alert-error flex items-start gap-2 px-3.5 py-3 text-left text-sm">
                <AlertCircle class="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{{ errorMessage }}</span>
              </div>

              <RouterLink
                :to="fallbackPath"
                data-testid="oauth-callback-back-link"
                class="furrow-btn furrow-btn--primary w-full"
              >
                <ArrowLeft class="h-4 w-4" aria-hidden="true" />
                <span>{{ fallbackLabel }}</span>
              </RouterLink>
            </div>
          </div>
        </div>
      </div>

      <IcpFooter class="relative z-10 shrink-0 pb-3" />
    </main>
  </div>
</template>
