<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Camera, Loader2, LogOut, Trash2, UserRound, X } from 'lucide-vue-next';
import * as userApi from '@/api/user';
import { ApiError } from '@/api/client';
import { useAuthStore } from '@/stores/auth';

const props = defineProps<{ open: boolean }>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'logout'): void;
  (e: 'deleted'): void;
}>();

const authStore = useAuthStore();

const username = ref('');
const saving = ref(false);
const uploading = ref(false);
const deleting = ref(false);
const errorMessage = ref<string | null>(null);
const successMessage = ref<string | null>(null);
const deleteConfirmOpen = ref(false);
const deletePassword = ref('');
const fileInput = ref<HTMLInputElement | null>(null);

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
      deleteConfirmOpen.value = false;
      deletePassword.value = '';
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

function handlePickAvatar(): void {
  fileInput.value?.click();
}

async function handleAvatarSelected(event: Event): Promise<void> {
  const target = event.target as HTMLInputElement;
  const file = target.files?.[0];
  target.value = '';
  if (!file) return;
  clearFeedback();
  uploading.value = true;
  try {
    const uploaded = await userApi.uploadFile(file, 'avatars');
    const updated = await userApi.updateProfile({ avatarUrl: uploaded.url });
    authStore.setUser(updated);
    successMessage.value = '头像已更新';
  } catch (err) {
    errorMessage.value = describeError(err, '头像上传失败');
  } finally {
    uploading.value = false;
  }
}

async function handleRemoveAvatar(): Promise<void> {
  clearFeedback();
  uploading.value = true;
  try {
    const updated = await userApi.updateProfile({ avatarUrl: '' });
    authStore.setUser(updated);
    successMessage.value = '头像已移除';
  } catch (err) {
    errorMessage.value = describeError(err, '移除头像失败');
  } finally {
    uploading.value = false;
  }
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

async function handleDeleteAccount(): Promise<void> {
  if (deletePassword.value.length === 0) {
    errorMessage.value = '请输入密码以确认注销';
    return;
  }
  clearFeedback();
  deleting.value = true;
  try {
    await userApi.deleteAccount(deletePassword.value);
    deleteConfirmOpen.value = false;
    deletePassword.value = '';
    emit('deleted');
  } catch (err) {
    errorMessage.value = describeError(err, '注销账号失败');
  } finally {
    deleting.value = false;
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
          <!-- Avatar -->
          <div class="flex items-center gap-4">
            <button
              type="button"
              class="group relative flex h-16 w-16 shrink-0 items-center justify-center overflow-hidden rounded-full bg-gradient-to-br from-indigo-600 to-emerald-500 text-lg font-bold text-white ring-1 ring-black/5"
              :aria-label="uploading ? '头像上传中' : '更换头像'"
              data-testid="profile-avatar-btn"
              :disabled="uploading"
              @click="handlePickAvatar"
            >
              <img v-if="avatarUrl" :src="avatarUrl" alt="当前头像" class="h-full w-full object-cover" />
              <span v-else>{{ initial }}</span>
              <span
                class="absolute inset-0 flex items-center justify-center bg-slate-950/45 opacity-0 transition group-hover:opacity-100"
              >
                <Loader2 v-if="uploading" class="h-5 w-5 animate-spin" aria-hidden="true" />
                <Camera v-else class="h-5 w-5" aria-hidden="true" />
              </span>
            </button>
            <div class="min-w-0 flex-1 space-y-1.5">
              <p class="truncate text-sm font-semibold" style="color: var(--wa-text-primary)">
                {{ authStore.user?.username ?? '未登录' }}
              </p>
              <p class="text-[11px]" style="color: var(--wa-text-muted)">
                支持 PNG / JPEG / GIF / WebP，最大 10MB
              </p>
              <div class="flex items-center gap-2">
                <button
                  type="button"
                  class="inline-flex min-h-7 items-center gap-1 rounded-lg border px-2 py-1 text-[11px] font-medium transition hover:shadow-2xs"
                  style="color: var(--wa-text-primary)"
                  :disabled="uploading"
                  @click="handlePickAvatar"
                >
                  <Camera class="h-3 w-3" aria-hidden="true" />
                  <span>更换头像</span>
                </button>
                <button
                  v-if="avatarUrl"
                  type="button"
                  class="inline-flex min-h-7 items-center gap-1 rounded-lg border px-2 py-1 text-[11px] font-medium transition hover:text-red-500"
                  style="color: var(--wa-text-secondary)"
                  :disabled="uploading"
                  @click="handleRemoveAvatar"
                >
                  <Trash2 class="h-3 w-3" aria-hidden="true" />
                  <span>移除</span>
                </button>
              </div>
            </div>
            <input
              ref="fileInput"
              type="file"
              accept="image/png,image/jpeg,image/gif,image/webp"
              class="hidden"
              data-testid="profile-avatar-input"
              @change="handleAvatarSelected"
            />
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
                class="min-h-9 min-w-0 flex-1 rounded-lg border px-3 py-1.5 text-sm outline-none transition focus:ring-2"
                style="border-color: var(--wa-border); color: var(--wa-text-primary); background-color: transparent"
                @keyup.enter="handleSaveUsername"
              />
              <button
                type="button"
                data-testid="profile-save-btn"
                class="inline-flex min-h-9 items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition disabled:cursor-not-allowed disabled:opacity-50"
                style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
                :disabled="!usernameChanged || saving || uploading"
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
          <div class="space-y-2 border-t pt-4" style="border-color: var(--wa-border)">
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

            <button
              v-if="!deleteConfirmOpen"
              type="button"
              data-testid="profile-delete-btn"
              class="flex min-h-9 w-full items-center justify-center gap-1.5 rounded-lg border border-red-500/30 px-3 py-1.5 text-xs font-medium text-red-500 transition hover:bg-red-500/10"
              @click="deleteConfirmOpen = true; clearFeedback()"
            >
              <Trash2 class="h-3.5 w-3.5" aria-hidden="true" />
              <span>注销账号</span>
            </button>
            <div v-else class="space-y-2 rounded-lg border border-red-500/30 p-3">
              <p class="text-xs text-red-500">
                注销后账号将无法登录，历史数据保留用于审计。请输入密码确认：
              </p>
              <input
                v-model="deletePassword"
                type="password"
                autocomplete="current-password"
                data-testid="profile-delete-password"
                class="w-full rounded-lg border px-3 py-1.5 text-sm outline-none"
                style="border-color: var(--wa-border); color: var(--wa-text-primary); background-color: transparent"
                placeholder="当前登录密码"
              />
              <div class="flex items-center gap-2">
                <button
                  type="button"
                  data-testid="profile-delete-confirm"
                  class="inline-flex min-h-8 flex-1 items-center justify-center rounded-lg bg-red-500 px-3 py-1.5 text-xs font-semibold text-white transition hover:bg-red-600 disabled:opacity-50"
                  :disabled="deleting"
                  @click="handleDeleteAccount"
                >
                  <Loader2 v-if="deleting" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                  <span>确认注销</span>
                </button>
                <button
                  type="button"
                  class="inline-flex min-h-8 flex-1 items-center justify-center rounded-lg border px-3 py-1.5 text-xs font-medium transition"
                  style="color: var(--wa-text-secondary)"
                  :disabled="deleting"
                  @click="deleteConfirmOpen = false; deletePassword = ''"
                >
                  <span>取消</span>
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  </Teleport>
</template>