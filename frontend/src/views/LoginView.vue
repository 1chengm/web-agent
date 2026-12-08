<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import {
  AlertCircle,
  AppWindow,
  CheckCircle2,
  Eye,
  EyeOff,
  GitFork,
  KeyRound,
  Loader2,
  Mail,
  Presentation,
} from 'lucide-vue-next';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import BrandLogo from '@/components/BrandLogo.vue';
import GitHubIcon from '@/components/GitHubIcon.vue';
import IcpFooter from '@/components/IcpFooter.vue';
import QqIcon from '@/components/QqIcon.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useEmailCountdown } from '@/composables/useEmailCountdown';
import { useAuthStore } from '@/stores/auth';
import {
  isValidEmail,
  isValidEmailCode,
  redirectToExternalUrl,
  safeRedirect,
} from '@/utils/auth';

type LoginTab = 'password' | 'email-code';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();

const activeTab = ref<LoginTab>('password');

// Password login state
const account = ref('');
const password = ref('');
const showPassword = ref(false);

// Email-code login state
const codeEmail = ref('');
const emailCode = ref('');
const sendingCode = ref(false);
const codeSentNotice = ref<string | null>(null);
const countdown = useEmailCountdown();

// OAuth & error state
type OAuthProviderKey = 'github' | 'qq';
const oauthLoadingProvider = ref<OAuthProviderKey | null>(null);
const oauthLoading = computed(() => oauthLoadingProvider.value !== null);
const localError = ref<string | null>(null);

const justRegistered = computed(() => route.query.registered === '1');
const justResetPassword = computed(() => route.query.reset === '1');
const oauthErrorQuery = computed(() => {
  const err = route.query.oauthError;
  return typeof err === 'string' && err.trim().length > 0 ? err.trim() : null;
});
const displayError = computed(
  () => localError.value ?? authStore.error ?? oauthErrorQuery.value,
);

const capabilities = [
  {
    index: '01',
    title: '深度对话与分支探索',
    desc: '多轮长效记忆相伴，随时从任意节点分叉独立对话，自由推演不同方案而不丢失前文脉络。',
    icon: GitFork,
    accentBg: 'rgba(24, 49, 83, 0.12)',
    accentColor: '#183153',
    accentDot: '#183153',
  },
  {
    index: '02',
    title: '实时网页应用创作',
    desc: '用自然语言描绘构想，即时生成可交互网页应用，边预览边迭代，一键发布并随时回退历史版本。',
    icon: AppWindow,
    accentBg: 'rgba(13, 110, 118, 0.12)',
    accentColor: '#0D6E76',
    accentDot: '#0D6E76',
  },
  {
    index: '03',
    title: '大纲驱动 PPT 创作',
    desc: '输入主题或上传参考文档，先共创清晰大纲，再逐页流式生成、画布微调与主题切换，一键导出可编辑 .pptx。',
    icon: Presentation,
    accentBg: 'rgba(181, 62, 36, 0.12)',
    accentColor: '#B53E24',
    accentDot: '#EAB028',
  },
] as const;

onMounted(() => {
  authStore.error = null;
});

function switchTab(tab: LoginTab): void {
  if (activeTab.value === tab) return;
  activeTab.value = tab;
  localError.value = null;
  authStore.error = null;
  codeSentNotice.value = null;
}

function describeError(err: unknown, fallback: string): string {
  if (err instanceof ApiError) return err.message;
  if (err instanceof Error) return err.message;
  return fallback;
}

async function handleSendLoginCode(): Promise<void> {
  localError.value = null;
  authStore.error = null;
  codeSentNotice.value = null;

  const trimmedEmail = codeEmail.value.trim().toLowerCase();
  if (!isValidEmail(trimmedEmail)) {
    localError.value = '请输入有效的邮箱地址';
    return;
  }

  sendingCode.value = true;
  try {
    const res = await authApi.sendEmailCode({
      email: trimmedEmail,
      purpose: 'LOGIN',
    });
    countdown.start(res.cooldownSeconds || 60);
    codeSentNotice.value = '验证码已发送，请查收邮件。';
  } catch (err) {
    localError.value = describeError(err, '验证码发送失败，请稍后重试');
  } finally {
    sendingCode.value = false;
  }
}

