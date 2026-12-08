<script setup lang="ts">
import { computed, ref } from 'vue';
import { RouterLink, useRouter } from 'vue-router';
import {
  AlertCircle,
  ArrowLeft,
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
import '@/styles/furrow-auth.css';
import { isValidEmail, isValidEmailCode } from '@/utils/auth';

const router = useRouter();

const email = ref('');
const code = ref('');
const newPassword = ref('');
const confirmPassword = ref('');
const showPassword = ref(false);
const sendingCode = ref(false);
const submitting = ref(false);
const codeSentNotice = ref<string | null>(null);
const errorMessage = ref<string | null>(null);
const countdown = useEmailCountdown();

const passwordChecks = computed(() => ({
  minLen: newPassword.value.length >= 6 && newPassword.value.length <= 128,
  matched: confirmPassword.value.length > 0 && newPassword.value === confirmPassword.value,
}));

function describeError(err: unknown, fallback: string): string {
  if (err instanceof ApiError) return err.message;
  if (err instanceof Error) return err.message;
  return fallback;
}

async function handleSendCode(): Promise<void> {
  errorMessage.value = null;
  codeSentNotice.value = null;

  const trimmedEmail = email.value.trim().toLowerCase();
  if (!isValidEmail(trimmedEmail)) {
    errorMessage.value = '请输入有效的邮箱地址';
    return;
  }

  sendingCode.value = true;
  try {
    const res = await authApi.sendEmailCode({
      email: trimmedEmail,
      purpose: 'RESET_PASSWORD',
    });
    countdown.start(res.cooldownSeconds || 60);
    codeSentNotice.value = '验证码已发送，请查收邮件。';
  } catch (err) {
    errorMessage.value = describeError(err, '验证码发送失败，请稍后重试');
  } finally {
    sendingCode.value = false;
  }
}

async function handleSubmit(): Promise<void> {
  errorMessage.value = null;

  const trimmedEmail = email.value.trim().toLowerCase();
  const trimmedCode = code.value.trim();

  if (!isValidEmail(trimmedEmail)) {
    errorMessage.value = '请输入有效的邮箱地址';
    return;
  }
  if (!isValidEmailCode(trimmedCode)) {
    errorMessage.value = '请输入 6 位数字验证码';
    return;
  }
  if (newPassword.value.length < 6 || newPassword.value.length > 128) {
    errorMessage.value = '新密码长度至少为 6 个字符';
    return;
  }
  if (newPassword.value !== confirmPassword.value) {
    errorMessage.value = '两次输入的新密码不一致';
    return;
  }

  submitting.value = true;
  try {
    await authApi.resetPassword({
      email: trimmedEmail,
      code: trimmedCode,
      newPassword: newPassword.value,
    });
    await router.replace({ name: 'login', query: { reset: '1' } });
  } catch (err) {
    errorMessage.value = describeError(err, '重置密码失败，请稍后重试');
  } finally {
    submitting.value = false;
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
      <FurrowCanvas variant="centered" />

      <div class="relative z-10 mx-auto flex w-full max-w-[440px] flex-1 items-center px-5 py-10">
        <div class="furrow-entry w-full">
          <div class="furrow-entry-head">
            <div class="mb-3 flex items-center justify-between gap-2 text-xs">
              <span class="inline-flex items-center gap-2 font-medium opacity-90">
                <svg viewBox="0 0 10 10" class="h-2.5 w-2.5 shrink-0" aria-hidden="true">
                  <polygon points="5,1 9.5,9 0.5,9" style="fill: var(--fr-accent)" />
                </svg>
                <span>安全找回</span>
              </span>
              <span class="furrow-num opacity-70">ε / RESET</span>
            </div>

            <h1 class="text-[26px] leading-tight font-semibold tracking-tight" style="font-family: var(--fr-font-display)">
              重置登录密码
            </h1>
            <p class="mt-1 text-xs opacity-75">
              通过注册邮箱验证码安全找回你的账号
            </p>
          </div>

          <div class="furrow-notebook-well p-6">
            <div
              v-if="codeSentNotice && !errorMessage"
              role="status"
              data-testid="forgot-code-sent-banner"
              class="furrow-alert-success mb-4 flex items-center gap-2 px-3 py-2.5 text-sm wa-enter"
            >
              <CheckCircle2 class="h-4 w-4 shrink-0" aria-hidden="true" />
              <span>{{ codeSentNotice }}</span>
            </div>

            <div
              v-if="errorMessage"
              id="forgot-error-alert"
              role="alert"
              class="furrow-alert-error mb-4 flex items-center gap-2 px-3 py-2.5 text-sm wa-enter"
            >
              <AlertCircle class="h-4 w-4 shrink-0" aria-hidden="true" />
              <span>{{ errorMessage }}</span>
            </div>

            <form class="space-y-3" novalidate @submit.prevent="handleSubmit">
              <div class="furrow-field">
                <label for="forgot-email" class="furrow-field-label">
                  注册邮箱
                </label>
                <input
                  id="forgot-email"
                  v-model="email"
                  data-testid="forgot-email-input"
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
                  <label for="forgot-code" class="furrow-field-label">
                    邮箱验证码
                  </label>
                  <input
                    id="forgot-code"
                    v-model="code"
                    data-testid="forgot-code-input"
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
                  data-testid="forgot-send-code-btn"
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

              <div>
                <div class="furrow-field">
                  <label for="forgot-password" class="furrow-field-label">
                    新密码
                  </label>
                  <input
                    id="forgot-password"
                    v-model="newPassword"
                    data-testid="forgot-password-input"
                    name="newPassword"
                    :type="showPassword ? 'text' : 'password'"
                    autocomplete="new-password"
                    enterkeyhint="next"
                    aria-required="true"
                    aria-describedby="forgot-password-hint"
                    placeholder="请输入新密码"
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
                  id="forgot-password-hint"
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

              <div class="furrow-field">
                <label for="forgot-confirm" class="furrow-field-label">
                  确认新密码
                </label>
                <input
                  id="forgot-confirm"
                  v-model="confirmPassword"
                  data-testid="forgot-confirm-input"
                  name="confirmPassword"
                  :type="showPassword ? 'text' : 'password'"
                  autocomplete="new-password"
                  enterkeyhint="done"
                  aria-required="true"
                  placeholder="再次输入新密码"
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

              <button
                type="submit"
                data-testid="forgot-submit-btn"
                :disabled="submitting"
                class="furrow-btn furrow-btn--primary mt-2 w-full"
              >
                <Loader2 v-if="submitting" class="h-4 w-4 animate-spin" aria-hidden="true" />
                <span>{{ submitting ? '正在重置' : '确认重置密码' }}</span>
              </button>
            </form>

            <p class="mt-5 text-center text-sm" style="color: var(--fr-muted)">
              <RouterLink
                to="/login"
                class="furrow-link inline-flex items-center gap-1.5 font-semibold underline-offset-4 hover:underline"
                style="color: var(--fr-ink)"
              >
                <ArrowLeft class="h-3.5 w-3.5" aria-hidden="true" />
                <span>返回登录</span>
              </RouterLink>
            </p>
          </div>
        </div>
      </div>

      <IcpFooter class="relative z-10 shrink-0 pb-3" />
    </main>
  </div>
</template>
