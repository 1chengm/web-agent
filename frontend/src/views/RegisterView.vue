<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink, useRouter } from 'vue-router';
import {
  AlertCircle,
  Check,
  CheckCircle2,
  Eye,
  EyeOff,
  Loader2,
} from 'lucide-vue-next';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import BrandLogo from '@/components/BrandLogo.vue';
import FurrowCanvas from '@/components/FurrowCanvas.vue';
import IcpFooter from '@/components/IcpFooter.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useEmailCountdown } from '@/composables/useEmailCountdown';
import { useAuthStore } from '@/stores/auth';
import '@/styles/furrow-auth.css';
import { isValidEmail, isValidEmailCode } from '@/utils/auth';

const router = useRouter();
const authStore = useAuthStore();

const email = ref('');
const code = ref('');
const nickname = ref('');
const password = ref('');
const confirmPassword = ref('');
const showPassword = ref(false);
const sendingCode = ref(false);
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
    marker: 'disc',
    title: '深度对话与分支探索',
    desc: '多轮长效记忆相伴，随时从任意节点分叉独立对话，自由推演不同创意而不丢失上下文。',
  },
  {
    marker: 'diamond',
    title: '实时网页应用创作',
    desc: '用自然语言描绘构想，即时预览并多版本迭代，一键发布上线与随时回退历史版本。',
  },
  {
    marker: 'triangle',
    title: '大纲驱动 PPT 创作',
    desc: '输入主题或上传参考文档，先共创大纲再逐页流式生成，画布微调、切换主题并一键导出 .pptx。',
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

        <div class="flex items-center gap-3">
          <ThemeToggle />
        </div>
      </div>
    </header>

    <main class="relative flex flex-1 flex-col justify-between overflow-x-clip">
      <FurrowCanvas variant="split" />

      <div class="relative z-10 mx-auto flex w-full max-w-6xl flex-1 items-center px-5 py-10 sm:px-8 lg:py-12">
        <div class="grid w-full items-center gap-12 lg:grid-cols-12 lg:gap-14">
          <!-- Left Editorial Column -->
          <section class="hidden flex-col space-y-8 lg:col-span-7 lg:flex">
            <div class="space-y-4">
              <h2 class="furrow-display text-[42px] xl:text-[50px]">
                一个账号，<br />汇聚思考、构建与表达
              </h2>
              <p class="furrow-lead text-[16px]">
                在数学与设计中，<span class="font-semibold" style="color: var(--fr-ink)">ε</span> 代表最初的一点精准增量。从一次灵光乍现的提问，到可分享的在线网页与可直接演讲的演示文稿，Epsilon 让每一份细微灵感都能从容演进为完整作品。
              </p>
            </div>

            <ul class="furrow-ruled max-w-xl">
              <li
                v-for="item in highlights"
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

          <!-- Right Furrow Notebook Register Card -->
          <div class="mx-auto w-full max-w-[440px] lg:col-span-5 lg:mx-0 lg:ml-auto">
            <div class="furrow-entry">
              <div class="furrow-entry-head">
                <div class="mb-3 flex items-center justify-between gap-2 text-xs">
                  <span class="inline-flex items-center gap-2 font-medium opacity-90">
                    <svg viewBox="0 0 10 10" class="h-2.5 w-2.5 shrink-0" aria-hidden="true">
                      <polygon points="5,0.5 9.5,5 5,9.5 0.5,5" style="fill: var(--fr-accent)" />
                    </svg>
                    <span>新建账号</span>
                  </span>
                  <span class="furrow-num opacity-70">ε / REGISTER</span>
                </div>

                <h1 class="text-[26px] leading-tight font-semibold tracking-tight" style="font-family: var(--fr-font-display)">
                  注册 Epsilon
                </h1>
                <p class="mt-1 text-xs opacity-75">
                  填写邮箱与验证码以开通你的专属工作台
                </p>
              </div>

              <div class="furrow-notebook-well p-6">
                <div
                  v-if="codeSentNotice && !displayError"
                  role="status"
                  data-testid="register-code-sent-banner"
                  class="furrow-alert-success mb-4 flex items-center gap-2 px-3 py-2.5 text-sm wa-enter"
                >
                  <CheckCircle2 class="h-4 w-4 shrink-0" aria-hidden="true" />
                  <span>{{ codeSentNotice }}</span>
                </div>

                <div
                  v-if="displayError"
                  id="register-error-alert"
                  role="alert"
                  class="furrow-alert-error mb-4 flex items-center gap-2 px-3 py-2.5 text-sm wa-enter"
                >
                  <AlertCircle class="h-4 w-4 shrink-0" aria-hidden="true" />
                  <span>{{ displayError }}</span>
                </div>

                <form class="space-y-3" novalidate @submit.prevent="handleSubmit">
                  <div class="furrow-field">
                    <label for="register-email" class="furrow-field-label">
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
                      class="furrow-field-input"
                    />
                  </div>

                  <div class="flex items-stretch gap-2">
                    <div class="furrow-field min-w-0 flex-1">
                      <label for="register-code" class="furrow-field-label">
                        邮箱验证码
                      </label>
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
                        placeholder="6 位数字"
                        class="furrow-field-input furrow-field-input--code"
                      />
                    </div>
                    <button
                      type="button"
                      data-testid="register-send-code-btn"
                      :disabled="sendingCode || countdown.isCountingDown.value"
                      class="furrow-btn shrink-0 px-3.5"
                      style="min-height: 54px"
                      @click="handleSendCode"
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

                  <div class="furrow-field">
                    <label for="register-nickname" class="furrow-field-label">
                      昵称（选填）
                    </label>
                    <input
                      id="register-nickname"
                      v-model="nickname"
                      data-testid="register-nickname-input"
                      name="nickname"
                      type="text"
                      maxlength="64"
                      autocomplete="nickname"
                      enterkeyhint="next"
                      placeholder="留空默认使用邮箱前缀"
                      class="furrow-field-input"
                    />
                  </div>

                  <div>
                    <div class="furrow-field">
                      <label for="register-password" class="furrow-field-label">
                        密码
                      </label>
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
                    <p
                      id="register-password-hint"
                      class="mt-1 flex min-h-4 items-center gap-1.5 text-xs"
                      style="color: var(--fr-muted)"
                    >
                      <Check
                        v-if="passwordChecks.minLen"
                        class="h-3.5 w-3.5"
                        style="color: var(--fr-green)"
                        aria-hidden="true"
                      />
                      <span>至少包含 6 个字符</span>
                    </p>
                  </div>

                  <div>
                    <div class="furrow-field">
                      <label for="register-confirm" class="furrow-field-label">
                        确认密码
                      </label>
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
                        class="furrow-field-input"
                      />
                      <span
                        v-if="passwordChecks.matched"
                        class="furrow-chip-green absolute right-2.5 bottom-3"
                      >
                        <Check class="h-3 w-3" aria-hidden="true" />
                        <span>已匹配</span>
                      </span>
                    </div>
                  </div>

                  <button
                    type="submit"
                    data-testid="register-submit-btn"
                    :disabled="authStore.loading"
                    class="furrow-btn furrow-btn--primary mt-2 w-full"
                  >
                    <Loader2 v-if="authStore.loading" class="h-4 w-4 animate-spin" aria-hidden="true" />
                    <span>{{ authStore.loading ? '注册中' : '创建账号' }}</span>
                  </button>
                </form>

                <p class="mt-5 text-center text-sm" style="color: var(--fr-muted)">
                  已有账号？
                  <RouterLink
                    to="/login"
                    class="furrow-link font-semibold underline-offset-4 hover:underline"
                    style="color: var(--fr-ink)"
                  >
                    去登录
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