async function handleSubmit(): Promise<void> {
  localError.value = null;
  authStore.error = null;

  if (activeTab.value === 'password') {
    const trimmedAccount = account.value.trim();
    if (!trimmedAccount || !password.value) {
      localError.value = '请输入邮箱和密码';
      return;
    }

    try {
      await authStore.login({
        account: trimmedAccount,
        password: password.value,
      });
      await router.replace(safeRedirect(route.query.redirect));
    } catch {
      // Error is captured in authStore.error
    }
    return;
  }

  const trimmedEmail = codeEmail.value.trim().toLowerCase();
  const trimmedCode = emailCode.value.trim();
  if (!isValidEmail(trimmedEmail)) {
    localError.value = '请输入有效的邮箱地址';
    return;
  }
  if (!isValidEmailCode(trimmedCode)) {
    localError.value = '请输入 6 位数字验证码';
    return;
  }

  try {
    await authStore.loginWithEmailCode({
      email: trimmedEmail,
      code: trimmedCode,
    });
    await router.replace(safeRedirect(route.query.redirect));
  } catch {
    // Error is captured in authStore.error (including 404 "该邮箱尚未注册")
  }
}

async function handleOAuthLogin(provider: OAuthProviderKey): Promise<void> {
  if (oauthLoading.value) return;
  localError.value = null;
  authStore.error = null;
  oauthLoadingProvider.value = provider;
  const label = provider === 'github' ? 'GitHub' : 'QQ';
  try {
    const res = await authApi.fetchOAuthAuthorizeUrl(
      provider,
      safeRedirect(route.query.redirect),
    );
    redirectToExternalUrl(res.authorizeUrl);
  } catch (err) {
    localError.value = describeError(err, `无法发起 ${label} 登录，请稍后重试`);
    oauthLoadingProvider.value = null;
  }
}
</script>

