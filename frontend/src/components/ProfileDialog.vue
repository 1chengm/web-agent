<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import {
  BarChart3,
  Bot,
  Brain,
  Camera,
  Check,
  CheckCircle2,
  ChevronDown,
  Copy,
  Cpu,
  Eye,
  EyeOff,
  KeyRound,
  Link2,
  Loader2,
  LogOut,
  Mail,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  Trash2,
  Unlink,
  UserRound,
  Users,
  X,
} from 'lucide-vue-next';
import * as channelApi from '@/api/channel';
import * as userApi from '@/api/user';
import type { DailyMemoryItem } from '@/api/user';
import { ApiError } from '@/api/client';
import AccountQuotaCard from '@/components/AccountQuotaCard.vue';
import GitHubIcon from '@/components/GitHubIcon.vue';
import ModelProviderPanel from '@/components/ModelProviderPanel.vue';
import QqIcon from '@/components/QqIcon.vue';
import SkillManagerPanel from '@/components/SkillManagerPanel.vue';
import UserManagementPanel from '@/components/UserManagementPanel.vue';
import UserUsagePanel from '@/components/UserUsagePanel.vue';
import { useEmailCountdown } from '@/composables/useEmailCountdown';
import { useAuthStore } from '@/stores/auth';
import { useModelStore } from '@/stores/model';
import type { ChannelBindCodeResponse, ChannelBindingItem } from '@/types/channel';
import {
  getUserDisplayName,
  getUserInitial,
  isValidEmail,
  isValidEmailCode,
  redirectToExternalUrl,
} from '@/utils/auth';
import { buildCopyAnnouncement, copyTextToClipboard } from '@/utils/clipboard';

export type ProfileTab =
  | 'profile'
  | 'security'
  | 'models'
  | 'memory'
  | 'usage'
  | 'skills'
  | 'users';

const props = withDefaults(
  defineProps<{
    open: boolean;
    initialTab?: ProfileTab;
    notice?: string | null;
  }>(),
  {
    initialTab: 'profile',
    notice: null,
  },
);

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'logout'): void;
}>();

const authStore = useAuthStore();
const modelStore = useModelStore();

const activeTab = ref<ProfileTab>('profile');
const usageInitialView = ref<'daily' | 'ledger'>('daily');

const isAdmin = computed(() =>
  (authStore.user?.roles ?? []).some((r) => r.toUpperCase() === 'ADMIN'),
);

const TAB_META: Record<ProfileTab, { title: string; subtitle?: string }> = {
  profile: { title: '账号与配额' },
  security: { title: '账号安全', subtitle: '绑定/换绑邮箱、设置密码、管理第三方 OAuth 与 IM 机器人' },
  models: { title: '模型供应商', subtitle: '接入自有 OpenAI / Anthropic 兼容 API，切换模型并免扣平台配额' },
  memory: { title: '长期记忆' },
  usage: { title: '用量统计', subtitle: '查看每日 Token 消耗趋势与配额变动流水账本' },
  skills: { title: '技能仓库', subtitle: '统一管理平台 Agent Skills、安全扫描与 Git 一键导入' },
  users: { title: '用户管理', subtitle: '检索平台用户、分配配额等级、手动调额与控制账号启停' },
};

const currentMeta = computed(() => TAB_META[activeTab.value] ?? TAB_META.profile);

function handleOpenLedgerFromQuota(): void {
  usageInitialView.value = 'ledger';
  activeTab.value = 'usage';
}

function handleKeydown(event: KeyboardEvent): void {
  if (props.open && event.key === 'Escape') {
    emit('close');
  }
}

onMounted(() => {
  if (typeof window !== 'undefined') {
    window.addEventListener('keydown', handleKeydown);
  }
});

// Tab 1: Basic Profile state
const nickname = ref('');
const saving = ref(false);
const uploading = ref(false);
const errorMessage = ref<string | null>(null);
const successMessage = ref<string | null>(null);
const fileInput = ref<HTMLInputElement | null>(null);

// Tab 2: Account Security state
const bindEmailInput = ref('');
const bindEmailCode = ref('');
const sendingBindCode = ref(false);
const bindingEmail = ref(false);
const emailCountdown = useEmailCountdown();
const emailSecurityError = ref<string | null>(null);
const emailSecuritySuccess = ref<string | null>(null);

const oldPassword = ref('');
const newPassword = ref('');
const confirmNewPassword = ref('');
const showPasswords = ref(false);
const savingPassword = ref(false);
const passwordError = ref<string | null>(null);
const passwordSuccess = ref<string | null>(null);

type OAuthProviderKey = 'github' | 'qq';

const OAUTH_PROVIDERS: ReadonlyArray<{
  key: OAuthProviderKey;
  code: string;
  label: string;
  description: string;
}> = [
  {
    key: 'github',
    code: 'GITHUB',
    label: 'GitHub',
    description: '绑定 GitHub 账号后，可使用 GitHub 一键快捷登录。',
  },
  {
    key: 'qq',
    code: 'QQ',
    label: 'QQ',
    description: '绑定 QQ 账号后，可使用 QQ 一键快捷登录。',
  },
];

const oauthBusyProvider = ref<OAuthProviderKey | null>(null);
const oauthBusy = computed(() => oauthBusyProvider.value !== null);
const unbindConfirmProvider = ref<OAuthProviderKey | null>(null);
const oauthError = ref<string | null>(null);
const oauthSuccess = ref<string | null>(null);

// Tab 2 Section 4: IM Channel Bot Binding (Feishu / QQ)
const channelBindings = ref<ChannelBindingItem[]>([]);
const channelBindingsLoaded = ref(false);
const channelBindingsLoading = ref(false);
const generatingBindCode = ref(false);
const channelBindCode = ref<ChannelBindCodeResponse | null>(null);
const bindCodeCountdown = useEmailCountdown();
const bindCodeCopyState = ref<'copied' | 'failed' | null>(null);
const bindCodeCopyAnnouncement = ref('');
let bindCodeCopyTimer: ReturnType<typeof setTimeout> | null = null;
const channelUnbindConfirmId = ref<number | null>(null);
const channelUnbindingId = ref<number | null>(null);
const channelError = ref<string | null>(null);
const channelSuccess = ref<string | null>(null);

