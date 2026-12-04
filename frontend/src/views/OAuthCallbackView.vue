<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import { AlertCircle, ArrowLeft, Loader2 } from 'lucide-vue-next';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import BrandLogo from '@/components/BrandLogo.vue';
import IcpFooter from '@/components/IcpFooter.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useAuthStore } from '@/stores/auth';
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
  <main class="wa-epsilon-stage relative flex min-h-screen flex-col overflow-hidden px-4 pt-10 pb-4 sm:px-6">
    <div class="wa-epsilon-grid pointer-events-none absolute inset-0 opacity-60" aria-hidden="true" />

    <div class="fixed top-4 right-4 z-20 flex items-center gap-2">
      <ThemeToggle />
    </div>

    <div class="relative z-10 mx-auto flex w-full max-w-md flex-1 items-center">
      <div class="relative w-full overflow-hidden rounded-3xl border p-8 text-center shadow-xl shadow-slate-900/[0.06] wa-elevated">
        <!-- Four-tone Epsilon Signature Bar -->
        <div class="absolute top-0 right-0 left-0 flex h-1" aria-hidden="true">
          <span class="flex-1 bg-[#183153]" />
          <span class="flex-1 bg-[#0D6E76]" />
          <span class="flex-1 bg-[#EAB028]" />
          <span class="flex-1 bg-[#B53E24]" />
        </div>

        <div class="mx-auto mb-5 flex justify-center pt-1">
          <BrandLogo size-class="h-12 w-12 rounded-2xl shadow-md" />
        </div>

        <div
          v-if="processing"
          data-testid="oauth-callback-loading"
          role="status"
          class="space-y-3 py-3"
        >
          <Loader2 class="mx-auto h-7 w-7 animate-spin text-[#0D6E76]" aria-hidden="true" />
          <h1 class="text-lg font-bold tracking-tight" style="color: var(--wa-text-primary)">
            正在完成 {{ providerLabel }} 授权
          </h1>
          <p class="text-xs leading-relaxed" style="color: var(--wa-text-secondary)">
            请稍候，我们正在验证授权信息并同步你的工作台账号…
          </p>
        </div>

        <div
          v-else
          data-testid="oauth-callback-error"
          role="alert"
          class="space-y-4 py-2"
        >
          <div class="mx-auto flex h-11 w-11 items-center justify-center rounded-2xl bg-red-500/10 text-red-500">
            <AlertCircle class="h-6 w-6" aria-hidden="true" />
          </div>
          <div class="space-y-1.5">
            <h1 class="text-lg font-bold tracking-tight" style="color: var(--wa-text-primary)">
              {{ providerLabel }} 授权未完成
            </h1>
            <p class="text-sm leading-relaxed text-red-600 dark:text-red-300">
              {{ errorMessage }}
            </p>
          </div>
          <RouterLink
            :to="fallbackPath"
            data-testid="oauth-callback-back-link"
            class="mt-2 inline-flex min-h-10.5 w-full items-center justify-center gap-1.5 rounded-xl bg-gradient-to-r from-[#183153] via-[#0D6E76] to-[#0D6E76] px-4 py-2.5 text-sm font-semibold text-white shadow-sm transition hover:opacity-95"
          >
            <ArrowLeft class="h-4 w-4" aria-hidden="true" />
            <span>{{ fallbackLabel }}</span>
          </RouterLink>
        </div>
      </div>
    </div>

    <IcpFooter class="relative z-10 mt-6 shrink-0" />
  </main>
</template>
