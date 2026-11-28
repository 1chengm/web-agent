<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import {
  Brain,
  Camera,
  ChevronDown,
  Loader2,
  LogOut,
  Trash2,
  UserRound,
  X,
} from 'lucide-vue-next';
import * as userApi from '@/api/user';
import type { DailyMemoryItem } from '@/api/user';
import { ApiError } from '@/api/client';
import { useAuthStore } from '@/stores/auth';

const props = defineProps<{ open: boolean }>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'logout'): void;
}>();

const authStore = useAuthStore();

type ProfileTab = 'profile' | 'memory';
const activeTab = ref<ProfileTab>('profile');

const username = ref('');
const saving = ref(false);
const uploading = ref(false);
const errorMessage = ref<string | null>(null);
const successMessage = ref<string | null>(null);
const fileInput = ref<HTMLInputElement | null>(null);

// Long-term memory state (User-level shared across chat / web_app / ppt)
const memoryLoaded = ref(false);
const memoryLoading = ref(false);
const memorySaving = ref(false);
const memoryDraft = ref('');
const memoryOriginal = ref('');
const memoryMaxChars = ref(32768);
const memoryUpdatedAt = ref<string | null>(null);
const dailyFiles = ref<DailyMemoryItem[]>([]);
const deletingDailyFile = ref<string | null>(null);
const clearConfirmOpen = ref(false);
const dailySectionOpen = ref(false);
const memoryError = ref<string | null>(null);
const memorySuccess = ref<string | null>(null);

const avatarUrl = computed(() => authStore.user?.avatarUrl ?? null);
const initial = computed(() => (authStore.user?.username?.[0] ?? 'U').toUpperCase());
const usernameChanged = computed(
  () => username.value.trim().length > 0 && username.value.trim() !== authStore.user?.username,
);
const memoryChanged = computed(() => memoryDraft.value !== memoryOriginal.value);
const memoryOverLimit = computed(() => memoryDraft.value.length > memoryMaxChars.value);

watch(
  () => props.open,
  (open) => {
    if (open) {
      activeTab.value = 'profile';
      username.value = authStore.user?.username ?? '';
      errorMessage.value = null;
      successMessage.value = null;
      memoryError.value = null;
      memorySuccess.value = null;
      clearConfirmOpen.value = false;
      memoryLoaded.value = false;
    }
  },
  { immediate: true },
);

watch(activeTab, (tab) => {
  if (tab === 'memory' && !memoryLoaded.value && !memoryLoading.value) {
    void loadUserMemory();
  }
});

function clearFeedback(): void {
  errorMessage.value = null;
  successMessage.value = null;
}

function clearMemoryFeedback(): void {
  memoryError.value = null;
  memorySuccess.value = null;
}

function describeError(err: unknown, fallback: string): string {
  if (err instanceof ApiError) return err.message;
  if (err instanceof Error) return err.message;
  return fallback;
}

