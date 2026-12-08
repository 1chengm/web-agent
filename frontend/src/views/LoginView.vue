<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink, useRoute, useRouter } from 'vue-router';
import {
  AlertCircle,
  CheckCircle2,
  Eye,
  EyeOff,
  KeyRound,
  Loader2,
  Mail,
} from 'lucide-vue-next';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import BrandLogo from '@/components/BrandLogo.vue';
import FurrowCanvas from '@/components/FurrowCanvas.vue';
import GitHubIcon from '@/components/GitHubIcon.vue';
import IcpFooter from '@/components/IcpFooter.vue';
import QqIcon from '@/components/QqIcon.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useEmailCountdown } from '@/composables/useEmailCountdown';
import { useAuthStore } from '@/stores/auth';
import '@/styles/furrow-auth.css';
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
    marker: 'disc',
    title: '深度对话与分支探索',
    desc: '多轮长效记忆相伴，随时从任意节点分叉独立对话，自由推演不同方案而不丢失前文脉络。',
  },
  {
    marker: 'diamond',
    title: '实时网页应用创作',
    desc: '用自然语言描绘构想，即时生成可交互网页应用，边预览边迭代，一键发布并随时回退历史版本。',
  },
  {
    marker: 'triangle',
    title: '大纲驱动 PPT 创作',
    desc: '输入主题或上传参考文档，先共创清晰大纲，再逐页流式生成、画布微调与主题切换，一键导出可编辑 .pptx。',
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
  <div class="furrow-page relative flex min-h-dvh flex-col">
    <!-- Single-row Furrow Topbar -->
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

        <div class="flex items-center gap-3">
          <ThemeToggle />
        </div>
      </div>
    </header>

    <!-- Full-Bleed Procedural Survey Stage -->
    <main class="relative flex flex-1 flex-col justify-between overflow-x-clip">
      <FurrowCanvas variant="split" />

      <div class="relative z-10 mx-auto flex w-full max-w-6xl flex-1 items-center px-5 py-10 sm:px-8 lg:py-14">
        <div class="grid w-full items-center gap-12 lg:grid-cols-12 lg:gap-14">
          <!-- Left Editorial Column (Desktop) -->
          <section class="hidden flex-col space-y-8 lg:col-span-7 lg:flex">
            <div class="space-y-4">
              <h2 class="furrow-display text-[42px] xl:text-[50px]">
                从一念微光，<br />到完整可交付的作品
              </h2>
              <p class="furrow-lead text-[16px]">
                在数学与设计中，<span class="font-semibold" style="color: var(--fr-ink)">ε</span> 代表最初的一点精准增量。Epsilon 将你的每一次构思自然延展为深度对话、可交互网页与精良演示文稿，想到即可见，微调即成型。
              </p>
            </div>

            <!-- Ruled Capability Ledger (1px ink rule + geometric markers) -->
            <ul class="furrow-ruled max-w-xl">
              <li
                v-for="item in capabilities"
                :key="item.title"
                class="furrow-ruled-item flex items-start gap-3.5 py-4"
              >
                <span class="mt-1.5 inline-flex h-3 w-3 shrink-0 items-center justify-center" aria-hidden="true">
                  <svg v-if="item.marker === 'disc'" viewBox="0 0 10 10" class="h-2 w-2">
                    <circle cx="5" cy="5" r="4" style="fill: var(--fr-ink)" />
                  </svg>
                  <svg v-else-if="item.marker === 'diamond'" viewBox="0 0 10 10" class="h-2.5 w-2.5">
                    <polygon points="5,0.5 9.5,5 5,9.5 0.5,5" style="fill: var(--fr-ink)" />
                  </svg>
                  <svg v-else viewBox="0 0 10 10" class="h-2.5 w-2.5">
                    <polygon points="5,1 9.5,9 0.5,9" style="fill: var(--fr-ink)" />
                  </svg>
                </span>
                <div class="min-w-0">
                  <h3 class="text-[15px] font-semibold" style="color: var(--fr-ink)">
                    {{ item.title }}
                  </h3>
                  <p class="mt-1 text-[13.5px] leading-relaxed" style="color: var(--fr-muted)">
                    {{ item.desc }}
                  </p>
                </div>
              </li>
            </ul>
          </section>

          <!-- Right Furrow Waterproof Notebook Auth Card -->
          <div class="mx-auto w-full max-w-[430px] lg:col-span-5 lg:mx-0 lg:ml-auto">
            <div class="furrow-entry">
              <!-- Jet-black Ink Header Band -->
              <div class="furrow-entry-head">
                <div class="mb-3 flex items-center justify-between gap-2 text-xs">
                  <span class="inline-flex items-center gap-2 font-medium opacity-90">
                    <svg viewBox="0 0 10 10" class="h-2 w-2 shrink-0" aria-hidden="true">
                      <circle cx="5" cy="5" r="4" style="fill: var(--fr-accent)" />
                    </svg>
                    <span>账号进入</span>
                  </span>
                  <span class="furrow-num opacity-70">ε / LOGIN</span>
                </div>

                <h1 class="text-[26px] leading-tight font-semibold tracking-tight" style="font-family: var(--fr-font-display)">
                  登录 Epsilon
                </h1>
                <p class="mt-1 text-xs opacity-75">
                  输入账号信息以打开你的创意与构建工作台
                </p>
              </div>

              <!-- Segmented Login Mode Tabs -->
              <div
                role="tablist"
                aria-label="登录方式"
                class="furrow-tabs"
              >
                <button
                  type="button"
                  role="tab"
                  data-testid="login-tab-password"
                  :aria-selected="activeTab === 'password'"
                  class="furrow-tab"
                  @click="switchTab('password')"
                >
                  <KeyRound class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  <span>密码登录</span>
                </button>

                <button
                  type="button"
                  role="tab"
                  data-testid="login-tab-email-code"
                  :aria-selected="activeTab === 'email-code'"
                  class="furrow-tab"
                  @click="switchTab('email-code')"
                >
                  <Mail class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  <span>验证码登录</span>
                </button>
              </div>

              <!-- Notebook Grid Form Surface -->
              <div class="furrow-notebook-well p-6">
                <div
                  v-if="justRegistered"
                  role="status"
                  data-testid="login-registered-banner"
                  class="furrow-alert-success mb-4 flex items-center gap-2 px-3 py-2.5 text-sm wa-enter"
                >
                  <CheckCircle2 class="h-4 w-4 shrink-0" aria-hidden="true" />
                  <span>注册成功，请登录您的账号。</span>
                </div>

                <div
                  v-if="justResetPassword"
                  role="status"
                  data-testid="login-reset-banner"
                  class="furrow-alert-success mb-4 flex items-center gap-2 px-3 py-2.5 text-sm wa-enter"
                >
                  <CheckCircle2 class="h-4 w-4 shrink-0" aria-hidden="true" />
                  <span>密码已重置，请使用新密码登录。</span>
                </div>

                <div
                  v-if="codeSentNotice && !displayError"
                  role="status"
                  data-testid="login-code-sent-banner"
                  class="furrow-alert-success mb-4 flex items-center gap-2 px-3 py-2.5 text-sm wa-enter"
                >
                  <CheckCircle2 class="h-4 w-4 shrink-0" aria-hidden="true" />
                  <span>{{ codeSentNotice }}</span>
                </div>

                <div
                  v-if="displayError"
                  id="login-error-alert"
                  role="alert"
                  class="furrow-alert-error mb-4 flex items-center gap-2 px-3 py-2.5 text-sm wa-enter"
                >
                  <AlertCircle class="h-4 w-4 shrink-0" aria-hidden="true" />
                  <span>{{ displayError }}</span>
                </div>

                <form class="space-y-3.5" novalidate @submit.prevent="handleSubmit">
                  <template v-if="activeTab === 'password'">
                    <div class="furrow-field">
                      <label for="login-account" class="furrow-field-label">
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
                        placeholder="name@example.com"
                        class="furrow-field-input"
                      />
                    </div>

                    <div>
                      <div class="furrow-field">
                        <label for="login-password" class="furrow-field-label">
                          密码
                        </label>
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
                          class="furrow-field-input pr-11"
                        />
                        <button
                          type="button"
                          :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                          :aria-pressed="showPassword"
                          class="absolute right-2 bottom-2.5 inline-flex h-8 w-8 items-center justify-center rounded-md transition-opacity hover:opacity-75"
                          style="color: var(--fr-muted)"
                          @click="showPassword = !showPassword"
                        >
                          <EyeOff v-if="showPassword" class="h-4 w-4" aria-hidden="true" />
                          <Eye v-else class="h-4 w-4" aria-hidden="true" />
                        </button>
                      </div>
                      <div class="mt-1.5 flex justify-end">
                        <RouterLink
                          to="/forgot-password"
                          data-testid="forgot-password-link"
                          class="furrow-link text-xs font-medium underline-offset-4 hover:underline"
                          style="color: var(--fr-muted)"
                        >
                          忘记密码？
                        </RouterLink>
                      </div>
                    </div>
                  </template>

                  <template v-else>
                    <div class="furrow-field">
                      <label for="login-email" class="furrow-field-label">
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
                        class="furrow-field-input"
                      />
                    </div>

                    <div class="flex items-stretch gap-2">
                      <div class="furrow-field min-w-0 flex-1">
                        <label for="login-code" class="furrow-field-label">
                          邮箱验证码
                        </label>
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
                          placeholder="6 位数字"
                          class="furrow-field-input furrow-field-input--code"
                        />
                      </div>
                      <button
                        type="button"
                        data-testid="login-send-code-btn"
                        :disabled="sendingCode || countdown.isCountingDown.value"
                        class="furrow-btn shrink-0 px-3.5"
                        style="min-height: 54px"
                        @click="handleSendLoginCode"
                      >
                        <Loader2 v-if="sendingCode" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                        <span>
                          {{
                            countdown.isCountingDown.value
                              ? `${countdown.remainingSeconds.value}s 后重发`
                              : sendingCode
                                ? '发送中'
                                : '获取验证码'
                          }}
                        </span>
                      </button>
                    </div>
                  </template>

                  <button
                    type="submit"
                    data-testid="login-submit-btn"
                    :disabled="authStore.loading || oauthLoading"
                    class="furrow-btn furrow-btn--primary mt-1 w-full"
                  >
                    <Loader2 v-if="authStore.loading" class="h-4 w-4 animate-spin" aria-hidden="true" />
                    <span>
                      {{
                        authStore.loading
                          ? '登录中'
                          : activeTab === 'password'
                            ? '进入工作台'
                            : '验证并登录'
                      }}
                    </span>
                  </button>
                </form>

                <!-- Third-party OAuth Keys -->
                <div class="my-5 flex items-center gap-3">
                  <span class="h-px flex-1" style="background-color: var(--fr-rule)" aria-hidden="true" />
                  <span class="text-xs" style="color: var(--fr-muted)">第三方账号</span>
                  <span class="h-px flex-1" style="background-color: var(--fr-rule)" aria-hidden="true" />
                </div>

                <div class="grid grid-cols-2 gap-2.5">
                  <button
                    type="button"
                    data-testid="github-login-btn"
                    :disabled="oauthLoading || authStore.loading"
                    class="furrow-btn w-full px-3"
                    @click="handleOAuthLogin('github')"
                  >
                    <Loader2
                      v-if="oauthLoadingProvider === 'github'"
                      class="h-4 w-4 animate-spin"
                      aria-hidden="true"
                    />
                    <GitHubIcon v-else class="h-4 w-4" />
                    <span>{{ oauthLoadingProvider === 'github' ? '跳转中' : 'GitHub 登录' }}</span>
                  </button>

                  <button
                    type="button"
                    data-testid="qq-login-btn"
                    :disabled="oauthLoading || authStore.loading"
                    class="furrow-btn w-full px-3"
                    @click="handleOAuthLogin('qq')"
                  >
                    <Loader2
                      v-if="oauthLoadingProvider === 'qq'"
                      class="h-4 w-4 animate-spin"
                      style="color: var(--fr-qq)"
                      aria-hidden="true"
                    />
                    <QqIcon v-else class="h-4 w-4" style="color: var(--fr-qq)" />
                    <span>{{ oauthLoadingProvider === 'qq' ? '跳转中' : 'QQ 登录' }}</span>
                  </button>
                </div>

                <p class="mt-5 text-center text-sm" style="color: var(--fr-muted)">
                  还没有账号？
                  <RouterLink
                    to="/register"
                    class="furrow-link font-semibold underline-offset-4 hover:underline"
                    style="color: var(--fr-ink)"
                  >
                    立即注册
                  </RouterLink>
                </p>
              </div>
            </div>
          </div>
        </div>
      </div>

      <IcpFooter class="relative z-10 shrink-0 pb-3" />
    </main>
  </div>
</template>
