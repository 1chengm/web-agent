<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { RouterLink, useRouter } from 'vue-router';
import {
  AlertCircle,
  Check,
  Code2,
  Eye,
  EyeOff,
  Layers,
  Loader2,
  Sparkles,
  Zap,
} from 'lucide-vue-next';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useAuthStore } from '@/stores/auth';

const router = useRouter();
const authStore = useAuthStore();

const username = ref('');
const password = ref('');
const confirmPassword = ref('');
const showPassword = ref(false);
const localError = ref<string | null>(null);

const displayError = computed(() => localError.value ?? authStore.error);

const passwordChecks = computed(() => ({
  minLen: password.value.length >= 6,
  matched: confirmPassword.value.length > 0 && password.value === confirmPassword.value,
}));

onMounted(() => {
  authStore.error = null;
});

async function handleSubmit(): Promise<void> {
  localError.value = null;
  const trimmedUsername = username.value.trim();

  if (trimmedUsername.length < 3) {
    localError.value = '用户名长度至少为 3 个字符';
    return;
  }
  if (password.value.length < 6) {
    localError.value = '密码长度至少为 6 个字符';
    return;
  }
  if (password.value !== confirmPassword.value) {
    localError.value = '两次输入的密码不一致';
    return;
  }

  try {
    const result = await authStore.register({
      username: trimmedUsername,
      password: password.value,
    });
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
  <main class="relative flex min-h-screen flex-col justify-center overflow-hidden px-4 py-10 sm:px-6 lg:px-8 wa-canvas-bg wa-ambient-mesh">
    <div class="fixed top-4 right-4 z-20 flex items-center gap-2">
      <ThemeToggle />
    </div>

    <div class="mx-auto grid w-full max-w-5xl items-center gap-10 lg:grid-cols-12">
      <!-- Left Showcase Column (Desktop) -->
      <div class="hidden flex-col justify-between space-y-7 pr-4 lg:col-span-7 lg:flex">
        <div class="space-y-4">
          <div class="inline-flex items-center gap-2 rounded-full border px-3 py-1 text-xs font-medium shadow-2xs wa-surface">
            <Zap class="h-3.5 w-3.5 text-amber-500" aria-hidden="true" />
            <span style="color: var(--wa-text-secondary)">创建专属 AI 构建工作空间</span>
          </div>

          <h2 class="text-3xl font-bold tracking-tight sm:text-4xl" style="color: var(--wa-text-primary)">
            一个账号，打通
            <span class="bg-gradient-to-r from-emerald-500 via-teal-500 to-indigo-500 bg-clip-text text-transparent">
              对话记忆与应用部署
            </span>
          </h2>

          <p class="max-w-xl text-sm leading-relaxed" style="color: var(--wa-text-secondary)">
            每个构建会话自动分配独立站点与隔离容器工作区，所有历史预览产物永久版本化追踪，随时对比、审查源码或一键回滚线上版本。
          </p>
        </div>

        <div class="space-y-3">
          <div class="flex items-start gap-3.5 rounded-2xl border p-4 shadow-2xs wa-surface">
            <div
              class="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl"
              style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
            >
              <Layers class="h-4 w-4" aria-hidden="true" />
            </div>
            <div>
              <div class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                一会话一应用 · 多版本时间线
              </div>
              <p class="mt-0.5 text-xs leading-relaxed" style="color: var(--wa-text-secondary)">
                每次迭代自动归档 v1、v2、v3… 点击对话流任意版本卡片即可在画布精准回放。
              </p>
            </div>
          </div>

          <div class="flex items-start gap-3.5 rounded-2xl border p-4 shadow-2xs wa-surface">
            <div
              class="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl"
              style="background-color: var(--wa-indigo-soft); color: var(--wa-indigo-text)"
            >
              <Code2 class="h-4 w-4" aria-hidden="true" />
            </div>
            <div>
              <div class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                零容器唤醒源码审查
              </div>
              <p class="mt-0.5 text-xs leading-relaxed" style="color: var(--wa-text-secondary)">
                内置只读代码浏览器直读归档源码树，毫秒级响应并支持一键复制代码片段。
              </p>
            </div>
          </div>
        </div>
      </div>

      <!-- Right Register Card -->
      <div class="mx-auto w-full max-w-md lg:col-span-5">
        <div class="rounded-3xl border p-7 shadow-xl shadow-slate-900/5 sm:p-8 wa-elevated wa-enter">
          <div class="mb-6 flex items-center gap-3.5">
            <div
              class="flex h-11 w-11 shrink-0 items-center justify-center rounded-2xl bg-gradient-to-br from-emerald-500 to-indigo-600 text-white shadow-md shadow-emerald-500/20"
            >
              <Sparkles class="h-5 w-5" aria-hidden="true" />
            </div>
            <div>
              <h1 class="text-xl font-bold tracking-tight" style="color: var(--wa-text-primary)">
                注册账号
              </h1>
              <p class="mt-0.5 text-xs sm:text-sm" style="color: var(--wa-text-secondary)">
                创建您的 Web-Agent 工作台账户
              </p>
            </div>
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

          <form class="space-y-4" novalidate @submit.prevent="handleSubmit">
            <div>
              <label
                for="register-username"
                class="mb-1.5 block text-sm font-medium"
                style="color: var(--wa-text-primary)"
              >
                用户名
              </label>
              <p id="register-username-hint" class="mb-1.5 text-xs" style="color: var(--wa-text-muted)">
                至少 3 个字符，作为登录与站点路径归属标识
              </p>
              <input
                id="register-username"
                v-model="username"
                name="username"
                type="text"
                autocomplete="username"
                spellcheck="false"
                autocorrect="off"
                autocapitalize="none"
                enterkeyhint="next"
                aria-required="true"
                aria-describedby="register-username-hint"
                placeholder="至少 3 个字符"
                class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-indigo-500 wa-surface"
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
                  name="password"
                  :type="showPassword ? 'text' : 'password'"
                  autocomplete="new-password"
                  enterkeyhint="next"
                  aria-required="true"
                  aria-describedby="register-password-hint"
                  placeholder="至少 6 个字符"
                  class="w-full rounded-xl border py-2.5 pr-10 pl-3.5 text-sm transition focus:border-indigo-500 wa-surface"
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
                name="confirmPassword"
                :type="showPassword ? 'text' : 'password'"
                autocomplete="new-password"
                enterkeyhint="done"
                aria-required="true"
                placeholder="再次输入密码"
                class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-indigo-500 wa-surface"
              />
            </div>

            <button
              type="submit"
              :disabled="authStore.loading"
              class="mt-2 flex min-h-11 w-full items-center justify-center gap-2 rounded-xl px-4 py-2.5 text-sm font-semibold shadow-sm transition hover:opacity-95 disabled:cursor-not-allowed disabled:opacity-60"
              style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
            >
              <Loader2 v-if="authStore.loading" class="h-4 w-4 animate-spin" aria-hidden="true" />
              <span>{{ authStore.loading ? '注册中...' : '创建账号' }}</span>
            </button>
          </form>

          <p class="mt-6 text-center text-sm" style="color: var(--wa-text-secondary)">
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
  </main>
</template>