function handlePickAvatar(): void {
  if (uploading.value) return;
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

function applyMemoryResponse(data: userApi.UserMemoryData): void {
  memoryDraft.value = data.content ?? '';
  memoryOriginal.value = data.content ?? '';
  memoryMaxChars.value = data.maxChars || 32768;
  memoryUpdatedAt.value = data.updatedAt ?? null;
  dailyFiles.value = Array.isArray(data.dailyFiles) ? data.dailyFiles : [];
  memoryLoaded.value = true;
}

async function loadUserMemory(): Promise<void> {
  clearMemoryFeedback();
  memoryLoading.value = true;
  try {
    const data = await userApi.fetchUserMemory();
    applyMemoryResponse(data);
  } catch (err) {
    memoryError.value = describeError(err, '加载长期记忆失败');
  } finally {
    memoryLoading.value = false;
  }
}

async function handleSaveMemory(): Promise<void> {
  if (!memoryChanged.value || memoryOverLimit.value || memorySaving.value) return;
  clearMemoryFeedback();
  clearConfirmOpen.value = false;
  memorySaving.value = true;
  try {
    const data = await userApi.updateUserMemory(memoryDraft.value);
    applyMemoryResponse(data);
    memorySuccess.value = '长期记忆已保存，将在下一轮对话中自动生效';
  } catch (err) {
    memoryError.value = describeError(err, '保存长期记忆失败');
  } finally {
    memorySaving.value = false;
  }
}

async function handleConfirmClearMemory(): Promise<void> {
  if (memorySaving.value) return;
  clearMemoryFeedback();
  memorySaving.value = true;
  try {
    const data = await userApi.updateUserMemory('');
    applyMemoryResponse(data);
    clearConfirmOpen.value = false;
    memorySuccess.value = '已清空核心长期记忆';
  } catch (err) {
    memoryError.value = describeError(err, '清空长期记忆失败');
  } finally {
    memorySaving.value = false;
  }
}

async function handleDeleteDailyMemory(filename: string): Promise<void> {
  if (deletingDailyFile.value) return;
  clearMemoryFeedback();
  deletingDailyFile.value = filename;
  try {
    const data = await userApi.deleteDailyMemory(filename);
    applyMemoryResponse(data);
    memorySuccess.value = `已删除按日记忆 ${filename}`;
  } catch (err) {
    memoryError.value = describeError(err, '删除按日记忆失败');
  } finally {
    deletingDailyFile.value = null;
  }
}

function formatUpdatedAt(iso?: string | null): string {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  return d.toLocaleString('zh-CN', { hour12: false });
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
        class="relative flex max-h-[86vh] w-full flex-col overflow-hidden rounded-2xl border shadow-2xl transition-[max-width] duration-150 wa-surface"
        :class="activeTab === 'memory' ? 'max-w-xl' : 'max-w-md'"
        style="border-color: var(--wa-border)"
      >
        <header class="flex shrink-0 items-center justify-between border-b px-5 py-3.5" style="border-color: var(--wa-border)">
          <div class="flex items-center gap-3">
            <h2 id="profile-dialog-title" class="visually-hidden">个人主页与长期记忆</h2>
            <div role="tablist" aria-label="个人主页标签页" class="inline-flex items-center gap-1 rounded-xl p-0.5 wa-subtle">
              <button
                type="button"
                role="tab"
                data-testid="profile-tab-basic"
                :aria-selected="activeTab === 'profile'"
                class="inline-flex min-h-7.5 items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium transition"
                :class="activeTab === 'profile' ? 'shadow-2xs wa-surface' : 'hover:opacity-80'"
                :style="
                  activeTab === 'profile'
                    ? 'color: var(--wa-text-primary)'
                    : 'color: var(--wa-text-secondary)'
                "
                @click="activeTab = 'profile'"
              >
                <UserRound class="h-3.5 w-3.5" aria-hidden="true" />
                <span>个人主页</span>
              </button>

              <button
                type="button"
                role="tab"
                data-testid="profile-tab-memory"
                :aria-selected="activeTab === 'memory'"
                class="inline-flex min-h-7.5 items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium transition"
                :class="activeTab === 'memory' ? 'shadow-2xs wa-surface' : 'hover:opacity-80'"
                :style="
                  activeTab === 'memory'
                    ? 'color: var(--wa-text-primary)'
                    : 'color: var(--wa-text-secondary)'
                "
                @click="activeTab = 'memory'"
              >
                <Brain class="h-3.5 w-3.5" aria-hidden="true" />
                <span>长期记忆</span>
              </button>
            </div>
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

        <!-- Tab 1: Basic Profile (Click Avatar to Upload, Rename, Logout) -->
        <div v-if="activeTab === 'profile'" class="space-y-5 overflow-y-auto px-5 py-5">
          <div class="flex items-center gap-4">
            <button
              type="button"
              class="group relative flex h-16 w-16 shrink-0 cursor-pointer items-center justify-center overflow-hidden rounded-full bg-gradient-to-br from-indigo-600 to-emerald-500 text-lg font-bold text-white ring-1 ring-black/5"
              :aria-label="uploading ? '头像上传中' : '点击更换头像'"
              title="点击上传新头像"
              data-testid="profile-avatar-btn"
              :disabled="uploading"
              @click="handlePickAvatar"
            >
              <img v-if="avatarUrl" :src="avatarUrl" alt="当前头像" class="h-full w-full object-cover" />
              <span v-else>{{ initial }}</span>
              <span
                class="absolute inset-0 flex items-center justify-center bg-slate-950/45 transition"
                :class="uploading ? 'opacity-100' : 'opacity-0 group-hover:opacity-100'"
              >
                <Loader2 v-if="uploading" class="h-5 w-5 animate-spin" aria-hidden="true" />
                <Camera v-else class="h-5 w-5" aria-hidden="true" />
              </span>
            </button>

            <div class="min-w-0 flex-1">
              <p class="truncate text-base font-semibold" style="color: var(--wa-text-primary)">
                {{ authStore.user?.username ?? '未登录' }}
              </p>
              <p class="mt-0.5 text-[11.5px]" style="color: var(--wa-text-muted)">
                点击左侧头像可上传新头像
              </p>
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
                class="min-h-9 min-w-0 flex-1 rounded-lg border px-3 py-1.5 text-sm outline-none transition focus:border-slate-400"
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

        <!-- Tab 2: User-Level Long-Term Memory (MEMORY.md + Daily Archive) -->
        <div v-else class="flex min-h-0 flex-1 flex-col space-y-4 overflow-y-auto px-5 py-4">
          <div class="space-y-1">
            <div class="flex items-center justify-between gap-2">
              <p class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                核心长期记忆（MEMORY.md）
              </p>
              <span
                v-if="memoryUpdatedAt"
                class="text-[11px]"
                style="color: var(--wa-text-muted)"
              >
                更新于 {{ formatUpdatedAt(memoryUpdatedAt) }}
              </span>
            </div>
            <p class="text-[11.5px] leading-relaxed" style="color: var(--wa-text-muted)">
              按当前账号独立隔离，自动在「对话 / 构建应用 / PPT 生成」全模式共享。可手动增删个人偏好、技术栈或常用背景信息。
            </p>
          </div>

          <div
            v-if="memoryLoading"
            class="flex items-center justify-center gap-2 py-10 text-xs"
            style="color: var(--wa-text-muted)"
          >
            <Loader2 class="h-4 w-4 animate-spin" aria-hidden="true" />
            <span>正在加载长期记忆…</span>
          </div>

          <template v-else>
            <div class="space-y-1.5">
              <label for="profile-memory-editor" class="visually-hidden">长期记忆内容</label>
              <textarea
                id="profile-memory-editor"
                v-model="memoryDraft"
                data-testid="memory-content-textarea"
                rows="9"
                placeholder="例如：&#10;- 我是 Java 后端工程师，常用技术栈为 Spring Boot + Vue 3&#10;- 回答请保持简洁，优先给出可执行方案&#10;- PPT 默认偏好极简或杂志编辑风"
                class="w-full resize-y rounded-xl border p-3 font-mono text-xs leading-relaxed outline-none transition focus:border-slate-400"
                style="border-color: var(--wa-border); color: var(--wa-text-primary); background-color: transparent"
              />
              <div class="flex items-center justify-between text-[11px]">
                <span :class="memoryOverLimit ? 'font-medium text-red-500' : ''" :style="memoryOverLimit ? undefined : 'color: var(--wa-text-muted)'">
                  {{ memoryDraft.length.toLocaleString() }} / {{ memoryMaxChars.toLocaleString() }} 字符
                </span>
                <div class="flex items-center gap-2">
                  <template v-if="!clearConfirmOpen">
                    <button
                      v-if="memoryOriginal.length > 0 || memoryDraft.length > 0"
                      type="button"
                      data-testid="memory-clear-btn"
                      :disabled="memorySaving"
                      class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:border-red-500/40 hover:text-red-500 disabled:opacity-50"
                      style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                      @click="clearConfirmOpen = true; clearMemoryFeedback()"
                    >
                      <Trash2 class="h-3 w-3" aria-hidden="true" />
                      <span>清空记忆</span>
                    </button>
                  </template>
                  <template v-else>
                    <button
                      type="button"
                      data-testid="memory-clear-confirm-btn"
                      :disabled="memorySaving"
                      class="inline-flex min-h-7.5 items-center gap-1 rounded-lg bg-red-600 px-2.5 py-1 text-xs font-semibold text-white transition hover:bg-red-700 disabled:opacity-50"
                      @click="handleConfirmClearMemory"
                    >
                      <span>确认清空</span>
                    </button>
                    <button
                      type="button"
                      :disabled="memorySaving"
                      class="inline-flex min-h-7.5 items-center rounded-lg border px-2 py-1 text-xs transition"
                      style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                      @click="clearConfirmOpen = false"
                    >
                      <span>取消</span>
                    </button>
                  </template>

                  <button
                    type="button"
                    data-testid="memory-save-btn"
                    :disabled="!memoryChanged || memoryOverLimit || memorySaving"
                    class="inline-flex min-h-7.5 items-center gap-1.5 rounded-lg px-3 py-1 text-xs font-semibold transition disabled:cursor-not-allowed disabled:opacity-45"
                    style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
                    @click="handleSaveMemory"
                  >
                    <Loader2 v-if="memorySaving" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                    <span>保存记忆</span>
                  </button>
                </div>
              </div>
            </div>

            <p v-if="memoryError" class="rounded-lg bg-red-500/10 px-3 py-2 text-xs text-red-500" role="alert">
              {{ memoryError }}
            </p>
            <p
              v-if="memorySuccess"
              class="rounded-lg bg-emerald-500/10 px-3 py-2 text-xs"
              style="color: var(--wa-emerald-text)"
              role="status"
            >
              {{ memorySuccess }}
            </p>

            <!-- Collapsible Daily Memory Archive (memory/YYYY-MM-DD.md) -->
            <div class="border-t pt-3" style="border-color: var(--wa-border)">
              <button
                type="button"
                data-testid="daily-memory-toggle"
                class="flex w-full items-center justify-between text-left text-xs font-medium transition hover:opacity-80"
                style="color: var(--wa-text-secondary)"
                @click="dailySectionOpen = !dailySectionOpen"
              >
                <span>按日归档记忆（{{ dailyFiles.length }} 条）</span>
                <ChevronDown
                  class="h-3.5 w-3.5 transition-transform"
                  :class="dailySectionOpen ? 'rotate-180' : ''"
                  aria-hidden="true"
                />
              </button>

              <div v-if="dailySectionOpen" class="mt-2.5 space-y-2">
                <p
                  v-if="dailyFiles.length === 0"
                  class="rounded-xl border border-dashed px-3 py-4 text-center text-xs"
                  style="border-color: var(--wa-border); color: var(--wa-text-muted)"
                >
                  暂无按日归档记忆
                </p>

                <div
                  v-for="item in dailyFiles"
                  :key="item.filename"
                  :data-testid="`daily-memory-item-${item.filename}`"
                  class="rounded-xl border p-2.5 wa-subtle"
                >
                  <div class="mb-1 flex items-center justify-between gap-2">
                    <span class="font-mono text-[11.5px] font-semibold" style="color: var(--wa-text-primary)">
                      {{ item.date }}
                    </span>
                    <button
                      type="button"
                      :data-testid="`daily-memory-delete-${item.filename}`"
                      :disabled="deletingDailyFile === item.filename"
                      aria-label="删除该日记忆"
                      title="删除该日记忆"
                      class="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] transition hover:bg-red-500/10 hover:text-red-500 disabled:opacity-50"
                      style="color: var(--wa-text-muted)"
                      @click="handleDeleteDailyMemory(item.filename)"
                    >
                      <Loader2 v-if="deletingDailyFile === item.filename" class="h-3 w-3 animate-spin" aria-hidden="true" />
                      <Trash2 v-else class="h-3 w-3" aria-hidden="true" />
                      <span>删除</span>
                    </button>
                  </div>
                  <p class="max-h-24 overflow-y-auto whitespace-pre-wrap break-words font-mono text-[11px] leading-relaxed" style="color: var(--wa-text-secondary)">
                    {{ item.content }}
                  </p>
                </div>
              </div>
            </div>
          </template>
        </div>
      </div>
    </div>
  </Teleport>
</template>
