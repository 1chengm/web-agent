<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink, useRouter } from 'vue-router';
import {
  AlertCircle,
  AppWindow,
  Check,
  CheckCircle2,
  Eye,
  EyeOff,
  GitFork,
  Loader2,
  Presentation,
} from 'lucide-vue-next';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import BrandLogo from '@/components/BrandLogo.vue';
import GitHubIcon from '@/components/GitHubIcon.vue';
import IcpFooter from '@/components/IcpFooter.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useEmailCountdown } from '@/composables/useEmailCountdown';
import { useAuthStore } from '@/stores/auth';
import { isValidEmail, isValidEmailCode, redirectToExternalUrl } from '@/utils/auth';

const router = useRouter();
const authStore = useAuthStore();

const email = ref('');
const code = ref('');
const nickname = ref('');
const password = ref('');
const confirmPassword = ref('');
const showPassword = ref(false);
const sendingCode = ref(false);
const oauthLoading = ref(false);
const codeSentNotice = ref<string | null>(null);
const localError = ref<string | null>(null);
const countdown = useEmailCountdown();

const displayError = computed(() => localError.value ?? authStore.error);

const passwordChecks = computed(() => ({
  minLen: password.value.length >= 6 && password.value.length <= 128,
  matched: confirmPassword.value.length > 0 && password.value === confirmPassword.value,
}));

const highlights = [
  {
    title: '深度对话与分支探索',
    desc: '多轮长效记忆相伴，随时从任意节点分叉独立对话，自由推演不同创意而不丢失上下文。',
    icon: GitFork,
    accentBg: 'rgba(24, 49, 83, 0.12)',
    accentColor: '#183153',
  },
  {
    title: '实时网页应用创作',
    desc: '用自然语言描绘构想，即时预览并多版本迭代，一键发布上线与随时回退历史版本。',
    icon: AppWindow,
    accentBg: 'rgba(13, 110, 118, 0.12)',
    accentColor: '#0D6E76',
  },
  {
    title: '大纲驱动 PPT 创作',
    desc: '输入主题或上传参考文档，先共创大纲再逐页流式生成，画布微调、切换主题并一键导出 .pptx。',
    icon: Presentation,
    accentBg: 'rgba(181, 62, 36, 0.12)',
    accentColor: '#B53E24',
  },
] as const;

onMounted(() => {
  authStore.error = null;
});

function describeError(err: unknown, fallback: string): string {
  if (err instanceof ApiError) return err.message;
  if (err instanceof Error) return err.message;
  return fallback;
}