// Tab 3: Long-term memory state (User-level shared across chat / web_app / ppt)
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
const displayName = computed(() => getUserDisplayName(authStore.user));
const initial = computed(() => getUserInitial(authStore.user));
const nicknameChanged = computed(() => {
  const trimmed = nickname.value.trim();
  return trimmed.length > 0 && trimmed !== (authStore.user?.nickname ?? '');
});
const hasPassword = computed(() => Boolean(authStore.user?.hasPassword));
function findOAuthBinding(code: string) {
  return authStore.user?.oauthBindings?.find((b) => b.provider.toUpperCase() === code) ?? null;
}
const memoryChanged = computed(() => memoryDraft.value !== memoryOriginal.value);
const memoryOverLimit = computed(() => memoryDraft.value.length > memoryMaxChars.value);

function resetSecurityState(): void {
  bindEmailInput.value = '';
  bindEmailCode.value = '';
  emailCountdown.stop();
  emailSecurityError.value = null;
  emailSecuritySuccess.value = null;

  oldPassword.value = '';
  newPassword.value = '';
  confirmNewPassword.value = '';
  showPasswords.value = false;
  passwordError.value = null;
  passwordSuccess.value = null;

  unbindConfirmProvider.value = null;
  oauthBusyProvider.value = null;
  oauthError.value = null;
  oauthSuccess.value = props.notice ?? null;

  channelBindingsLoaded.value = false;
  channelBindCode.value = null;
  bindCodeCountdown.stop();
  clearBindCodeCopyState();
  channelUnbindConfirmId.value = null;
  channelUnbindingId.value = null;
  channelError.value = null;
  channelSuccess.value = null;
}

function clearBindCodeCopyState(): void {
  if (bindCodeCopyTimer !== null) {
    clearTimeout(bindCodeCopyTimer);
    bindCodeCopyTimer = null;
  }
  bindCodeCopyState.value = null;
  bindCodeCopyAnnouncement.value = '';
}

onBeforeUnmount(() => {
  clearBindCodeCopyState();
  if (typeof window !== 'undefined') {
    window.removeEventListener('keydown', handleKeydown);
  }
});

watch(
  () => props.open,
  (open) => {
    if (open) {
      nickname.value = authStore.user?.nickname ?? '';
      errorMessage.value = null;
      successMessage.value = null;
      memoryError.value = null;
      memorySuccess.value = null;
      clearConfirmOpen.value = false;
      memoryLoaded.value = false;
      usageInitialView.value = 'daily';
      resetSecurityState();
      const targetTab = props.initialTab ?? 'profile';
      if ((targetTab === 'skills' || targetTab === 'users') && !isAdmin.value) {
        activeTab.value = 'profile';
      } else {
        activeTab.value = targetTab;
      }
      void modelStore.loadQuota(true);
    } else {
      emailCountdown.stop();
      bindCodeCountdown.stop();
      clearBindCodeCopyState();
    }
  },
  { immediate: true },
);

watch(
  () => [props.open, activeTab.value] as const,
  ([open, tab]) => {
    if (!open) return;
    if (tab === 'memory' && !memoryLoaded.value && !memoryLoading.value) {
      void loadUserMemory();
    } else if (tab === 'security' && !channelBindingsLoaded.value && !channelBindingsLoading.value) {
      void loadChannelBindings();
    }
  },
  { immediate: true },
);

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

async function handleSaveNickname(): Promise<void> {
  if (!nicknameChanged.value) return;
  clearFeedback();
  const trimmed = nickname.value.trim();
  if (trimmed.length > 64) {
    errorMessage.value = '昵称长度不能超过 64 个字符';
    return;
  }
  saving.value = true;
  try {
    const updated = await userApi.updateProfile({ nickname: trimmed });
    authStore.setUser(updated);
    nickname.value = updated.nickname;
    successMessage.value = '昵称已更新';
  } catch (err) {
    errorMessage.value = describeError(err, '昵称修改失败');
  } finally {
    saving.value = false;
  }
}

async function handleSendBindEmailCode(): Promise<void> {
  emailSecurityError.value = null;
  emailSecuritySuccess.value = null;

  const trimmedEmail = bindEmailInput.value.trim().toLowerCase();
  if (!isValidEmail(trimmedEmail)) {
    emailSecurityError.value = '请输入有效的邮箱地址';
    return;
  }

  sendingBindCode.value = true;
  try {
    const res = await userApi.sendBindEmailCode(trimmedEmail);
    emailCountdown.start(res.cooldownSeconds || 60);
    emailSecuritySuccess.value = '验证码已发送，请查收邮件';
  } catch (err) {
    emailSecurityError.value = describeError(err, '发送验证码失败');
  } finally {
    sendingBindCode.value = false;
  }
}

async function handleBindEmail(): Promise<void> {
  emailSecurityError.value = null;
  emailSecuritySuccess.value = null;

  const trimmedEmail = bindEmailInput.value.trim().toLowerCase();
  const trimmedCode = bindEmailCode.value.trim();
  if (!isValidEmail(trimmedEmail)) {
    emailSecurityError.value = '请输入有效的邮箱地址';
    return;
  }
  if (!isValidEmailCode(trimmedCode)) {
    emailSecurityError.value = '请输入 6 位数字验证码';
    return;
  }

  const wasBound = Boolean(authStore.user?.email);
  bindingEmail.value = true;
  try {
    const updated = await userApi.bindEmail({ email: trimmedEmail, code: trimmedCode });
    authStore.setUser(updated);
    bindEmailInput.value = '';
    bindEmailCode.value = '';
    emailCountdown.stop();
    emailSecuritySuccess.value = wasBound ? '邮箱已更换并完成验证' : '邮箱已绑定并完成验证';
  } catch (err) {
    emailSecurityError.value = describeError(err, '邮箱绑定失败');
  } finally {
    bindingEmail.value = false;
  }
}

async function handleSavePassword(): Promise<void> {
  passwordError.value = null;
  passwordSuccess.value = null;

  if (hasPassword.value && !oldPassword.value) {
    passwordError.value = '请输入当前密码';
    return;
  }
  if (newPassword.value.length < 6 || newPassword.value.length > 128) {
    passwordError.value = '新密码长度至少为 6 个字符';
    return;
  }
  if (newPassword.value !== confirmNewPassword.value) {
    passwordError.value = '两次输入的新密码不一致';
    return;
  }

  const wasSet = hasPassword.value;
  savingPassword.value = true;
  try {
    const payload = wasSet
      ? { oldPassword: oldPassword.value, newPassword: newPassword.value }
      : { newPassword: newPassword.value };
    const updated = await userApi.updatePassword(payload);
    authStore.setUser(updated);
    oldPassword.value = '';
    newPassword.value = '';
    confirmNewPassword.value = '';
    passwordSuccess.value = wasSet ? '密码已更新' : '初始密码已设置';
  } catch (err) {
    passwordError.value = describeError(err, wasSet ? '密码修改失败' : '初始密码设置失败');
  } finally {
    savingPassword.value = false;
  }
}

