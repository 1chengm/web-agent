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
  ShieldCheck,
} from 'lucide-vue-next';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import BrandLogo from '@/components/BrandLogo.vue';
import IcpFooter from '@/components/IcpFooter.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useEmailCountdown } from '@/composables/useEmailCountdown';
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
  <main class="wa-epsilon-stage relative flex min-h-screen flex-col overflow-hidden px-4 pt-10 pb-4 sm:px-6 lg:px-10">
    <div class="wa-epsilon-grid pointer-events-none absolute inset-0 opacity-60" aria-hidden="true" />

    <div class="fixed top-4 right-4 z-20 flex items-center gap-2">
      <ThemeToggle />
    </div>

    <div class="relative z-10 mx-auto flex w-full max-w-md flex-1 items-center">
      <div class="wa-stagger-1 w-full">
        <div class="relative overflow-hidden rounded-3xl border p-7 shadow-xl shadow-slate-900/[0.06] sm:p-8 wa-elevated">
          <!-- Four-tone Epsilon Signature Bar -->
          <div class="absolute top-0 right-0 left-0 flex h-1" aria-hidden="true">
            <span class="flex-1 bg-[#183153]" />
            <span class="flex-1 bg-[#0D6E76]" />
            <span class="flex-1 bg-[#EAB028]" />
            <span class="flex-1 bg-[#B53E24]" />
          </div>

          <div class="mb-6 flex items-center gap-3.5 pt-1">
            <BrandLogo size-class="h-11 w-11 rounded-2xl shadow-md" />
            <div>
              <h1 class="text-xl font-bold tracking-tight" style="color: var(--wa-text-primary)">
                重置登录密码
              </h1>
              <p class="mt-0.5 flex items-center gap-1 text-xs sm:text-sm" style="color: var(--wa-text-secondary)">
                <ShieldCheck class="h-3.5 w-3.5 text-[#0D6E76]" aria-hidden="true" />
                <span>通过注册邮箱验证码安全找回账号</span>
              </p>
            </div>
          </div>

          <div
            v-if="codeSentNotice && !errorMessage"
            role="status"
            data-testid="forgot-code-sent-banner"
            class="mb-4 flex items-center gap-2 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3.5 py-2.5 text-sm text-emerald-700 dark:text-emerald-300 wa-enter"
          >
            <CheckCircle2 class="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
            <span>{{ codeSentNotice }}</span>
          </div>

          <div
            v-if="errorMessage"
            id="forgot-error-alert"
            role="alert"
            class="mb-4 flex items-center gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3.5 py-2.5 text-sm text-red-600 dark:text-red-300 wa-enter"
          >
            <AlertCircle class="h-4 w-4 shrink-0 text-red-500" aria-hidden="true" />
            <span>{{ errorMessage }}</span>
          </div>

          <form class="space-y-4" novalidate @submit.prevent="handleSubmit">
            <div>
              <label
                for="forgot-email"
                class="mb-1.5 block text-sm font-medium"
                style="color: var(--wa-text-primary)"
              >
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
                class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-[#0D6E76] wa-surface"
              />
            </div>

            <div>
              <label
                for="forgot-code"
                class="mb-1.5 block text-sm font-medium"
                style="color: var(--wa-text-primary)"
              >
                邮箱验证码
              </label>
              <div class="flex items-center gap-2">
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
                  placeholder="6 位数字验证码"
                  class="min-w-0 flex-1 rounded-xl border px-3.5 py-2.5 text-sm tracking-widest transition focus:border-[#0D6E76] wa-surface"
                />
                <button
                  type="button"
                  data-testid="forgot-send-code-btn"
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
              <label
                for="forgot-password"
                class="mb-1.5 block text-sm font-medium"
                style="color: var(--wa-text-primary)"
              >
                新密码
              </label>
              <p id="forgot-password-hint" class="mb-1.5 flex items-center gap-1.5 text-xs" style="color: var(--wa-text-muted)">
                <Check
                  v-if="passwordChecks.minLen"
                  class="h-3.5 w-3.5 text-emerald-500"
                  aria-hidden="true"
                />
                <span>至少包含 6 个字符</span>
              </p>
              <div class="relative flex items-center">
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
                  for="forgot-confirm"
                  class="block text-sm font-medium"
                  style="color: var(--wa-text-primary)"
                >
                  确认新密码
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
                id="forgot-confirm"
                v-model="confirmPassword"
                data-testid="forgot-confirm-input"
                name="confirmPassword"
                :type="showPassword ? 'text' : 'password'"
                autocomplete="new-password"
                enterkeyhint="done"
                aria-required="true"
                placeholder="再次输入新密码"
                class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-[#0D6E76] wa-surface"
              />
            </div>

            <button
              type="submit"
              data-testid="forgot-submit-btn"
              :disabled="submitting"
              class="mt-2 flex min-h-11 w-full items-center justify-center gap-2 rounded-xl bg-gradient-to-r from-[#183153] via-[#0D6E76] to-[#0D6E76] px-4 py-2.5 text-sm font-semibold text-white shadow-sm transition hover:opacity-95 disabled:cursor-not-allowed disabled:opacity-60"
            >
              <Loader2 v-if="submitting" class="h-4 w-4 animate-spin" aria-hidden="true" />
              <span>{{ submitting ? '正在重置...' : '确认重置密码' }}</span>
            </button>
          </form>

          <p class="mt-6 text-center text-sm" style="color: var(--wa-text-secondary)">
            <RouterLink
              to="/login"
              class="inline-flex items-center gap-1 font-semibold underline-offset-4 hover:underline"
              style="color: var(--wa-text-primary)"
            >
              <ArrowLeft class="h-3.5 w-3.5" aria-hidden="true" />
              <span>返回登录</span>
            </RouterLink>
          </p>
        </div>
      </div>
    </div>

    <IcpFooter class="relative z-10 mt-6 shrink-0" />
  </main>
</template>
