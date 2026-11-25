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
  Loader2,
  Rocket,
  ShieldCheck,
  Sparkles,
} from 'lucide-vue-next';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { useAuthStore } from '@/stores/auth';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();

const username = ref('');
const password = ref('');
const showPassword = ref(false);
const localError = ref<string | null>(null);

const justRegistered = computed(() => route.query.registered === '1');
const displayError = computed(() => localError.value ?? authStore.error);

onMounted(() => {
  authStore.error = null;
});

function safeRedirect(target: unknown): string {
  if (typeof target !== 'string') return '/';
  if (/[\u0000-\u001f\u007f\\]/.test(target) || !/^\/(?![/\\])/.test(target)) {
    return '/';
  }
  try {
    const parsed = new URL(target, 'http://localhost');
    if (
      parsed.origin !== 'http://localhost' ||
      !/^\/(?![/\\])/.test(parsed.pathname)
    ) {
      return '/';
    }
    return target;
  } catch {
    return '/';
  }
}

async function handleSubmit(): Promise<void> {
  localError.value = null;
  const trimmedUsername = username.value.trim();
  if (!trimmedUsername || !password.value) {
    localError.value = '请输入用户名和密码';
    return;
  }

  try {
    await authStore.login({
      username: trimmedUsername,
      password: password.value,
    });
    await router.replace(safeRedirect(route.query.redirect));
  } catch {
    // Error is captured in authStore.error
  }
}
</script>