async function handleBindOAuth(provider: OAuthProviderKey, label: string): Promise<void> {
  if (oauthBusy.value) return;
  oauthError.value = null;
  oauthSuccess.value = null;
  oauthBusyProvider.value = provider;
  try {
    const res = await userApi.createOAuthBindUrl(provider);
    redirectToExternalUrl(res.authorizeUrl);
  } catch (err) {
    oauthError.value = describeError(err, `无法发起 ${label} 绑定`);
    oauthBusyProvider.value = null;
  }
}

async function handleConfirmUnbindOAuth(provider: OAuthProviderKey, label: string): Promise<void> {
  if (oauthBusy.value) return;
  oauthError.value = null;
  oauthSuccess.value = null;
  oauthBusyProvider.value = provider;
  try {
    const updated = await userApi.unbindOAuthProvider(provider);
    authStore.setUser(updated);
    unbindConfirmProvider.value = null;
    oauthSuccess.value = `已解绑 ${label} 账号`;
  } catch (err) {
    oauthError.value = describeError(err, `解绑 ${label} 账号失败`);
    unbindConfirmProvider.value = null;
  } finally {
    oauthBusyProvider.value = null;
  }
}

function formatChannelScopeLabel(item: ChannelBindingItem): string {
  const ch = (item.channelType || '').trim().toLowerCase();
  const scope = (item.identityScope || '').trim().toLowerCase();
  if (ch === 'feishu') return '飞书';
  if (ch === 'qq_bot') {
    if (scope === 'group_member') return 'QQ 群聊';
    if (scope === 'dm') return 'QQ 私聊';
    return 'QQ';
  }
  if (ch === 'telegram') return 'Telegram';
  return item.channelType || 'IM 渠道';
}

function channelScopeBadgeClass(item: ChannelBindingItem): string {
  const ch = (item.channelType || '').trim().toLowerCase();
  if (ch === 'feishu') return 'bg-sky-500/12 text-sky-700 dark:text-sky-300';
  if (ch === 'qq_bot') return 'bg-indigo-500/12 text-indigo-700 dark:text-indigo-300';
  return 'bg-slate-500/12 text-slate-700 dark:text-slate-300';
}

function formatCountdownClock(totalSeconds: number): string {
  const safe = Math.max(0, Math.floor(totalSeconds));
  const mins = Math.floor(safe / 60);
  const secs = safe % 60;
  return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}

async function loadChannelBindings(): Promise<void> {
  channelBindingsLoading.value = true;
  channelError.value = null;
  try {
    const list = await channelApi.listChannelBindings();
    channelBindings.value = Array.isArray(list) ? list : [];
    channelBindingsLoaded.value = true;
  } catch (err) {
    channelError.value = describeError(err, '加载已绑定 IM 渠道列表失败');
  } finally {
    channelBindingsLoading.value = false;
  }
}

async function handleGenerateChannelBindCode(): Promise<void> {
  if (generatingBindCode.value) return;
  channelError.value = null;
  channelSuccess.value = null;
  clearBindCodeCopyState();
  generatingBindCode.value = true;
  try {
    const res = await channelApi.generateChannelBindCode();
    channelBindCode.value = res;
    bindCodeCountdown.start(res.expiresInSeconds || 300);
  } catch (err) {
    channelError.value = describeError(err, '生成 IM 绑定码失败');
  } finally {
    generatingBindCode.value = false;
  }
}

async function handleCopyChannelBindCode(): Promise<void> {
  const hint = channelBindCode.value?.commandHint;
  if (!hint) return;
  clearBindCodeCopyState();
  const ok = await copyTextToClipboard(hint);
  bindCodeCopyState.value = ok ? 'copied' : 'failed';
  bindCodeCopyAnnouncement.value = '';
  await nextTick();
  bindCodeCopyAnnouncement.value = buildCopyAnnouncement(ok);
  bindCodeCopyTimer = setTimeout(() => {
    clearBindCodeCopyState();
  }, 2000);
}