<template>
  <main class="wa-epsilon-stage relative flex min-h-screen flex-col overflow-hidden px-4 pt-10 pb-4 sm:px-6 lg:px-10">
    <!-- Subtle Editorial Architectural Grid Backdrop -->
    <div class="wa-epsilon-grid pointer-events-none absolute inset-0 opacity-60" aria-hidden="true" />

    <!-- Subtle Decorative Geometric ε Emblem Watermark -->
    <svg
      class="pointer-events-none absolute -bottom-24 -left-20 hidden h-[440px] w-[440px] opacity-[0.045] dark:opacity-[0.06] lg:block"
      viewBox="0 0 64 64"
      fill="none"
      aria-hidden="true"
    >
      <path d="M20.5 21.5 A11.5 11.5 0 0 1 32 10" stroke="#183153" stroke-width="8" />
      <path d="M32 10 A11.5 11.5 0 0 1 43.5 21.5" stroke="#0D6E76" stroke-width="8" />
      <path d="M20.5 21.5 A11.5 11.5 0 0 0 32 32.5 H37.5" stroke="#0D6E76" stroke-width="8" />
      <path d="M32 32.5 A11.5 11.5 0 0 0 20.5 43.5" stroke="#0D6E76" stroke-width="8" />
      <path d="M20.5 43.5 A11.5 11.5 0 0 0 43.5 43.5" stroke="#B53E24" stroke-width="8" />
      <rect x="43" y="30.2" width="4" height="4" fill="#0D6E76" />
      <rect x="37.5" y="36.8" width="4.4" height="4.4" fill="#EAB028" />
    </svg>

    <!-- Top Right Theme Control -->
    <div class="fixed top-4 right-4 z-20 flex items-center gap-2">
      <ThemeToggle />
    </div>

    <div class="relative z-10 mx-auto flex w-full max-w-6xl flex-1 items-center">
      <div class="grid w-full items-center gap-10 lg:grid-cols-12 lg:gap-12">
        <!-- Left Editorial Showcase Column (Desktop) -->
        <section class="hidden flex-col justify-between space-y-8 pr-2 lg:col-span-7 lg:flex">
          <div class="wa-stagger-1 space-y-5">
            <!-- Brand Eyebrow Pill -->
            <div class="inline-flex items-center gap-2.5 rounded-full border px-3.5 py-1.5 text-xs font-medium shadow-2xs wa-surface">
              <span class="wa-epsilon-serif text-sm leading-none font-bold text-[#0D6E76] dark:text-[#38B2AC]">
                Ε · ε
              </span>
              <span class="h-3 w-px" style="background-color: var(--wa-border-strong)" aria-hidden="true" />
              <span style="color: var(--wa-text-secondary)">Epsilon 伊普西隆 · 以微见著，把灵感变成作品</span>
            </div>

            <h2
              class="text-[36px] leading-[1.18] font-bold tracking-tight xl:text-[42px]"
              style="color: var(--wa-text-primary)"
            >
              从一念微光，到
              <span class="bg-gradient-to-r from-[#183153] via-[#0D6E76] to-[#B53E24] bg-clip-text text-transparent dark:from-[#63B3ED] dark:via-[#4FD1C5] dark:to-[#F6AD55]">
                完整可交付的作品
              </span>
            </h2>

            <p
              class="max-w-xl text-[15px] leading-relaxed"
              style="color: var(--wa-text-secondary)"
            >
              在数学与设计中，<span class="wa-epsilon-serif font-semibold" style="color: var(--wa-text-primary)">ε</span> 代表最初的一点精准增量。Epsilon 将你的每一次构思自然延展为深度对话、可交互网页与精良演示文稿——想到即可见，微调即成型。
            </p>
          </div>

          <!-- Three Core Product Capabilities -->
          <div class="wa-stagger-2 grid gap-3.5 sm:grid-cols-3">
            <div
              v-for="item in capabilities"
              :key="item.index"
              class="group relative flex flex-col justify-between overflow-hidden rounded-2xl border p-4 shadow-2xs transition duration-200 hover:-translate-y-0.5 hover:shadow-md wa-elevated"
            >
              <span
                class="absolute top-0 left-4 h-[2.5px] w-10 rounded-b-full opacity-80 transition-all duration-200 group-hover:w-16"
                :style="{ backgroundColor: item.accentDot }"
                aria-hidden="true"
              />

              <div>
                <div class="mb-3 flex items-center justify-between">
                  <div
                    class="inline-flex h-9 w-9 items-center justify-center rounded-xl"
                    :style="{ backgroundColor: item.accentBg, color: item.accentColor }"
                  >
                    <component :is="item.icon" class="h-4.5 w-4.5 dark:brightness-150" aria-hidden="true" />
                  </div>
                  <span class="font-mono text-[11px] font-semibold opacity-55" style="color: var(--wa-text-muted)">
                    {{ item.index }}
                  </span>
                </div>

                <h3 class="text-[13.5px] font-semibold tracking-tight" style="color: var(--wa-text-primary)">
                  {{ item.title }}
                </h3>
                <p class="mt-1.5 text-[12px] leading-relaxed" style="color: var(--wa-text-secondary)">
                  {{ item.desc }}
                </p>
              </div>
            </div>
          </div>

          <!-- Bottom Human-Centric Product Promise -->
          <div class="wa-stagger-3 flex items-center gap-3 pt-1 text-xs" style="color: var(--wa-text-muted)">
            <span class="inline-flex items-center gap-1" aria-hidden="true">
              <span class="h-2 w-2 rounded-[2px] bg-[#183153]" />
              <span class="h-2 w-2 rounded-[2px] bg-[#0D6E76]" />
              <span class="h-2 w-2 rounded-[2px] bg-[#EAB028]" />
              <span class="h-2 w-2 rounded-[2px] bg-[#B53E24]" />
            </span>
            <span>一处工作台 · 对话、网页与演示文稿同频协作，让创意顺畅落地</span>
          </div>
        </section>

        <!-- Right Auth Form Card -->
        <div class="wa-stagger-2 mx-auto w-full max-w-md lg:col-span-5">
          <div class="relative overflow-hidden rounded-3xl border p-7 shadow-xl shadow-slate-900/[0.06] sm:p-8 wa-elevated">
            <!-- Four-tone Epsilon Signature Bar -->
            <div class="absolute top-0 right-0 left-0 flex h-1" aria-hidden="true">
              <span class="flex-1 bg-[#183153]" />
              <span class="flex-1 bg-[#0D6E76]" />
              <span class="flex-1 bg-[#EAB028]" />
              <span class="flex-1 bg-[#B53E24]" />
            </div>

            <div class="mb-5 flex items-center gap-3.5 pt-1">
              <BrandLogo size-class="h-11 w-11 rounded-2xl shadow-md" />
              <div>
                <h1 class="text-xl font-bold tracking-tight" style="color: var(--wa-text-primary)">
                  登录 Epsilon
                </h1>
                <p class="mt-0.5 text-xs sm:text-sm" style="color: var(--wa-text-secondary)">
                  你的全能创意与构建工作台
                </p>
              </div>
            </div>

            <!-- Login Mode Tabs -->
            <div
              role="tablist"
              aria-label="登录方式"
              class="mb-5 grid grid-cols-2 gap-1 rounded-xl p-1 wa-subtle"
            >
              <button
                type="button"
                role="tab"
                data-testid="login-tab-password"
                :aria-selected="activeTab === 'password'"
                class="inline-flex min-h-9 items-center justify-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition"
                :class="activeTab === 'password' ? 'shadow-2xs wa-surface' : 'hover:opacity-80'"
                :style="
                  activeTab === 'password'
                    ? 'color: var(--wa-text-primary)'
                    : 'color: var(--wa-text-secondary)'
                "
                @click="switchTab('password')"
              >
                <KeyRound class="h-3.5 w-3.5" aria-hidden="true" />
                <span>密码登录</span>
              </button>

              <button
                type="button"
                role="tab"
                data-testid="login-tab-email-code"
                :aria-selected="activeTab === 'email-code'"
                class="inline-flex min-h-9 items-center justify-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition"
                :class="activeTab === 'email-code' ? 'shadow-2xs wa-surface' : 'hover:opacity-80'"
                :style="
                  activeTab === 'email-code'
                    ? 'color: var(--wa-text-primary)'
                    : 'color: var(--wa-text-secondary)'
                "
                @click="switchTab('email-code')"
              >
                <Mail class="h-3.5 w-3.5" aria-hidden="true" />
                <span>验证码登录</span>
              </button>
            </div>

            <div
              v-if="justRegistered"
              role="status"
              data-testid="login-registered-banner"
              class="mb-4 flex items-center gap-2 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3.5 py-2.5 text-sm text-emerald-700 dark:text-emerald-300 wa-enter"
            >
              <CheckCircle2 class="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
              <span>注册成功，请登录您的账号。</span>
            </div>

            <div
              v-if="justResetPassword"
              role="status"
              data-testid="login-reset-banner"
              class="mb-4 flex items-center gap-2 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3.5 py-2.5 text-sm text-emerald-700 dark:text-emerald-300 wa-enter"
            >
              <CheckCircle2 class="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
              <span>密码已重置，请使用新密码登录。</span>
            </div>

            <div
              v-if="codeSentNotice && !displayError"
              role="status"
              data-testid="login-code-sent-banner"
              class="mb-4 flex items-center gap-2 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3.5 py-2.5 text-sm text-emerald-700 dark:text-emerald-300 wa-enter"
            >
              <CheckCircle2 class="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
              <span>{{ codeSentNotice }}</span>
            </div>

            <div
              v-if="displayError"
              id="login-error-alert"
              role="alert"
              class="mb-4 flex items-center gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3.5 py-2.5 text-sm text-red-600 dark:text-red-300 wa-enter"
            >
              <AlertCircle class="h-4 w-4 shrink-0 text-red-500" aria-hidden="true" />
              <span>{{ displayError }}</span>
            </div>

            <form class="space-y-4" novalidate @submit.prevent="handleSubmit">
              <template v-if="activeTab === 'password'">
                <div>
                  <label
                    for="login-account"
                    class="mb-1.5 block text-sm font-medium"
                    style="color: var(--wa-text-primary)"
                  >
                    邮箱账号
                  </label>
                  <input
                    id="login-account"
                    v-model="account"
                    data-testid="login-account-input"
                    name="account"
                    type="email"
                    autocomplete="email"
                    spellcheck="false"
                    autocorrect="off"
                    autocapitalize="none"
                    enterkeyhint="next"
                    aria-required="true"
                    :aria-invalid="Boolean(displayError)"
                    :aria-describedby="displayError ? 'login-error-alert' : undefined"
                    placeholder="请输入注册邮箱"
                    class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-[#0D6E76] wa-surface"
                  />
                </div>

                <div>
                  <div class="mb-1.5 flex items-center justify-between">
                    <label
                      for="login-password"
                      class="block text-sm font-medium"
                      style="color: var(--wa-text-primary)"
                    >
                      密码
                    </label>
                    <RouterLink
                      to="/forgot-password"
                      data-testid="forgot-password-link"
                      class="text-xs font-medium underline-offset-4 transition hover:underline"
                      style="color: var(--wa-text-secondary)"
                    >
                      忘记密码？
                    </RouterLink>
                  </div>
                  <div class="relative flex items-center">
                    <input
                      id="login-password"
                      v-model="password"
                      data-testid="login-password-input"
                      name="password"
                      :type="showPassword ? 'text' : 'password'"
                      autocomplete="current-password"
                      enterkeyhint="done"
                      aria-required="true"
                      :aria-invalid="Boolean(displayError)"
                      :aria-describedby="displayError ? 'login-error-alert' : undefined"
                      placeholder="请输入密码"
                      class="w-full rounded-xl border py-2.5 pr-10 pl-3.5 text-sm transition focus:border-[#0D6E76] wa-surface"
                    />
                    <button
                      type="button"
                      :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                      :aria-pressed="showPassword"
                      class="absolute right-2 inline-flex h-7 w-7 items-center justify-center rounded-lg transition hover:opacity-80"
                      style="color: var(--wa-text-muted)"
                      @click="showPassword = !showPassword"
                    >
                      <EyeOff v-if="showPassword" class="h-4 w-4" aria-hidden="true" />
                      <Eye v-else class="h-4 w-4" aria-hidden="true" />
                    </button>
                  </div>
                </div>
              </template>

              <template v-else>
                <div>
                  <label
                    for="login-email"
                    class="mb-1.5 block text-sm font-medium"
                    style="color: var(--wa-text-primary)"
                  >
                    邮箱地址
                  </label>
                  <input
                    id="login-email"
                    v-model="codeEmail"
                    data-testid="login-email-input"
                    name="email"
                    type="email"
                    autocomplete="email"
                    spellcheck="false"
                    autocorrect="off"
                    autocapitalize="none"
                    enterkeyhint="next"
                    aria-required="true"
                    :aria-invalid="Boolean(displayError)"
                    :aria-describedby="displayError ? 'login-error-alert' : undefined"
                    placeholder="请输入已注册的邮箱"
                    class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-[#0D6E76] wa-surface"
                  />
                </div>

                <div>
                  <label
                    for="login-code"
                    class="mb-1.5 block text-sm font-medium"
                    style="color: var(--wa-text-primary)"
                  >
                    邮箱验证码
                  </label>
                  <div class="flex items-center gap-2">
                    <input
                      id="login-code"
                      v-model="emailCode"
                      data-testid="login-code-input"
                      name="code"
                      type="text"
                      inputmode="numeric"
                      autocomplete="one-time-code"
                      maxlength="6"
                      enterkeyhint="done"
                      aria-required="true"
                      :aria-invalid="Boolean(displayError)"
                      :aria-describedby="displayError ? 'login-error-alert' : undefined"
                      placeholder="6 位数字验证码"
                      class="min-w-0 flex-1 rounded-xl border px-3.5 py-2.5 text-sm tracking-widest transition focus:border-[#0D6E76] wa-surface"
                    />
                    <button
                      type="button"
                      data-testid="login-send-code-btn"
                      :disabled="sendingCode || countdown.isCountingDown.value"
                      class="inline-flex min-h-10.5 shrink-0 items-center justify-center gap-1.5 rounded-xl border px-3.5 py-2 text-xs font-semibold transition hover:border-[#0D6E76] disabled:cursor-not-allowed disabled:opacity-55 wa-surface"
                      style="color: var(--wa-text-primary)"
                      @click="handleSendLoginCode"
                    >
                      <Loader2 v-if="sendingCode" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                      <span>
                        {{
                          countdown.isCountingDown.value
                            ? `${countdown.remainingSeconds.value}s 后重发`
                            : sendingCode
                              ? '发送中...'
                              : '获取验证码'
                        }}
                      </span>
                    </button>
                  </div>
                </div>
              </template>

              <button
                type="submit"
                data-testid="login-submit-btn"
                :disabled="authStore.loading || oauthLoading"
                class="mt-2 flex min-h-11 w-full items-center justify-center gap-2 rounded-xl bg-gradient-to-r from-[#183153] via-[#0D6E76] to-[#0D6E76] px-4 py-2.5 text-sm font-semibold text-white shadow-sm transition hover:opacity-95 disabled:cursor-not-allowed disabled:opacity-60"
              >
                <Loader2 v-if="authStore.loading" class="h-4 w-4 animate-spin" aria-hidden="true" />
                <span>
                  {{
                    authStore.loading
                      ? '登录中...'
                      : activeTab === 'password'
                        ? '进入工作台'
                        : '验证并登录'
                  }}
                </span>
              </button>
            </form>

            <!-- OAuth Divider & Third-Party Login (GitHub / QQ) -->
            <div class="my-5 flex items-center gap-3">
              <span class="h-px flex-1" style="background-color: var(--wa-border)" aria-hidden="true" />
              <span class="text-xs" style="color: var(--wa-text-muted)">或使用第三方账号</span>
              <span class="h-px flex-1" style="background-color: var(--wa-border)" aria-hidden="true" />
            </div>

            <div class="grid grid-cols-2 gap-2.5">
              <button
                type="button"
                data-testid="github-login-btn"
                :disabled="oauthLoading || authStore.loading"
                class="flex min-h-10.5 w-full items-center justify-center gap-2 rounded-xl border px-3 py-2.5 text-sm font-medium transition hover:border-slate-400/60 hover:shadow-2xs disabled:cursor-not-allowed disabled:opacity-60 wa-surface"
                style="color: var(--wa-text-primary)"
                @click="handleOAuthLogin('github')"
              >
                <Loader2
                  v-if="oauthLoadingProvider === 'github'"
                  class="h-4 w-4 animate-spin"
                  aria-hidden="true"
                />
                <GitHubIcon v-else class="h-4.5 w-4.5" />
                <span>{{ oauthLoadingProvider === 'github' ? '跳转中...' : 'GitHub 登录' }}</span>
              </button>

              <button
                type="button"
                data-testid="qq-login-btn"
                :disabled="oauthLoading || authStore.loading"
                class="flex min-h-10.5 w-full items-center justify-center gap-2 rounded-xl border px-3 py-2.5 text-sm font-medium transition hover:border-[#12B7F5]/60 hover:shadow-2xs disabled:cursor-not-allowed disabled:opacity-60 wa-surface"
                style="color: var(--wa-text-primary)"
                @click="handleOAuthLogin('qq')"
              >
                <Loader2
                  v-if="oauthLoadingProvider === 'qq'"
                  class="h-4 w-4 animate-spin text-[#12B7F5]"
                  aria-hidden="true"
                />
                <QqIcon v-else class="h-4.5 w-4.5 text-[#12B7F5]" />
                <span>{{ oauthLoadingProvider === 'qq' ? '跳转中...' : 'QQ 登录' }}</span>
              </button>
            </div>

            <p class="mt-6 text-center text-sm" style="color: var(--wa-text-secondary)">
              还没有账号？
              <RouterLink
                to="/register"
                class="font-semibold underline-offset-4 hover:underline"
                style="color: var(--wa-text-primary)"
              >
                立即注册
              </RouterLink>
            </p>
          </div>
        </div>
      </div>
    </div>

    <IcpFooter class="relative z-10 mt-6 shrink-0" />
  </main>
</template>