<template>
  <main class="relative flex min-h-screen flex-col justify-center overflow-hidden px-4 py-10 sm:px-6 lg:px-8 wa-canvas-bg wa-ambient-mesh">
    <!-- Top Right Theme Control -->
    <div class="fixed top-4 right-4 z-20 flex items-center gap-2">
      <ThemeToggle />
    </div>

    <div class="mx-auto grid w-full max-w-5xl items-center gap-10 lg:grid-cols-12">
      <!-- Left Showcase Column (Desktop) -->
      <div class="hidden flex-col justify-between space-y-8 pr-4 lg:col-span-7 lg:flex">
        <div class="space-y-4">
          <div class="inline-flex items-center gap-2 rounded-full border px-3 py-1 text-xs font-medium shadow-2xs wa-surface">
            <span class="h-2 w-2 rounded-full bg-emerald-500" aria-hidden="true" />
            <span style="color: var(--wa-text-secondary)">AgentScope 2.x · 多模式智能工作台</span>
          </div>

          <h2 class="text-3xl font-bold tracking-tight sm:text-4xl" style="color: var(--wa-text-primary)">
            从灵感到可发布的
            <span class="bg-gradient-to-r from-indigo-500 via-sky-500 to-emerald-500 bg-clip-text text-transparent">
              实时 Web 应用
            </span>
          </h2>

          <p class="max-w-xl text-sm leading-relaxed" style="color: var(--wa-text-secondary)">
            融合多轮长期记忆对话与 Docker 隔离沙箱构建流水线。先在对话中打磨产品构想，再一键派生构建 Vue 3 应用，享受不可变版本预览、毫秒级源码直读与零停机原子发布。
          </p>
        </div>

        <!-- Feature Workflow Cards -->
        <div class="grid gap-3 sm:grid-cols-3">
          <div class="rounded-2xl border p-4 shadow-2xs wa-surface">
            <div
              class="mb-2.5 inline-flex h-8 w-8 items-center justify-center rounded-lg"
              style="background-color: var(--wa-indigo-soft); color: var(--wa-indigo-text)"
            >
              <GitFork class="h-4 w-4" aria-hidden="true" />
            </div>
            <div class="text-xs font-semibold" style="color: var(--wa-text-primary)">跨模式无损派生</div>
            <p class="mt-1 text-[11px] leading-relaxed" style="color: var(--wa-text-secondary)">
              共享用户级 MEMORY.md，自动提炼需求摘要注入新会话
            </p>
          </div>

          <div class="rounded-2xl border p-4 shadow-2xs wa-surface">
            <div
              class="mb-2.5 inline-flex h-8 w-8 items-center justify-center rounded-lg"
              style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
            >
              <AppWindow class="h-4 w-4" aria-hidden="true" />
            </div>
            <div class="text-xs font-semibold" style="color: var(--wa-text-primary)">隔离沙箱构建</div>
            <p class="mt-1 text-[11px] leading-relaxed" style="color: var(--wa-text-secondary)">
              独立 Docker 容器实时编译校验，产物异常自动自修复
            </p>
          </div>

          <div class="rounded-2xl border p-4 shadow-2xs wa-surface">
            <div class="mb-2.5 inline-flex h-8 w-8 items-center justify-center rounded-lg bg-sky-500/10 text-sky-500">
              <Rocket class="h-4 w-4" aria-hidden="true" />
            </div>
            <div class="text-xs font-semibold" style="color: var(--wa-text-primary)">原子发布与回滚</div>
            <p class="mt-1 text-[11px] leading-relaxed" style="color: var(--wa-text-secondary)">
              多版本不可变预览归档，一键切换线上指针与源码审查
            </p>
          </div>
        </div>

        <div class="flex items-center gap-2 text-xs" style="color: var(--wa-text-muted)">
          <ShieldCheck class="h-4 w-4 text-emerald-500" aria-hidden="true" />
          <span>统一 HttpOnly 会话鉴权 · 9 帧断线续传 SSE · 严格 CSP 预览隔离</span>
        </div>
      </div>

      <!-- Right Auth Form Card -->
      <div class="mx-auto w-full max-w-md lg:col-span-5">
        <div class="rounded-3xl border p-7 shadow-xl shadow-slate-900/5 sm:p-8 wa-elevated wa-enter">
          <div class="mb-6 flex items-center gap-3.5">
            <div
              class="flex h-11 w-11 shrink-0 items-center justify-center rounded-2xl bg-gradient-to-br from-indigo-600 to-emerald-500 text-white shadow-md shadow-indigo-500/20"
            >
              <Sparkles class="h-5 w-5" aria-hidden="true" />
            </div>
            <div>
              <h1 class="text-xl font-bold tracking-tight" style="color: var(--wa-text-primary)">
                登录 Web-Agent
              </h1>
              <p class="mt-0.5 text-xs sm:text-sm" style="color: var(--wa-text-secondary)">
                智能对话与实时网页应用构建工作台
              </p>
            </div>
          </div>

          <div
            v-if="justRegistered"
            role="status"
            class="mb-4 flex items-center gap-2 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3.5 py-2.5 text-sm text-emerald-700 dark:text-emerald-300 wa-enter"
          >
            <CheckCircle2 class="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
            <span>注册成功，请登录您的账号。</span>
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
            <div>
              <label
                for="login-username"
                class="mb-1.5 block text-sm font-medium"
                style="color: var(--wa-text-primary)"
              >
                用户名
              </label>
              <input
                id="login-username"
                v-model="username"
                name="username"
                type="text"
                autocomplete="username"
                spellcheck="false"
                autocorrect="off"
                autocapitalize="none"
                enterkeyhint="next"
                aria-required="true"
                :aria-invalid="Boolean(displayError)"
                :aria-describedby="displayError ? 'login-error-alert' : undefined"
                placeholder="请输入用户名"
                class="w-full rounded-xl border px-3.5 py-2.5 text-sm transition focus:border-indigo-500 wa-surface"
              />
            </div>

            <div>
              <label
                for="login-password"
                class="mb-1.5 block text-sm font-medium"
                style="color: var(--wa-text-primary)"
              >
                密码
              </label>
              <div class="relative flex items-center">
                <input
                  id="login-password"
                  v-model="password"
                  name="password"
                  :type="showPassword ? 'text' : 'password'"
                  autocomplete="current-password"
                  enterkeyhint="done"
                  aria-required="true"
                  :aria-invalid="Boolean(displayError)"
                  :aria-describedby="displayError ? 'login-error-alert' : undefined"
                  placeholder="请输入密码"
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

            <button
              type="submit"
              :disabled="authStore.loading"
              class="mt-2 flex min-h-11 w-full items-center justify-center gap-2 rounded-xl px-4 py-2.5 text-sm font-semibold shadow-sm transition hover:opacity-95 disabled:cursor-not-allowed disabled:opacity-60"
              style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
            >
              <Loader2 v-if="authStore.loading" class="h-4 w-4 animate-spin" aria-hidden="true" />
              <span>{{ authStore.loading ? '登录中...' : '登录' }}</span>
            </button>
          </form>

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
  </main>
</template>
