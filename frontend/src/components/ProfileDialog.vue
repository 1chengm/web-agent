<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Loader2, LogOut, UserRound, X } from 'lucide-vue-next';
import * as userApi from '@/api/user';
import { ApiError } from '@/api/client';
import { useAuthStore } from '@/stores/auth';

const props = defineProps<{ open: boolean }>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'logout'): void;
}>();

const authStore = useAuthStore();

const username = ref('');
const saving = ref(false);
const errorMessage = ref<string | null>(null);
const successMessage = ref<string | null>(null);

const avatarUrl = computed(() => authStore.user?.avatarUrl ?? null);
const initial = computed(() => (authStore.user?.username?.[0] ?? 'U').toUpperCase());
const usernameChanged = computed(
  () => username.value.trim().length > 0 && username.value.trim() !== authStore.user?.username,
);

watch(
  () => props.open,
  (open) => {
    if (open) {
      username.value = authStore.user?.username ?? '';
      errorMessage.value = null;
      successMessage.value = null;
    }
  },
  { immediate: true },
);

function clearFeedback(): void {
  errorMessage.value = null;
  successMessage.value = null;
}

function describeError(err: unknown, fallback: string): string {
  if (err instanceof ApiError) return err.message;
  if (err instanceof Error) return err.message;
  return fallback;
}

async function handleSaveUsername(): Promise<void> {
  if (!usernameChanged.value) return;
  clearFeedback();
  saving.value = true;
  try {
    const updated = await userApi.updateProfile({ username: username.value.trim() });
    authStore.setUser(updated);
    username.value = updated.username;
    successMessage.value = '用户名已更新';
  } catch (err) {
    errorMessage.value = describeError(err, '用户名修改失败');
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      class="fixed inset-0 z-50 flex items-center justify-center p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="profile-dialog-title"
      data-testid="profile-dialog"
    >
      <div class="absolute inset-0 bg-slate-950/45 backdrop-blur-[2px]" aria-hidden="true" @click="emit('close')" />

      <div
        class="relative w-full max-w-md overflow-hidden rounded-2xl border shadow-2xl wa-surface"
        style="border-color: var(--wa-border)"
      >
        <header class="flex items-center justify-between border-b px-5 py-3.5" style="border-color: var(--wa-border)">
          <div class="flex items-center gap-2">
            <UserRound class="h-4 w-4" style="color: var(--wa-indigo-text)" aria-hidden="true" />
            <h2 id="profile-dialog-title" class="text-sm font-semibold" style="color: var(--wa-text-primary)">
              个人主页
            </h2>
          </div>
          <button
            type="button"
            aria-label="关闭个人主页"
            class="inline-flex min-h-8 min-w-8 items-center justify-center rounded-lg p-1.5 transition hover:opacity-80"
            style="color: var(--wa-text-muted)"
            @click="emit('close')"
          >
            <X class="h-4 w-4" aria-hidden="true" />
          </button>
        </header>

        <div class="space-y-5 px-5 py-5">
          <!-- Avatar & User Summary (read-only avatar display) -->
          <div class="flex items-center gap-4">
            <div
              class="flex h-14 w-14 shrink-0 items-center justify-center overflow-hidden rounded-full bg-gradient-to-br from-indigo-600 to-emerald-500 text-lg font-bold text-white ring-1 ring-black/5"
            >
              <img v-if="avatarUrl" :src="avatarUrl" alt="当前头像" class="h-full w-full object-cover" />
              <span v-else>{{ initial }}</span>
            </div>
            <div class="min-w-0 flex-1">
              <p class="truncate text-base font-semibold" style="color: var(--wa-text-primary)">
                {{ authStore.user?.username ?? '未登录' }}
              </p>
            </div>
          </div>

          <!-- Username -->
          <div class="space-y-1.5">
            <label for="profile-username" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
              用户名
            </label>
            <div class="flex items-center gap-2">
              <input
                id="profile-username"
                v-model="username"
                type="text"
                maxlength="64"
                autocomplete="username"
                data-testid="profile-username-input"
                class="min-h-9 min-w-0 flex-1 rounded-lg border px-3 py-1.5 text-sm outline-none transition focus:border-slate-400"
                style="border-color: var(--wa-border); color: var(--wa-text-primary); background-color: transparent"
                @keyup.enter="handleSaveUsername"
              />
              <button
                type="button"
                data-testid="profile-save-btn"
                class="inline-flex min-h-9 items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition disabled:cursor-not-allowed disabled:opacity-50"
                style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
                :disabled="!usernameChanged || saving"
                @click="handleSaveUsername"
              >
                <Loader2 v-if="saving" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                <span>保存</span>
              </button>
            </div>
          </div>

          <p v-if="errorMessage" class="rounded-lg bg-red-500/10 px-3 py-2 text-xs text-red-500" role="alert">
            {{ errorMessage }}
          </p>
          <p
            v-if="successMessage"
            class="rounded-lg bg-emerald-500/10 px-3 py-2 text-xs"
            style="color: var(--wa-emerald-text)"
            role="status"
          >
            {{ successMessage }}
          </p>

          <!-- Account actions -->
          <div class="border-t pt-4" style="border-color: var(--wa-border)">
            <button
              type="button"
              data-testid="profile-logout-btn"
              class="flex min-h-9 w-full items-center justify-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs font-medium transition hover:shadow-2xs"
              style="color: var(--wa-text-primary)"
              @click="emit('logout')"
            >
              <LogOut class="h-3.5 w-3.5" aria-hidden="true" />
              <span>退出登录</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  </Teleport>
</template>