async function handleConfirmUnbindChannel(item: ChannelBindingItem): Promise<void> {
  if (channelUnbindingId.value !== null) return;
  channelError.value = null;
  channelSuccess.value = null;
  channelUnbindingId.value = item.id;
  try {
    await channelApi.unbindChannel(item.id);
    channelBindings.value = channelBindings.value.filter((b) => b.id !== item.id);
    channelUnbindConfirmId.value = null;
    channelSuccess.value = `已解绑 ${formatChannelScopeLabel(item)}`;
  } catch (err) {
    channelError.value = describeError(err, `解绑 ${formatChannelScopeLabel(item)} 失败`);
    channelUnbindConfirmId.value = null;
  } finally {
    channelUnbindingId.value = null;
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
      class="fixed inset-0 z-50 flex items-center justify-center p-2 sm:p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="profile-dialog-title"
      data-testid="profile-dialog"
    >
      <div class="absolute inset-0 bg-slate-950/45 backdrop-blur-[2px]" aria-hidden="true" @click="emit('close')" />

      <div
        data-testid="settings-modal-shell"
        class="relative flex h-[min(92dvh,42rem)] w-[min(95vw,56rem)] flex-col overflow-hidden rounded-2xl border shadow-2xl md:flex-row wa-surface"
        style="border-color: var(--wa-border); overscroll-behavior: contain"
      >
        <!-- Left Grouped Settings Navigation (Fixed Sidebar on Desktop, Scrollable Strip on Mobile) -->
        <aside
          class="flex shrink-0 flex-col border-b md:w-52 md:border-r md:border-b-0 wa-sidebar-bg"
          style="border-color: var(--wa-border)"
        >
          <div class="flex items-center justify-between px-4 py-3.5 md:px-4 md:pt-4 md:pb-2.5">
            <h2
              id="profile-dialog-title"
              class="text-[15px] font-semibold tracking-tight"
              style="color: var(--wa-text-primary)"
            >
              设置
            </h2>
            <button
              type="button"
              aria-label="关闭设置"
              class="inline-flex min-h-8 min-w-8 items-center justify-center rounded-lg p-1.5 transition hover:opacity-80 md:hidden"
              style="color: var(--wa-text-muted)"
              @click="emit('close')"
            >
              <X class="h-4 w-4" aria-hidden="true" />
            </button>
          </div>

          <nav
            role="tablist"
            aria-label="设置导航"
            class="flex gap-1 overflow-x-auto px-3 pb-2.5 md:flex-1 md:flex-col md:overflow-x-visible md:overflow-y-auto md:px-2.5 md:pb-4"
          >
            <!-- Group 1: Account -->
            <p
              class="hidden px-2.5 pt-1 pb-1 text-[10.5px] font-semibold uppercase tracking-wider md:block"
              style="color: var(--wa-text-muted)"
            >
              账号
            </p>
            <button
              type="button"
              role="tab"
              data-testid="profile-tab-basic"
              :aria-selected="activeTab === 'profile'"
              class="inline-flex min-h-8.5 shrink-0 items-center gap-2 whitespace-nowrap rounded-xl px-2.5 py-1.5 text-left text-xs font-medium transition"
              :class="activeTab === 'profile' ? 'shadow-2xs wa-surface' : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'"
              :style="activeTab === 'profile' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
              @click="activeTab = 'profile'"
            >
              <UserRound class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>账号与配额</span>
            </button>

            <button
              type="button"
              role="tab"
              data-testid="profile-tab-security"
              :aria-selected="activeTab === 'security'"
              class="inline-flex min-h-8.5 shrink-0 items-center gap-2 whitespace-nowrap rounded-xl px-2.5 py-1.5 text-left text-xs font-medium transition"
              :class="activeTab === 'security' ? 'shadow-2xs wa-surface' : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'"
              :style="activeTab === 'security' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
              @click="activeTab = 'security'"
            >
              <ShieldCheck class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>账号安全</span>
            </button>

            <!-- Group 2: Agent & Models -->
            <p
              class="hidden px-2.5 pt-3 pb-1 text-[10.5px] font-semibold uppercase tracking-wider md:block"
              style="color: var(--wa-text-muted)"
            >
              智能体与模型
            </p>
            <button
              type="button"
              role="tab"
              data-testid="profile-tab-models"
              :aria-selected="activeTab === 'models'"
              class="inline-flex min-h-8.5 shrink-0 items-center gap-2 whitespace-nowrap rounded-xl px-2.5 py-1.5 text-left text-xs font-medium transition"
              :class="activeTab === 'models' ? 'shadow-2xs wa-surface' : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'"
              :style="activeTab === 'models' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
              @click="activeTab = 'models'"
            >
              <Cpu class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>模型供应商</span>
            </button>

            <button
              type="button"
              role="tab"
              data-testid="profile-tab-memory"
              :aria-selected="activeTab === 'memory'"
              class="inline-flex min-h-8.5 shrink-0 items-center gap-2 whitespace-nowrap rounded-xl px-2.5 py-1.5 text-left text-xs font-medium transition"
              :class="activeTab === 'memory' ? 'shadow-2xs wa-surface' : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'"
              :style="activeTab === 'memory' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
              @click="activeTab = 'memory'"
            >
              <Brain class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>长期记忆</span>
            </button>

            <button
              type="button"
              role="tab"
              data-testid="profile-tab-usage"
              :aria-selected="activeTab === 'usage'"
              class="inline-flex min-h-8.5 shrink-0 items-center gap-2 whitespace-nowrap rounded-xl px-2.5 py-1.5 text-left text-xs font-medium transition"
              :class="activeTab === 'usage' ? 'shadow-2xs wa-surface' : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'"
              :style="activeTab === 'usage' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
              @click="
                usageInitialView = 'daily';
                activeTab = 'usage';
              "
            >
              <BarChart3 class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>用量统计</span>
            </button>

            <!-- Group 3: Platform Management (Admin Role Guarded) -->
            <template v-if="isAdmin">
              <p
                class="hidden px-2.5 pt-3 pb-1 text-[10.5px] font-semibold uppercase tracking-wider md:block"
                style="color: var(--wa-text-muted)"
              >
                平台管理
              </p>
              <button
                type="button"
                role="tab"
                data-testid="profile-tab-skills"
                :aria-selected="activeTab === 'skills'"
                class="inline-flex min-h-8.5 shrink-0 items-center gap-2 whitespace-nowrap rounded-xl px-2.5 py-1.5 text-left text-xs font-medium transition"
                :class="activeTab === 'skills' ? 'shadow-2xs wa-surface' : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'"
                :style="activeTab === 'skills' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
                @click="activeTab = 'skills'"
              >
                <Sparkles class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                <span>技能仓库</span>
              </button>

              <button
                type="button"
                role="tab"
                data-testid="profile-tab-users"
                :aria-selected="activeTab === 'users'"
                class="inline-flex min-h-8.5 shrink-0 items-center gap-2 whitespace-nowrap rounded-xl px-2.5 py-1.5 text-left text-xs font-medium transition"
                :class="activeTab === 'users' ? 'shadow-2xs wa-surface' : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'"
                :style="activeTab === 'users' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
                @click="activeTab = 'users'"
              >
                <Users class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                <span>用户管理</span>
              </button>
            </template>
          </nav>
        </aside>

        <!-- Right Fixed-Frame Content Area -->
        <div class="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden">
          <header
            class="flex shrink-0 items-center justify-between gap-3 border-b px-3.5 py-3 sm:px-5 sm:py-3.5"
            style="border-color: var(--wa-border)"
          >
            <div class="min-w-0">
              <h3 class="truncate text-sm font-semibold" style="color: var(--wa-text-primary)">
                {{ currentMeta.title }}
              </h3>
              <p
                v-if="currentMeta.subtitle"
                class="mt-0.5 line-clamp-2 text-[11.5px] sm:truncate"
                style="color: var(--wa-text-muted)"
              >
                {{ currentMeta.subtitle }}
              </p>
            </div>
            <button
              type="button"
              aria-label="关闭个人主页"
              class="hidden min-h-8 min-w-8 shrink-0 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06] md:inline-flex"
              style="color: var(--wa-text-muted)"
              @click="emit('close')"
            >
              <X class="h-4 w-4" aria-hidden="true" />
            </button>
          </header>

        <!-- Tab 1: Basic Profile & Quota Card -->
        <div v-if="activeTab === 'profile'" class="flex-1 space-y-5 overflow-y-auto px-3.5 py-4 sm:px-5 sm:py-5">
          <div class="flex items-center gap-4">
            <button
              type="button"
              class="group relative flex h-16 w-16 shrink-0 cursor-pointer items-center justify-center overflow-hidden rounded-full bg-gradient-to-br from-[#183153] to-[#0D6E76] text-lg font-bold text-white ring-1 ring-black/5"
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
              <p
                data-testid="profile-display-name"
                class="truncate text-base font-semibold"
                style="color: var(--wa-text-primary)"
              >
                {{ displayName }}
              </p>
              <div
                v-if="authStore.user?.email"
                data-testid="profile-email-badge"
                class="mt-1 inline-flex max-w-full items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] wa-subtle"
                style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
              >
                <Mail class="h-3 w-3 shrink-0" aria-hidden="true" />
                <span class="truncate">{{ authStore.user.email }}</span>
                <CheckCircle2
                  v-if="authStore.user.emailVerified"
                  class="h-3 w-3 shrink-0 text-emerald-500"
                  aria-label="邮箱已验证"
                />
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

          <!-- Nickname -->
          <div class="space-y-1.5">
            <label for="profile-nickname" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
              昵称
            </label>
            <div class="flex items-center gap-2">
              <input
                id="profile-nickname"
                v-model="nickname"
                type="text"
                maxlength="64"
                autocomplete="nickname"
                data-testid="profile-nickname-input"
                placeholder="请输入昵称"
                class="min-h-9 min-w-0 flex-1 rounded-lg border px-3 py-1.5 text-sm outline-none transition focus:border-[#0D6E76]"
                style="border-color: var(--wa-border); color: var(--wa-text-primary); background-color: transparent"
                @keyup.enter="handleSaveNickname"
              />
              <button
                type="button"
                data-testid="profile-save-btn"
                class="inline-flex min-h-9 items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition disabled:cursor-not-allowed disabled:opacity-50"
                style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
                :disabled="!nicknameChanged || saving || uploading"
                @click="handleSaveNickname"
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

          <!-- Account Quota Balance Card (DeepSeek Harness style) -->
          <AccountQuotaCard
            :quota="modelStore.quota"
            :loading="modelStore.loadingQuota"
            @refresh="modelStore.loadQuota(true)"
            @open-ledger="handleOpenLedgerFromQuota"
          />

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

        <!-- Tab 2: Account Security (Email Bind/Rebind, Password Set/Change, GitHub OAuth) -->
        <div
          v-else-if="activeTab === 'security'"
          data-testid="profile-security-panel"
          class="flex-1 space-y-4 overflow-y-auto px-3.5 py-3.5 sm:px-5 sm:py-4"
        >
          <!-- Section 1: Email Bind / Rebind -->
          <section
            data-testid="security-email-section"
            class="space-y-3 rounded-xl border p-4 wa-subtle"
            style="border-color: var(--wa-border)"
          >
            <div class="flex items-center justify-between gap-2">
              <div class="flex items-center gap-2">
                <Mail class="h-4 w-4 text-[#0D6E76]" aria-hidden="true" />
                <h3 class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                  邮箱绑定与换绑
                </h3>
              </div>
              <span
                v-if="authStore.user?.email && authStore.user?.emailVerified"
                data-testid="security-email-status"
                class="inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[11px] font-medium"
                style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
              >
                <CheckCircle2 class="h-3 w-3" aria-hidden="true" />
                <span>已验证</span>
              </span>
              <span
                v-else
                data-testid="security-email-status"
                class="rounded-full border px-2 py-0.5 text-[11px]"
                style="border-color: var(--wa-border); color: var(--wa-text-muted)"
              >
                {{ authStore.user?.email ? '待验证' : '未绑定' }}
              </span>
            </div>

            <p class="text-xs" style="color: var(--wa-text-secondary)">
              当前邮箱：
              <span class="font-medium" style="color: var(--wa-text-primary)">
                {{ authStore.user?.email || '尚未绑定邮箱' }}
              </span>
            </p>

            <div class="space-y-2">
              <label for="security-email-input" class="visually-hidden">新邮箱地址</label>
              <input
                id="security-email-input"
                v-model="bindEmailInput"
                data-testid="security-email-input"
                type="email"
                autocomplete="email"
                :placeholder="authStore.user?.email ? '输入新邮箱地址以换绑' : '输入要绑定的邮箱地址'"
                class="min-h-9 w-full rounded-lg border px-3 py-1.5 text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
                style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              />

              <div class="flex flex-wrap items-center gap-2">
                <label for="security-email-code-input" class="visually-hidden">邮箱验证码</label>
                <input
                  id="security-email-code-input"
                  v-model="bindEmailCode"
                  data-testid="security-email-code-input"
                  type="text"
                  inputmode="numeric"
                  maxlength="6"
                  placeholder="6 位验证码"
                  class="min-h-9 min-w-[120px] flex-1 rounded-lg border px-3 py-1.5 text-xs tracking-widest outline-none transition focus:border-[#0D6E76] wa-surface"
                  style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                />
                <button
                  type="button"
                  data-testid="security-send-email-code-btn"
                  :disabled="sendingBindCode || emailCountdown.isCountingDown.value"
                  class="inline-flex min-h-9 shrink-0 items-center justify-center gap-1 rounded-lg border px-3 py-1.5 text-xs font-medium transition hover:border-[#0D6E76] disabled:cursor-not-allowed disabled:opacity-55 wa-surface"
                  style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                  @click="handleSendBindEmailCode"
                >
                  <Loader2 v-if="sendingBindCode" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                  <span>
                    {{
                      emailCountdown.isCountingDown.value
                        ? `${emailCountdown.remainingSeconds.value}s 后重发`
                        : '获取验证码'
                    }}
                  </span>
                </button>
                <button
                  type="button"
                  data-testid="security-bind-email-btn"
                  :disabled="bindingEmail"
                  class="inline-flex min-h-9 shrink-0 items-center justify-center gap-1 rounded-lg px-3 py-1.5 text-xs font-semibold transition disabled:cursor-not-allowed disabled:opacity-55"
                  style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
                  @click="handleBindEmail"
                >
                  <Loader2 v-if="bindingEmail" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                  <span>{{ authStore.user?.email ? '确认换绑' : '绑定邮箱' }}</span>
                </button>
              </div>
            </div>

            <p v-if="emailSecurityError" class="rounded-lg bg-red-500/10 px-3 py-1.5 text-xs text-red-500" role="alert">
              {{ emailSecurityError }}
            </p>
            <p
              v-if="emailSecuritySuccess"
              class="rounded-lg bg-emerald-500/10 px-3 py-1.5 text-xs"
              style="color: var(--wa-emerald-text)"
              role="status"
            >
              {{ emailSecuritySuccess }}
            </p>
          </section>

          <!-- Section 2: Password Management -->
          <section
            data-testid="security-password-section"
            class="space-y-3 rounded-xl border p-4 wa-subtle"
            style="border-color: var(--wa-border)"
          >
            <div class="flex items-center justify-between gap-2">
              <div class="flex items-center gap-2">
                <KeyRound class="h-4 w-4 text-[#183153] dark:text-[#63B3ED]" aria-hidden="true" />
                <h3 class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                  {{ hasPassword ? '修改密码' : '设置初始密码' }}
                </h3>
              </div>
              <button
                type="button"
                class="inline-flex items-center gap-1 text-[11px] transition hover:opacity-80"
                style="color: var(--wa-text-muted)"
                @click="showPasswords = !showPasswords"
              >
                <EyeOff v-if="showPasswords" class="h-3.5 w-3.5" aria-hidden="true" />
                <Eye v-else class="h-3.5 w-3.5" aria-hidden="true" />
                <span>{{ showPasswords ? '隐藏' : '显示' }}</span>
              </button>
            </div>

            <p v-if="!hasPassword" class="text-[11.5px]" style="color: var(--wa-text-muted)">
              当前账号尚未设置密码，设置后可配合已绑定邮箱使用密码登录。
            </p>

            <div class="space-y-2">
              <div v-if="hasPassword">
                <label for="security-old-password" class="visually-hidden">当前密码</label>
                <input
                  id="security-old-password"
                  v-model="oldPassword"
                  data-testid="security-old-password-input"
                  :type="showPasswords ? 'text' : 'password'"
                  autocomplete="current-password"
                  placeholder="请输入当前密码"
                  class="min-h-9 w-full rounded-lg border px-3 py-1.5 text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
                  style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                />
              </div>

              <div class="grid gap-2 sm:grid-cols-2">
                <div>
                  <label for="security-new-password" class="visually-hidden">新密码</label>
                  <input
                    id="security-new-password"
                    v-model="newPassword"
                    data-testid="security-new-password-input"
                    :type="showPasswords ? 'text' : 'password'"
                    autocomplete="new-password"
                    placeholder="新密码（至少 6 位）"
                    class="min-h-9 w-full rounded-lg border px-3 py-1.5 text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
                    style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                  />
                </div>
                <div>
                  <label for="security-confirm-password" class="visually-hidden">确认新密码</label>
                  <input
                    id="security-confirm-password"
                    v-model="confirmNewPassword"
                    data-testid="security-confirm-password-input"
                    :type="showPasswords ? 'text' : 'password'"
                    autocomplete="new-password"
                    placeholder="再次输入新密码"
                    class="min-h-9 w-full rounded-lg border px-3 py-1.5 text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
                    style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                  />
                </div>
              </div>

              <div class="flex justify-end">
                <button
                  type="button"
                  data-testid="security-password-submit-btn"
                  :disabled="savingPassword"
                  class="inline-flex min-h-8.5 items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-semibold transition disabled:cursor-not-allowed disabled:opacity-55"
                  style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
                  @click="handleSavePassword"
                >
                  <Loader2 v-if="savingPassword" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                  <span>{{ hasPassword ? '更新密码' : '设置密码' }}</span>
                </button>
              </div>
            </div>

            <p v-if="passwordError" class="rounded-lg bg-red-500/10 px-3 py-1.5 text-xs text-red-500" role="alert">
              {{ passwordError }}
            </p>
            <p
              v-if="passwordSuccess"
              class="rounded-lg bg-emerald-500/10 px-3 py-1.5 text-xs"
              style="color: var(--wa-emerald-text)"
              role="status"
            >
              {{ passwordSuccess }}
            </p>
          </section>

          <!-- Section 3: Third-Party OAuth Accounts (GitHub / QQ) -->
          <section
            data-testid="security-oauth-section"
            class="space-y-3 rounded-xl border p-4 wa-subtle"
            style="border-color: var(--wa-border)"
          >
            <div class="flex items-center gap-2">
              <Link2 class="h-4 w-4 text-[#0D6E76]" aria-hidden="true" />
              <h3 class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                第三方账号绑定
              </h3>
            </div>

            <div class="space-y-2.5">
              <div
                v-for="item in OAUTH_PROVIDERS"
                :key="item.key"
                :data-testid="`security-oauth-row-${item.key}`"
                class="space-y-2.5 rounded-xl border p-3 wa-surface"
                style="border-color: var(--wa-border)"
              >
                <div class="flex items-center justify-between gap-2">
                  <div class="flex items-center gap-2">
                    <GitHubIcon v-if="item.key === 'github'" class="h-4 w-4" />
                    <QqIcon v-else class="h-4 w-4 text-[#12B7F5]" />
                    <span class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                      {{ item.label }}
                    </span>
                  </div>
                  <span
                    v-if="findOAuthBinding(item.code)"
                    class="inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[11px] font-medium"
                    style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
                  >
                    <CheckCircle2 class="h-3 w-3" aria-hidden="true" />
                    <span>已绑定</span>
                  </span>
                  <span
                    v-else
                    class="rounded-full border px-2 py-0.5 text-[11px]"
                    style="border-color: var(--wa-border); color: var(--wa-text-muted)"
                  >
                    未绑定
                  </span>
                </div>

                <div class="flex flex-wrap items-center justify-between gap-3">
                  <div
                    v-if="findOAuthBinding(item.code)"
                    class="flex min-w-0 items-center gap-2.5"
                  >
                    <img
                      v-if="findOAuthBinding(item.code)?.providerAvatar"
                      :src="findOAuthBinding(item.code)?.providerAvatar ?? undefined"
                      :alt="`${item.label} 头像`"
                      class="h-8 w-8 shrink-0 rounded-full border object-cover"
                      style="border-color: var(--wa-border)"
                    />
                    <div class="min-w-0">
                      <p class="truncate text-xs font-semibold" style="color: var(--wa-text-primary)">
                        {{
                          findOAuthBinding(item.code)?.providerNickname ||
                          findOAuthBinding(item.code)?.providerUsername ||
                          `${item.label} 用户`
                        }}
                      </p>
                      <p
                        v-if="findOAuthBinding(item.code)?.providerUsername"
                        class="truncate text-[11px]"
                        style="color: var(--wa-text-muted)"
                      >
                        @{{ findOAuthBinding(item.code)?.providerUsername }}
                      </p>
                    </div>
                  </div>
                  <p v-else class="text-xs" style="color: var(--wa-text-secondary)">
                    {{ item.description }}
                  </p>

                  <div class="flex shrink-0 items-center gap-2">
                    <template v-if="findOAuthBinding(item.code)">
                      <template v-if="unbindConfirmProvider !== item.key">
                        <button
                          type="button"
                          :data-testid="`security-${item.key}-unbind-btn`"
                          :disabled="oauthBusy"
                          class="inline-flex min-h-8 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:border-red-500/40 hover:text-red-500 disabled:opacity-55 wa-surface"
                          style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                          @click="unbindConfirmProvider = item.key; oauthError = null; oauthSuccess = null"
                        >
                          <Unlink class="h-3.5 w-3.5" aria-hidden="true" />
                          <span>解绑</span>
                        </button>
                      </template>
                      <template v-else>
                        <button
                          type="button"
                          :data-testid="`security-${item.key}-unbind-confirm-btn`"
                          :disabled="oauthBusy"
                          class="inline-flex min-h-8 items-center gap-1 rounded-lg bg-red-600 px-2.5 py-1 text-xs font-semibold text-white transition hover:bg-red-700 disabled:opacity-55"
                          @click="handleConfirmUnbindOAuth(item.key, item.label)"
                        >
                          <Loader2
                            v-if="oauthBusyProvider === item.key"
                            class="h-3.5 w-3.5 animate-spin"
                            aria-hidden="true"
                          />
                          <span>确认解绑</span>
                        </button>
                        <button
                          type="button"
                          :data-testid="`security-${item.key}-unbind-cancel-btn`"
                          :disabled="oauthBusy"
                          class="inline-flex min-h-8 items-center rounded-lg border px-2.5 py-1 text-xs transition wa-surface"
                          style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                          @click="unbindConfirmProvider = null"
                        >
                          <span>取消</span>
                        </button>
                      </template>
                    </template>
                    <button
                      v-else
                      type="button"
                      :data-testid="`security-${item.key}-bind-btn`"
                      :disabled="oauthBusy"
                      class="inline-flex min-h-8 items-center gap-1.5 rounded-lg border px-3 py-1 text-xs font-medium transition hover:border-[#0D6E76] disabled:opacity-55 wa-surface"
                      style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                      @click="handleBindOAuth(item.key, item.label)"
                    >
                      <Loader2
                        v-if="oauthBusyProvider === item.key"
                        class="h-3.5 w-3.5 animate-spin"
                        aria-hidden="true"
                      />
                      <Link2 v-else class="h-3.5 w-3.5" aria-hidden="true" />
                      <span>绑定 {{ item.label }}</span>
                    </button>
                  </div>
                </div>
              </div>
            </div>

            <p
              v-if="oauthError"
              data-testid="security-oauth-error"
              class="rounded-lg bg-red-500/10 px-3 py-1.5 text-xs text-red-500"
              role="alert"
            >
              {{ oauthError }}
            </p>
            <p
              v-if="oauthSuccess"
              data-testid="security-oauth-success"
              class="rounded-lg bg-emerald-500/10 px-3 py-1.5 text-xs"
              style="color: var(--wa-emerald-text)"
              role="status"
            >
              {{ oauthSuccess }}
            </p>
          </section>

          <!-- Section 4: IM Bot Channel Bindings (Feishu / QQ Reverse /bind Code) -->
          <section
            data-testid="security-channel-section"
            class="space-y-3 rounded-xl border p-4 wa-subtle"
            style="border-color: var(--wa-border)"
          >
            <div class="flex items-center justify-between gap-2">
              <div class="flex items-center gap-2">
                <Bot class="h-4 w-4 text-[#0D6E76]" aria-hidden="true" />
                <h3 class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                  IM 机器人绑定（飞书 / QQ）
                </h3>
              </div>
              <button
                type="button"
                data-testid="generate-channel-bind-code-btn"
                :disabled="generatingBindCode"
                class="inline-flex min-h-8 shrink-0 items-center gap-1.5 rounded-lg px-3 py-1 text-xs font-semibold transition disabled:cursor-not-allowed disabled:opacity-55"
                style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
                @click="handleGenerateChannelBindCode"
              >
                <Loader2 v-if="generatingBindCode" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                <RefreshCw v-else-if="channelBindCode" class="h-3.5 w-3.5" aria-hidden="true" />
                <span>{{ channelBindCode ? '重新生成绑定码' : '生成 8 位绑定码' }}</span>
              </button>
            </div>

            <p class="text-[11.5px] leading-relaxed" style="color: var(--wa-text-secondary)">
              在飞书或 QQ 私聊/群聊发送该指令即可绑定或无缝换绑，无需重复注册；IM 私聊会话将自动同步至本工作台侧栏。
            </p>

            <!-- Active Reverse Bind Code Display Card -->
            <div
              v-if="channelBindCode"
              data-testid="channel-bind-code-box"
              class="space-y-2 rounded-xl border p-3 wa-surface"
              style="border-color: var(--wa-border)"
            >
              <div class="flex flex-wrap items-center justify-between gap-2">
                <code
                  data-testid="channel-bind-command-text"
                  class="select-all rounded-lg px-2.5 py-1 font-mono text-sm font-bold tracking-wider wa-subtle"
                  style="color: var(--wa-text-primary)"
                >
                  {{ channelBindCode.commandHint }}
                </code>

                <div class="flex items-center gap-2">
                  <span
                    data-testid="channel-bind-code-countdown"
                    class="rounded-full px-2 py-0.5 font-mono text-[11px] font-medium"
                    :class="
                      bindCodeCountdown.isCountingDown.value
                        ? 'bg-emerald-500/12 text-emerald-700 dark:text-emerald-300'
                        : 'bg-amber-500/12 text-amber-700 dark:text-amber-300'
                    "
                  >
                    {{
                      bindCodeCountdown.isCountingDown.value
                        ? `有效 ${formatCountdownClock(bindCodeCountdown.remainingSeconds.value)}`
                        : '已过期，请重新生成'
                    }}
                  </span>

                  <button
                    type="button"
                    data-testid="copy-channel-bind-code-btn"
                    class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:border-[#0D6E76] wa-surface"
                    style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                    @click="handleCopyChannelBindCode"
                  >
                    <Check
                      v-if="bindCodeCopyState === 'copied'"
                      class="h-3.5 w-3.5 text-emerald-500"
                      aria-hidden="true"
                    />
                    <Copy v-else class="h-3.5 w-3.5" aria-hidden="true" />
                    <span>{{ bindCodeCopyState === 'copied' ? '已复制' : '一键复制' }}</span>
                  </button>
                </div>
              </div>
              <span class="visually-hidden" role="status">{{ bindCodeCopyAnnouncement }}</span>
            </div>

            <!-- Bound IM Channel Identities -->
            <div class="space-y-2" data-testid="channel-bindings-list">
              <div
                v-if="channelBindingsLoading"
                class="flex items-center justify-center gap-2 py-4 text-xs"
                style="color: var(--wa-text-muted)"
              >
                <Loader2 class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                <span>正在加载已绑定 IM 渠道…</span>
              </div>

              <p
                v-else-if="channelBindings.length === 0"
                class="rounded-xl border border-dashed px-3 py-3.5 text-center text-xs"
                style="border-color: var(--wa-border); color: var(--wa-text-muted)"
              >
                暂未绑定飞书或 QQ 机器人，点击右上角生成 8 位绑定码即可接入。
              </p>

              <div
                v-for="binding in channelBindings"
                v-else
                :key="binding.id"
                :data-testid="`channel-binding-row-${binding.id}`"
                class="flex flex-wrap items-center justify-between gap-2.5 rounded-xl border p-3 wa-surface"
                style="border-color: var(--wa-border)"
              >
                <div class="min-w-0 flex-1 space-y-1">
                  <div class="flex flex-wrap items-center gap-1.5">
                    <span
                      class="inline-flex shrink-0 items-center rounded-full px-2 py-0.5 text-[11px] font-medium"
                      :class="channelScopeBadgeClass(binding)"
                    >
                      {{ formatChannelScopeLabel(binding) }}
                    </span>
                    <span
                      class="truncate text-xs font-semibold"
                      style="color: var(--wa-text-primary)"
                    >
                      {{
                        binding.externalNickname ||
                        binding.externalUserId ||
                        formatChannelScopeLabel(binding)
                      }}
                    </span>
                  </div>
                  <p
                    v-if="binding.createdAt"
                    class="text-[11px]"
                    style="color: var(--wa-text-muted)"
                  >
                    绑定于 {{ formatUpdatedAt(binding.createdAt) }}
                  </p>
                </div>

                <div class="flex shrink-0 items-center gap-1.5">
                  <template v-if="channelUnbindConfirmId !== binding.id">
                    <button
                      type="button"
                      :data-testid="`channel-unbind-btn-${binding.id}`"
                      :disabled="channelUnbindingId !== null"
                      class="inline-flex min-h-8 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:border-red-500/40 hover:text-red-500 disabled:opacity-55 wa-surface"
                      style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                      @click="
                        channelUnbindConfirmId = binding.id;
                        channelError = null;
                        channelSuccess = null;
                      "
                    >
                      <Unlink class="h-3.5 w-3.5" aria-hidden="true" />
                      <span>解绑</span>
                    </button>
                  </template>
                  <template v-else>
                    <button
                      type="button"
                      :data-testid="`channel-unbind-confirm-btn-${binding.id}`"
                      :disabled="channelUnbindingId !== null"
                      class="inline-flex min-h-8 items-center gap-1 rounded-lg bg-red-600 px-2.5 py-1 text-xs font-semibold text-white transition hover:bg-red-700 disabled:opacity-55"
                      @click="handleConfirmUnbindChannel(binding)"
                    >
                      <Loader2
                        v-if="channelUnbindingId === binding.id"
                        class="h-3.5 w-3.5 animate-spin"
                        aria-hidden="true"
                      />
                      <span>确认解绑</span>
                    </button>
                    <button
                      type="button"
                      :data-testid="`channel-unbind-cancel-btn-${binding.id}`"
                      :disabled="channelUnbindingId !== null"
                      class="inline-flex min-h-8 items-center rounded-lg border px-2.5 py-1 text-xs transition wa-surface"
                      style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                      @click="channelUnbindConfirmId = null"
                    >
                      <span>取消</span>
                    </button>
                  </template>
                </div>
              </div>
            </div>

            <p
              v-if="channelError"
              data-testid="security-channel-error"
              class="rounded-lg bg-red-500/10 px-3 py-1.5 text-xs text-red-500"
              role="alert"
            >
              {{ channelError }}
            </p>
            <p
              v-if="channelSuccess"
              data-testid="security-channel-success"
              class="rounded-lg bg-emerald-500/10 px-3 py-1.5 text-xs"
              style="color: var(--wa-emerald-text)"
              role="status"
            >
              {{ channelSuccess }}
            </p>
          </section>
        </div>

        <!-- Tab 3: Custom Model Providers (BYOK) -->
        <div v-else-if="activeTab === 'models'" class="flex-1 overflow-y-auto px-3.5 py-3.5 sm:px-5 sm:py-4">
          <ModelProviderPanel :active="open && activeTab === 'models'" />
        </div>

        <!-- Tab 4: User-Level Long-Term Memory (MEMORY.md + Daily Archive) -->
        <div v-else-if="activeTab === 'memory'" class="flex min-h-0 flex-1 flex-col space-y-4 overflow-y-auto px-3.5 py-3.5 sm:px-5 sm:py-4">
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
              在「对话 / 构建应用 / PPT 生成」全模式共享。可手动增删个人偏好、技术栈或常用背景信息。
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
                    <span>保存</span>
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

        <!-- Tab 5: Daily Usage Statistics & Quota Ledger -->
        <div v-else-if="activeTab === 'usage'" class="flex-1 overflow-y-auto px-3.5 py-3.5 sm:px-5 sm:py-4">
          <UserUsagePanel
            :active="open && activeTab === 'usage'"
            :initial-view="usageInitialView"
          />
        </div>

        <!-- Tab 6: Unified Skill Repository Panel (Admin Only) -->
        <SkillManagerPanel
          v-else-if="activeTab === 'skills' && isAdmin"
          :active="open && activeTab === 'skills'"
        />

        <!-- Tab 7: Generic User Management Panel (Admin Only) -->
        <div v-else-if="activeTab === 'users' && isAdmin" class="flex-1 overflow-y-auto px-3.5 py-3.5 sm:px-5 sm:py-4">
          <UserManagementPanel :active="open && activeTab === 'users'" />
        </div>
        </div>
      </div>
    </div>
  </Teleport>
</template>