async function handleSendCode(): Promise<void> {
  localError.value = null;
  authStore.error = null;
  codeSentNotice.value = null;

  const trimmedEmail = email.value.trim().toLowerCase();
  if (!isValidEmail(trimmedEmail)) {
    localError.value = '请输入有效的邮箱地址';
    return;
  }

  sendingCode.value = true;
  try {
    const res = await authApi.sendEmailCode({
      email: trimmedEmail,
      purpose: 'REGISTER',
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

  const trimmedEmail = email.value.trim().toLowerCase();
  const trimmedCode = code.value.trim();
  const trimmedNickname = nickname.value.trim();

  if (!isValidEmail(trimmedEmail)) {
    localError.value = '请输入有效的邮箱地址';
    return;
  }
  if (!isValidEmailCode(trimmedCode)) {
    localError.value = '请输入 6 位数字验证码';
    return;
  }
  if (trimmedNickname.length > 64) {
    localError.value = '昵称长度不能超过 64 个字符';
    return;
  }
  if (password.value.length < 6 || password.value.length > 128) {
    localError.value = '密码长度至少为 6 个字符';
    return;
  }
  if (password.value !== confirmPassword.value) {
    localError.value = '两次输入的密码不一致';
    return;
  }

  try {
    const payload = trimmedNickname
      ? {
          email: trimmedEmail,
          code: trimmedCode,
          password: password.value,
          nickname: trimmedNickname,
        }
      : {
          email: trimmedEmail,
          code: trimmedCode,
          password: password.value,
        };
    const result = await authStore.register(payload);
    if (result.autoLoggedIn) {
      await router.replace('/');
    } else {
      await router.replace({ name: 'login', query: { registered: '1' } });
    }
  } catch {
    // Error is captured in authStore.error (including 409 conflict)
  }
}

async function handleGitHubLogin(): Promise<void> {
  if (oauthLoading.value) return;
  localError.value = null;
  authStore.error = null;
  oauthLoading.value = true;
  try {
    const res = await authApi.fetchOAuthAuthorizeUrl('github', '/');
    redirectToExternalUrl(res.authorizeUrl);
  } catch (err) {
    localError.value = describeError(err, '无法发起 GitHub 登录，请稍后重试');
    oauthLoading.value = false;
  }
}
</script>

<template>
  <main class="wa-epsilon-stage relative flex min-h-screen flex-col overflow-hidden px-4 pt-10 pb-4 sm:px-6 lg:px-10">
    <div class="wa-epsilon-grid pointer-events-none absolute inset-0 opacity-60" aria-hidden="true" />

    <svg
      class="pointer-events-none absolute -top-20 -left-16 hidden h-[420px] w-[420px] opacity-[0.045] dark:opacity-[0.06] lg:block"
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

    <div class="fixed top-4 right-4 z-20 flex items-center gap-2">
      <ThemeToggle />
    </div>

    <div class="relative z-10 mx-auto flex w-full max-w-6xl flex-1 items-center">
      <div class="grid w-full items-center gap-10 lg:grid-cols-12 lg:gap-12">
        <!-- Left Editorial Showcase Column (Desktop) -->
        <section class="hidden flex-col justify-between space-y-7 pr-2 lg:col-span-7 lg:flex">
          <div class="wa-stagger-1 space-y-4">
            <div class="inline-flex items-center gap-2.5 rounded-full border px-3.5 py-1.5 text-xs font-medium shadow-2xs wa-surface">
              <span class="wa-epsilon-serif text-sm leading-none font-bold text-[#0D6E76] dark:text-[#38B2AC]">
                Ε · ε
              </span>
              <span class="h-3 w-px" style="background-color: var(--wa-border-strong)" aria-hidden="true" />
              <span style="color: var(--wa-text-secondary)">创建你的专属 Epsilon 创意空间</span>
            </div>

            <h2
              class="text-[36px] leading-[1.18] font-bold tracking-tight xl:text-[42px]"
              style="color: var(--wa-text-primary)"
            >
              一个账号，汇聚
              <span class="bg-gradient-to-r from-[#0D6E76] via-[#183153] to-[#B53E24] bg-clip-text text-transparent dark:from-[#4FD1C5] dark:via-[#63B3ED] dark:to-[#F6AD55]">
                思考、构建与表达
              </span>
            </h2>

            <p class="max-w-xl text-[15px] leading-relaxed" style="color: var(--wa-text-secondary)">
              从一次灵光乍现的提问，到可分享的在线网页与可直接演讲的演示文稿，Epsilon 让每一份细微灵感都能从容演进为完整作品。
            </p>
          </div>

          <div class="wa-stagger-2 space-y-3">
            <div
              v-for="item in highlights"
              :key="item.title"
              class="flex items-start gap-3.5 rounded-2xl border p-4 shadow-2xs transition duration-200 hover:-translate-y-0.5 hover:shadow-md wa-elevated"
            >
              <div
                class="flex h-9.5 w-9.5 shrink-0 items-center justify-center rounded-xl"
                :style="{ backgroundColor: item.accentBg, color: item.accentColor }"
              >
                <component :is="item.icon" class="h-4.5 w-4.5 dark:brightness-150" aria-hidden="true" />
              </div>
              <div>
                <h3 class="text-[13.5px] font-semibold" style="color: var(--wa-text-primary)">
                  {{ item.title }}
                </h3>
                <p class="mt-0.5 text-xs leading-relaxed" style="color: var(--wa-text-secondary)">
                  {{ item.desc }}
                </p>
              </div>
            </div>
          </div>

          <div class="wa-stagger-3 flex items-center gap-3 text-xs" style="color: var(--wa-text-muted)">
            <span class="inline-flex items-center gap-1" aria-hidden="true">
              <span class="h-2 w-2 rounded-[2px] bg-[#183153]" />
              <span class="h-2 w-2 rounded-[2px] bg-[#0D6E76]" />
              <span class="h-2 w-2 rounded-[2px] bg-[#EAB028]" />
              <span class="h-2 w-2 rounded-[2px] bg-[#B53E24]" />
            </span>
            <span>一处工作台 · 对话、网页与演示文稿同频协作</span>
          </div>
        </section>

        <!-- Right Register Card -->
        <div class="wa-stagger-2 mx-auto w-full max-w-md lg:col-span-5">
          <div class="relative overflow-hidden rounded-3xl border p-7 shadow-xl shadow-slate-900/[0.06] sm:p-8 wa-elevated">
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
                  注册 Epsilon
                </h1>
                <p class="mt-0.5 text-xs sm:text-sm" style="color: var(--wa-text-secondary)">
                  你的全能创意与构建工作台
                </p>
              </div>
            </div>

            <div
              v-if="codeSentNotice && !displayError"
              role="status"
              data-testid="register-code-sent-banner"
              class="mb-4 flex items-center gap-2 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3.5 py-2.5 text-sm text-emerald-700 dark:text-emerald-300 wa-enter"
            >
              <CheckCircle2 class="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
              <span>{{ codeSentNotice }}</span>
            </div>

            <div
              v-if="displayError"
              id="register-error-alert"
              role="alert"
              class="mb-4 flex items-center gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3.5 py-2.5 text-sm text-red-600 dark:text-red-300 wa-enter"
            >
              <AlertCircle class="h-4 w-4 shrink-0 text-red-500" aria-hidden="true" />
              <span>{{ displayError }}</span>
            </div>

            <form class="space-y-3.5" novalidate @submit.prevent="handleSubmit">
              <div>
                <label
                  for="register-email"
                  class="mb-1.5 block text-sm font-medium"
                  style="color: var(--wa-text-primary)"
                >
                  邮箱地址
                </label>
                <input
                  id="register-email"
                  v-model="email"
                  data-testid="register-email-input"
                  name="email"
                  type="email"
                  autocomplete="email"
                  spellcheck="false"
                  autocorrect="off"
                  autocapitalize="none"
                  enterkeyhint="next"
                  aria-required="true"
                  placeholder="name@example.com"
                  class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-[#0D6E76] wa-surface"
                />
              </div>

              <div>
                <label
                  for="register-code"
                  class="mb-1.5 block text-sm font-medium"
                  style="color: var(--wa-text-primary)"
                >
                  邮箱验证码
                </label>
                <div class="flex items-center gap-2">
                  <input
                    id="register-code"
                    v-model="code"
                    data-testid="register-code-input"
                    name="code"
                    type="text"
                    inputmode="numeric"
                    autocomplete="one-time-code"
                    maxlength="6"
                    enterkeyhint="next"
                    aria-required="true"
                    placeholder="6 位数字验证码"
                    class="min-w-0 flex-1 rounded-xl border px-3.5 py-2.5 text-sm tracking-widest transition focus:border-[#0D6E76] wa-surface"
                  />
                  <button
                    type="button"
                    data-testid="register-send-code-btn"
                    :disabled="sendingCode || countdown.isCountingDown.value"
                    class="inline-flex min-h-10.5 shrink-0 items-center justify-center gap-1.5 rounded-xl border px-3.5 py-2 text-xs font-semibold transition hover:border-[#0D6E76] disabled:cursor-not-allowed disabled:opacity-55 wa-surface"
                    style="color: var(--wa-text-primary)"
                    @click="handleSendCode"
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

              <div>
                <div class="mb-1.5 flex items-center justify-between">
                  <label
                    for="register-nickname"
                    class="block text-sm font-medium"
                    style="color: var(--wa-text-primary)"
                  >
                    昵称
                  </label>
                  <span class="text-xs" style="color: var(--wa-text-muted)">选填</span>
                </div>
                <input
                  id="register-nickname"
                  v-model="nickname"
                  data-testid="register-nickname-input"
                  name="nickname"
                  type="text"
                  maxlength="64"
                  autocomplete="nickname"
                  enterkeyhint="next"
                  placeholder="留空将默认使用邮箱前缀"
                  class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-[#0D6E76] wa-surface"
                />
              </div>

              <div>
                <label
                  for="register-password"
                  class="mb-1.5 block text-sm font-medium"
                  style="color: var(--wa-text-primary)"
                >
                  密码
                </label>
                <p id="register-password-hint" class="mb-1.5 flex items-center gap-1.5 text-xs" style="color: var(--wa-text-muted)">
                  <Check
                    v-if="passwordChecks.minLen"
                    class="h-3.5 w-3.5 text-emerald-500"
                    aria-hidden="true"
                  />
                  <span>至少包含 6 个字符</span>
                </p>
                <div class="relative flex items-center">
                  <input
                    id="register-password"
                    v-model="password"
                    data-testid="register-password-input"
                    name="password"
                    :type="showPassword ? 'text' : 'password'"
                    autocomplete="new-password"
                    enterkeyhint="next"
                    aria-required="true"
                    aria-describedby="register-password-hint"
                    placeholder="至少 6 个字符"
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

              <div>
                <div class="mb-1.5 flex items-center justify-between">
                  <label
                    for="register-confirm"
                    class="block text-sm font-medium"
                    style="color: var(--wa-text-primary)"
                  >
                    确认密码
                  </label>
                  <span
                    v-if="passwordChecks.matched"
                    class="inline-flex items-center gap-1 text-xs font-medium text-emerald-500"
                  >
                    <Check class="h-3.5 w-3.5" aria-hidden="true" />
                    已匹配
                  </span>
                </div>
                <input
                  id="register-confirm"
                  v-model="confirmPassword"
                  data-testid="register-confirm-input"
                  name="confirmPassword"
                  :type="showPassword ? 'text' : 'password'"
                  autocomplete="new-password"
                  enterkeyhint="done"
                  aria-required="true"
                  placeholder="再次输入密码"
                  class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-[#0D6E76] wa-surface"
                />
              </div>

              <button
                type="submit"
                data-testid="register-submit-btn"
                :disabled="authStore.loading || oauthLoading"
                class="mt-2 flex min-h-11 w-full items-center justify-center gap-2 rounded-xl bg-gradient-to-r from-[#183153] via-[#0D6E76] to-[#0D6E76] px-4 py-2.5 text-sm font-semibold text-white shadow-sm transition hover:opacity-95 disabled:cursor-not-allowed disabled:opacity-60"
              >
                <Loader2 v-if="authStore.loading" class="h-4 w-4 animate-spin" aria-hidden="true" />
                <span>{{ authStore.loading ? '注册中...' : '创建账号' }}</span>
              </button>
            </form>

            <div class="my-5 flex items-center gap-3">
              <span class="h-px flex-1" style="background-color: var(--wa-border)" aria-hidden="true" />
              <span class="text-xs" style="color: var(--wa-text-muted)">或快捷登录</span>
              <span class="h-px flex-1" style="background-color: var(--wa-border)" aria-hidden="true" />
            </div>

            <button
              type="button"
              data-testid="github-register-btn"
              :disabled="oauthLoading || authStore.loading"
              class="flex min-h-10.5 w-full items-center justify-center gap-2 rounded-xl border px-4 py-2.5 text-sm font-medium transition hover:border-slate-400/60 hover:shadow-2xs disabled:cursor-not-allowed disabled:opacity-60 wa-surface"
              style="color: var(--wa-text-primary)"
              @click="handleGitHubLogin"
            >
              <Loader2 v-if="oauthLoading" class="h-4 w-4 animate-spin" aria-hidden="true" />
              <GitHubIcon v-else class="h-4.5 w-4.5" />
              <span>{{ oauthLoading ? '正在跳转 GitHub...' : '使用 GitHub 快捷登录' }}</span>
            </button>

            <p class="mt-5 text-center text-sm" style="color: var(--wa-text-secondary)">
              已有账号？
              <RouterLink
                to="/login"
                class="font-semibold underline-offset-4 hover:underline"
                style="color: var(--wa-text-primary)"
              >
                去登录
              </RouterLink>
            </p>
          </div>
        </div>
      </div>
    </div>

    <IcpFooter class="relative z-10 mt-6 shrink-0" />
  </main>
</template>
