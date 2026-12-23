<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import {
  AlertCircle,
  ArrowUp,
  Atom,
  ChevronRight,
  Compass,
  Crosshair,
  FileText,
  Globe,
  Layers,
  Loader2,
  Paperclip,
  Presentation,
  Sparkles,
  Square,
  X,
} from 'lucide-vue-next';
import { useRouter } from 'vue-router';
import { uploadArtifactAttachment } from '@/api/ppt';
import { listAvailableSkills } from '@/api/skill';
import type { ProfileTab } from '@/components/ProfileDialog.vue';
import { useAuthStore } from '@/stores/auth';
import { type DraftMode, useConversationStore } from '@/stores/conversation';
import { usePptStore } from '@/stores/ppt';
import { useSelectionStore } from '@/stores/selection';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import type { UploadedAttachment } from '@/types/ppt';
import type { SkillSummary } from '@/types/skill';
import {
  formatSelectionBadgeLocation,
  getSelectionKey,
  type VisualSelectionTarget,
} from '@/types/selection';
import ModelSelectorPopover from './ModelSelectorPopover.vue';
import SessionStatsDock from './SessionStatsDock.vue';

const emit = defineEmits<{
  (e: 'open-settings', tab: ProfileTab): void;
}>();

const router = useRouter();
const authStore = useAuthStore();
const conversationStore = useConversationStore();
const turnStore = useTurnStore();
const selectionStore = useSelectionStore();
const siteStore = useSiteStore();
const pptStore = usePptStore();

const isAdmin = computed(() =>
  (authStore.user?.roles ?? []).some((r) => r.toUpperCase() === 'ADMIN'),
);

const skillsTriggerRef = ref<HTMLButtonElement | null>(null);
const skillsPopoverRef = ref<HTMLElement | null>(null);
const skillsPopoverOpen = ref(false);
const skillsFallbackStyle = ref<Record<string, string>>({});
let skillsHoverCloseTimer: ReturnType<typeof setTimeout> | null = null;

const supportsNativePopover =
  typeof HTMLElement !== 'undefined' &&
  typeof HTMLElement.prototype.showPopover === 'function';

function supportsAnchorPositioning(): boolean {
  return (
    typeof CSS !== 'undefined' &&
    typeof CSS.supports === 'function' &&
    CSS.supports('position-area', 'block-start')
  );
}

function computeSkillsFallbackCoords(): Record<string, string> {
  const trigger = skillsTriggerRef.value;
  if (!trigger || typeof window === 'undefined') return {};
  const rect = trigger.getBoundingClientRect();
  const widthPx = 320;
  const margin = 12;
  const left = Math.min(
    Math.max(margin, rect.left),
    Math.max(margin, window.innerWidth - widthPx - margin),
  );
  const bottom = Math.max(margin, window.innerHeight - rect.top + 8);
  return { left: `${Math.round(left)}px`, bottom: `${Math.round(bottom)}px` };
}

function cancelSkillsHoverClose(): void {
  if (skillsHoverCloseTimer !== null) {
    clearTimeout(skillsHoverCloseTimer);
    skillsHoverCloseTimer = null;
  }
}

function openSkillsPopover(): void {
  cancelSkillsHoverClose();
  if (skillsPopoverOpen.value) return;
  const el = skillsPopoverRef.value;
  skillsFallbackStyle.value = supportsAnchorPositioning() ? {} : computeSkillsFallbackCoords();
  if (supportsNativePopover && el && typeof el.showPopover === 'function') {
    try {
      if (!el.matches(':popover-open')) el.showPopover();
      skillsPopoverOpen.value = true;
      return;
    } catch {
      // fallback
    }
  }
  skillsPopoverOpen.value = true;
}

function closeSkillsPopover(): void {
  cancelSkillsHoverClose();
  const el = skillsPopoverRef.value;
  if (supportsNativePopover && el && typeof el.hidePopover === 'function') {
    try {
      if (el.matches(':popover-open')) el.hidePopover();
    } catch {
      // ignore
    }
  }
  skillsPopoverOpen.value = false;
}

function scheduleSkillsHoverClose(): void {
  cancelSkillsHoverClose();
  skillsHoverCloseTimer = setTimeout(() => {
    closeSkillsPopover();
  }, 150);
}

function toggleSkillsPopover(): void {
  if (skillsPopoverOpen.value) {
    closeSkillsPopover();
  } else {
    openSkillsPopover();
  }
}

function handleSkillsPopoverToggle(event: Event): void {
  const evt = event as ToggleEvent;
  skillsPopoverOpen.value = evt.newState === 'open';
}

function handleOpenSkillsSettings(): void {
  if (skillsPopoverOpen.value) closeSkillsPopover();
  emit('open-settings', 'skills');
}

function handleDocClickSkills(event: MouseEvent): void {
  if (supportsNativePopover || !skillsPopoverOpen.value) return;
  const target = event.target as Node | null;
  if (
    target &&
    !skillsTriggerRef.value?.contains(target) &&
    !skillsPopoverRef.value?.contains(target)
  ) {
    skillsPopoverOpen.value = false;
  }
}

onMounted(() => {
  if (typeof document !== 'undefined') {
    document.addEventListener('click', handleDocClickSkills);
  }
  void ensureSkillsLoaded();
});

onBeforeUnmount(() => {
  cancelSkillsHoverClose();
  if (typeof document !== 'undefined') {
    document.removeEventListener('click', handleDocClickSkills);
  }
});

const textareaRef = ref<HTMLTextAreaElement | null>(null);
const inputText = ref('');
const caretPos = ref(0);
const slashDismissedStart = ref<number | null>(null);
const slashActiveIndex = ref(0);
const isComposing = ref(false);
const lastCompositionEndAt = ref<number | null>(null);
const isSubmitting = ref(false);

const fileInputRef = ref<HTMLInputElement | null>(null);
const uploadedAttachments = ref<UploadedAttachment[]>([]);
const uploadingFiles = ref(false);
const uploadError = ref<string | null>(null);
const availableSkills = ref<SkillSummary[]>([]);
const skillsLoaded = ref(false);
let skillsLoadingPromise: Promise<void> | null = null;

async function ensureSkillsLoaded(): Promise<void> {
  if (skillsLoaded.value) return;
  if (skillsLoadingPromise) return skillsLoadingPromise;
  skillsLoadingPromise = (async () => {
    try {
      const list = await listAvailableSkills();
      availableSkills.value = Array.isArray(list) ? list : [];
      skillsLoaded.value = true;
    } catch {
      // 静默忽略，不影响输入体验
    } finally {
      skillsLoadingPromise = null;
    }
  })();
  return skillsLoadingPromise;
}

watch(
  () => conversationStore.activeConversationId,
  () => {
    uploadedAttachments.value = [];
    uploadError.value = null;
    slashDismissedStart.value = null;
  },
);

watch(
  () => conversationStore.currentMode,
  (mode) => {
    if (mode === 'task') {
      void ensureSkillsLoaded();
    }
  },
  { immediate: true },
);

const slashMatch = computed(() => {
  const pos = Math.min(Math.max(0, caretPos.value), inputText.value.length);
  const before = inputText.value.slice(0, pos);
  const match = /(?:^|\s)(\/([^\s/]*))$/.exec(before);
  if (!match) return null;
  const token = match[1];
  const query = (match[2] ?? '').toLowerCase();
  const start = pos - token.length;
  if (slashDismissedStart.value === start) return null;
  return { start, end: pos, query };
});

const filteredSlashSkills = computed(() => {
  if (!slashMatch.value) return [];
  const q = slashMatch.value.query;
  if (!q) return availableSkills.value;
  return availableSkills.value.filter(
    (s) =>
      s.name.toLowerCase().includes(q) ||
      (s.description ?? '').toLowerCase().includes(q),
  );
});

const slashMenuOpen = computed(
  () =>
    slashMatch.value !== null &&
    filteredSlashSkills.value.length > 0 &&
    !turnStore.isRunning,
);

watch(
  () => [slashMatch.value?.start, slashMatch.value?.query, filteredSlashSkills.value.length],
  () => {
    slashActiveIndex.value = 0;
  },
);

watch(inputText, (val) => {
  if (caretPos.value > val.length) {
    caretPos.value = val.length;
  }
  if (slashDismissedStart.value !== null && val.length <= slashDismissedStart.value) {
    slashDismissedStart.value = null;
  }
  if (val.includes('/')) {
    void ensureSkillsLoaded();
  }
});

function syncTextareaCaret(event?: Event): void {
  const el = (event?.target as HTMLTextAreaElement | null) ?? textareaRef.value;
  if (el && typeof el.selectionStart === 'number') {
    caretPos.value =
      event?.type === 'input' && el.selectionStart === 0 && inputText.value.length > 0
        ? inputText.value.length
        : el.selectionStart;
    return;
  }
  caretPos.value = inputText.value.length;
}

function selectSlashSkill(skill: SkillSummary): void {
  const match = slashMatch.value;
  if (!match) return;
  const inserted = `/${skill.name} `;
  const before = inputText.value.slice(0, match.start);
  const after = inputText.value.slice(match.end);
  inputText.value = `${before}${inserted}${after}`;
  const nextCaret = match.start + inserted.length;
  caretPos.value = nextCaret;
  slashDismissedStart.value = null;

  // 新建草稿中通过 `/` 选用技能时自动切入 Task 工作模式以确保技能挂载
  if (!conversationStore.activeConversation && conversationStore.selectedDraftMode !== 'task') {
    conversationStore.selectedDraftMode = 'task';
  }

  void nextTick(() => {
    const el = textareaRef.value;
    if (el) {
      el.focus();
      try {
        el.setSelectionRange(nextCaret, nextCaret);
      } catch {
        // ignore
      }
    }
  });
}

const canSend = computed(
  () =>
    (inputText.value.trim().length > 0 || uploadedAttachments.value.length > 0) &&
    !isSubmitting.value &&
    !uploadingFiles.value &&
    !turnStore.isRunning &&
    !conversationStore.forking,
);

const isDraftTask = computed(
  () =>
    !conversationStore.activeConversation &&
    conversationStore.selectedDraftMode === 'task',
);

const isDraftPpt = computed(
  () =>
    !conversationStore.activeConversation &&
    conversationStore.selectedDraftMode === 'ppt',
);

const MODE_COMPOSER_CONFIG: Record<
  DraftMode,
  { accept: string; uploadTitle: string; placeholder: string; emptySubmitText: string }
> = {
  chat: {
    accept: '.png,.jpg,.jpeg,.webp,.gif',
    uploadTitle: '上传图片提问（支持 PNG / JPG / WEBP / GIF，上限 10MB）',
    placeholder: '给 Epsilon 发送消息…',
    emptySubmitText: '请帮我查看并分析这张图片',
  },
  task: {
    accept: '.csv,.xlsx,.xls,.json,.pdf,.docx,.doc,.txt,.md,.markdown,.zip,.png,.jpg,.jpeg,.webp,.gif',
    uploadTitle: '上传文件或图片到沙箱（支持 CSV/XLSX/PDF/DOCX/JSON/MD/TXT/ZIP/图片，上限 20MB）',
    placeholder: '描述你想完成的任务（构建网页应用、数据分析图表、PDF/Word 报告或脚本处理），支持上传文件…',
    emptySubmitText: '请帮我分析处理刚上传的文件',
  },
  ppt: {
    accept: '.pdf,.docx,.md,.markdown,.txt',
    uploadTitle: '上传参考文档（支持 PDF / DOCX / MD / TXT）',
    placeholder: '输入演示主题或上传参考文档（PDF/DOCX/MD/TXT），先共创大纲再逐页生成…',
    emptySubmitText: '请根据上传的参考文档生成演示文稿',
  },
};

const activeModeConfig = computed(
  () => MODE_COMPOSER_CONFIG[conversationStore.currentMode as DraftMode] ?? MODE_COMPOSER_CONFIG.chat,
);

const showFileUpload = computed(
  () =>
    conversationStore.currentMode === 'chat' ||
    conversationStore.currentMode === 'task' ||
    conversationStore.currentMode === 'ppt',
);

const fileAcceptTypes = computed(() => activeModeConfig.value.accept);

const uploadButtonTitle = computed(() => activeModeConfig.value.uploadTitle);

const composerPlaceholder = computed(() =>
  selectionStore.hasTargets
    ? '描述你希望如何修改上方选中的元素或区块，例如：调整配色、改文案或优化间距…'
    : activeModeConfig.value.placeholder,
);

function toggleDraftMode(target: Exclude<DraftMode, 'chat'>): void {
  conversationStore.selectedDraftMode =
    conversationStore.selectedDraftMode === target ? 'chat' : target;
}

function setDraftText(text: string): void {
  inputText.value = text;
}

defineExpose({ setDraftText });

function handleSelectionChipClick(target: VisualSelectionTarget): void {
  if (target.kind === 'web_element') {
    const filePath = target.filePath || target.ownerFilePath;
    const line = target.filePath ? target.line : target.ownerLine;
    if (filePath) {
      void siteStore.jumpToSourceLocation(filePath, line);
    }
    return;
  }
  pptStore.selectPage(target.pageIndex);
  pptStore.toggleCanvas(true);
}

function formatChipSnippet(text?: string | null): string {
  if (!text) return '';
  const cleaned = text.replace(/\s+/g, ' ').trim();
  if (!cleaned) return '';
  return cleaned.length > 22 ? `${cleaned.slice(0, 21)}…` : cleaned;
}

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function triggerFileSelect(): void {
  fileInputRef.value?.click();
}

async function handleFileChange(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement | null;
  const files = input?.files ? Array.from(input.files) : [];
  if (files.length === 0) return;

  uploadingFiles.value = true;
  uploadError.value = null;
  try {
    for (const file of files) {
      const uploaded = await uploadArtifactAttachment(
        file,
        conversationStore.activeConversationId,
      );
      if (uploaded.artifactId > 0) {
        uploadedAttachments.value.push(uploaded);
      }
    }
  } catch (err) {
    uploadError.value =
      err instanceof Error ? err.message : '参考文档上传失败，请检查文件格式与大小';
  } finally {
    uploadingFiles.value = false;
    if (input) input.value = '';
  }
}

function removeAttachment(artifactId: number): void {
  uploadedAttachments.value = uploadedAttachments.value.filter(
    (a) => a.artifactId !== artifactId,
  );
}

function handleCompositionEnd(event: CompositionEvent): void {
  isComposing.value = false;
  lastCompositionEndAt.value = event.timeStamp;
}

async function handleSubmit(): Promise<void> {
  const rawTrimmed = inputText.value.trim();
  const hasAttachments = uploadedAttachments.value.length > 0;
  if (
    (!rawTrimmed && !hasAttachments) ||
    isSubmitting.value ||
    uploadingFiles.value ||
    turnStore.isRunning ||
    conversationStore.forking
  ) {
    return;
  }
  const trimmed = rawTrimmed || activeModeConfig.value.emptySubmitText;

  const capturedSelectionNonce = conversationStore.selectionNonce;
  const wasDraft = conversationStore.activeConversation === null;
  const initialConvId = conversationStore.activeConversationId;
  const attachmentsSnapshot = uploadedAttachments.value.map((a) => ({
    artifactId: a.artifactId,
    filename: a.filename,
    contentType: a.contentType,
    sizeBytes: a.sizeBytes,
  }));
  const attachmentIds = attachmentsSnapshot.map((a) => a.artifactId);
  const selectionsSnapshot = selectionStore.targets.map((t) => ({ ...t }));
  isSubmitting.value = true;
  try {
    const conv = await conversationStore.ensureConversationForSubmit(trimmed);
    if (
      !conv ||
      conversationStore.selectionNonce !== capturedSelectionNonce ||
      (wasDraft &&
        conversationStore.activeConversationId !== null &&
        conversationStore.activeConversationId !== conv.id) ||
      (!wasDraft && conversationStore.activeConversationId !== initialConvId)
    ) {
      return;
    }

    if (wasDraft) {
      await router.replace({
        name: 'conversation',
        params: { conversationId: String(conv.id) },
      });
      if (conversationStore.selectionNonce !== capturedSelectionNonce) {
        return;
      }
    }

    const ok = await turnStore.submitTurn(conv.id, trimmed, {
      attachmentIds: attachmentIds.length > 0 ? attachmentIds : undefined,
      attachments: attachmentsSnapshot.length > 0 ? attachmentsSnapshot : undefined,
      selections: selectionsSnapshot.length > 0 ? selectionsSnapshot : undefined,
    });
    if (ok) {
      inputText.value = '';
      uploadedAttachments.value = [];
      uploadError.value = null;
      selectionStore.reset();
    }
  } catch (err) {
    if (
      conversationStore.selectionNonce === capturedSelectionNonce &&
      conversationStore.activeConversationId === initialConvId
    ) {
      turnStore.errorMessage =
        err instanceof Error ? err.message : '创建会话或发送消息失败';
    }
  } finally {
    isSubmitting.value = false;
  }
}

function handleEnter(event: KeyboardEvent): void {
  if (event.shiftKey) return;
  event.preventDefault();

  // Cross-browser IME-safe Enter guard (native isComposing, VK_PROCESSKEY 229, and Safari WebKit 165004 window)
  if (
    isComposing.value ||
    event.isComposing ||
    event.keyCode === 229 ||
    (lastCompositionEndAt.value !== null &&
      event.timeStamp > 0 &&
      Math.abs(event.timeStamp - lastCompositionEndAt.value) < 50)
  ) {
    return;
  }

  if (slashMenuOpen.value) {
    const selected = filteredSlashSkills.value[slashActiveIndex.value] ?? filteredSlashSkills.value[0];
    if (selected) {
      selectSlashSkill(selected);
    }
    return;
  }

  void handleSubmit();
}

function handleTextareaKeydown(event: KeyboardEvent): void {
  if (slashMenuOpen.value) {
    const count = filteredSlashSkills.value.length;
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      slashActiveIndex.value = (slashActiveIndex.value + 1) % count;
      return;
    }
    if (event.key === 'ArrowUp') {
      event.preventDefault();
      slashActiveIndex.value = (slashActiveIndex.value - 1 + count) % count;
      return;
    }
    if (event.key === 'Tab') {
      event.preventDefault();
      const selected = filteredSlashSkills.value[slashActiveIndex.value] ?? filteredSlashSkills.value[0];
      if (selected) selectSlashSkill(selected);
      return;
    }
    if (event.key === 'Escape') {
      event.preventDefault();
      if (slashMatch.value) {
        slashDismissedStart.value = slashMatch.value.start;
      }
      return;
    }
  }
  if (event.key === 'Enter') {
    handleEnter(event);
  }
}
</script>

<template>
  <div class="min-w-0 w-full max-w-full px-3 pt-1 pb-2.5 sm:px-6 sm:pb-3 wa-canvas-bg">
    <div class="mx-auto w-full min-w-0 max-w-3xl space-y-2.5">
      <!-- Error / 402 / 409 Banner (preserves draft inputText) -->
      <div
        v-if="turnStore.errorMessage || uploadError"
        role="alert"
        data-testid="turn-error-banner"
        class="flex flex-wrap items-center justify-between gap-2 rounded-2xl border border-red-500/30 bg-red-500/10 px-3.5 py-2 text-xs text-red-600 dark:text-red-300 wa-enter"
      >
        <span class="flex items-center gap-1.5">
          <AlertCircle class="h-3.5 w-3.5 shrink-0 text-red-500" aria-hidden="true" />
          <span>{{ uploadError || turnStore.errorMessage }}</span>
        </span>
        <div class="flex items-center gap-2">
          <button
            v-if="!uploadError && turnStore.errorStatus === 402"
            type="button"
            data-testid="quota-exhausted-configure-btn"
            class="rounded-lg bg-red-600 px-2.5 py-1 text-[11px] font-semibold text-white transition hover:bg-red-700"
            @click="emit('open-settings', 'models')"
          >
            配置自有模型 API
          </button>
          <button
            type="button"
            class="rounded-md px-1.5 py-0.5 font-medium text-red-500 hover:bg-red-500/10"
            @click="
              uploadError = null;
              turnStore.errorMessage = null;
              turnStore.errorStatus = null;
            "
          >
            关闭
          </button>
        </div>
      </div>

      <!-- Capability Pills Row Above Composer (New Draft Only) -->
      <div
        v-if="!conversationStore.activeConversation"
        role="group"
        aria-label="能力模式选择"
        class="flex flex-wrap items-center gap-2 px-0.5"
      >
        <button
          type="button"
          data-testid="mode-capsule-task"
          :aria-pressed="isDraftTask"
          class="inline-flex min-h-8 items-center gap-1.5 rounded-full border px-3.5 py-1 text-xs font-medium shadow-2xs transition"
          :style="
            isDraftTask
              ? 'background-color: var(--wa-emerald-soft); border-color: color-mix(in oklab, var(--wa-emerald-text) 38%, transparent); color: var(--wa-emerald-text)'
              : 'background-color: var(--wa-bg-elevated); border-color: var(--wa-border); color: var(--wa-text-secondary)'
          "
          @click="toggleDraftMode('task')"
        >
          <Layers class="h-3.5 w-3.5" aria-hidden="true" />
          <span>Task 工作模式</span>
        </button>

        <button
          type="button"
          data-testid="mode-capsule-ppt"
          :aria-pressed="isDraftPpt"
          class="inline-flex min-h-8 items-center gap-1.5 rounded-full border px-3.5 py-1 text-xs font-medium shadow-2xs transition"
          :style="
            isDraftPpt
              ? 'background-color: rgba(234, 176, 40, 0.14); border-color: rgba(217, 119, 6, 0.45); color: #b45309'
              : 'background-color: var(--wa-bg-elevated); border-color: var(--wa-border); color: var(--wa-text-secondary)'
          "
          @click="toggleDraftMode('ppt')"
        >
          <Presentation class="h-3.5 w-3.5" aria-hidden="true" />
          <span>PPT 生成</span>
        </button>

        <button
          type="button"
          disabled
          aria-disabled="true"
          data-testid="mode-capsule-deep_research"
          title="即将上线"
          class="inline-flex min-h-8 cursor-not-allowed items-center gap-1.5 rounded-full border px-3.5 py-1 text-xs font-medium opacity-55 wa-elevated"
          style="color: var(--wa-text-muted)"
        >
          <Compass class="h-3.5 w-3.5" aria-hidden="true" />
          <span>深度研究</span>
        </button>
      </div>

      <!-- Floating Rounded-3xl Composer Card + Slash Skill Autocomplete Menu -->
      <div class="relative min-w-0 max-w-full">
        <div
          v-if="slashMenuOpen"
          data-testid="slash-skill-menu"
          role="listbox"
          aria-label="选择技能指令"
          class="absolute right-0 bottom-full left-0 z-40 mb-2 overflow-hidden rounded-2xl border shadow-xl wa-elevated"
          style="border-color: var(--wa-border)"
        >
          <div class="max-h-64 overflow-y-auto py-1">
            <button
              v-for="(skill, idx) in filteredSlashSkills"
              :key="skill.name"
              type="button"
              role="option"
              :aria-selected="idx === slashActiveIndex"
              :data-testid="`slash-skill-option-${skill.name}`"
              class="flex w-full items-center gap-2.5 px-3.5 py-2 text-left text-xs transition"
              :class="
                idx === slashActiveIndex
                  ? 'bg-black/[0.06] dark:bg-white/[0.08]'
                  : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'
              "
              @mouseenter="slashActiveIndex = idx"
              @mousedown.prevent="selectSlashSkill(skill)"
            >
              <Sparkles class="h-3.5 w-3.5 shrink-0 text-emerald-500" aria-hidden="true" />
              <span
                class="shrink-0 font-semibold"
                style="color: var(--wa-text-primary)"
              >
                {{ skill.name }}
              </span>
              <span
                v-if="skill.description"
                class="min-w-0 flex-1 truncate"
                style="color: var(--wa-text-muted)"
              >
                {{ skill.description }}
              </span>
            </button>
          </div>
        </div>

        <form
          class="wa-composer-card min-w-0 max-w-full rounded-3xl border px-3 pt-2.5 pb-2 sm:px-4 sm:pt-3 sm:pb-2.5 transition"
          @submit.prevent="handleSubmit"
        >
        <!-- Visual Selection Context Chips (WebApp elements / PPT blocks) -->
        <div
          v-if="selectionStore.hasTargets"
          data-testid="selection-chip-bar"
          class="mb-2 flex flex-wrap items-center gap-1.5 border-b pb-2"
          style="border-color: var(--wa-border)"
        >
          <div
            v-for="(item, idx) in selectionStore.targets"
            :key="getSelectionKey(item)"
            :data-testid="`selection-chip-${idx + 1}`"
            class="inline-flex max-w-full items-center gap-1 rounded-xl border px-2 py-1 text-xs transition wa-subtle"
            style="border-color: color-mix(in oklab, var(--wa-brand) 32%, transparent)"
          >
            <button
              type="button"
              :data-testid="`selection-chip-jump-${idx + 1}`"
              :title="
                item.kind === 'web_element'
                  ? item.filePath
                    ? `跳转到源码 ${item.filePath}:${item.line ?? ''}`
                    : item.selector
                  : `定位到第 ${item.pageIndex} 页`
              "
              class="inline-flex min-w-0 items-center gap-1.5 text-left transition hover:opacity-80"
              @click="handleSelectionChipClick(item)"
            >
              <span
                class="inline-flex h-4 min-w-4 shrink-0 items-center justify-center rounded-full px-1 font-mono text-[10px] font-bold text-white"
                style="background-color: var(--wa-brand)"
              >
                #{{ idx + 1 }}
              </span>
              <Crosshair class="h-3 w-3 shrink-0" style="color: var(--wa-brand)" aria-hidden="true" />
              <span class="shrink-0 font-mono text-[11px] font-semibold" style="color: var(--wa-text-primary)">
                {{ formatSelectionBadgeLocation(item) }}
              </span>
              <span
                v-if="item.kind === 'web_element' && item.filePath"
                class="shrink-0 font-mono text-[10.5px]"
                style="color: var(--wa-text-muted)"
              >
                &lt;{{ item.tagName }}&gt;
              </span>
              <span
                v-if="formatChipSnippet(item.textSnippet)"
                class="max-w-[140px] truncate text-[11px]"
                style="color: var(--wa-text-secondary)"
              >
                "{{ formatChipSnippet(item.textSnippet) }}"
              </span>
            </button>

            <button
              type="button"
              :data-testid="`selection-chip-remove-${idx + 1}`"
              :aria-label="`移除已选元素 #${idx + 1}`"
              class="ml-0.5 rounded-full p-0.5 transition hover:bg-black/[0.06] dark:hover:bg-white/[0.08]"
              style="color: var(--wa-text-muted)"
              @click="selectionStore.removeTarget(idx)"
            >
              <X class="h-3 w-3" aria-hidden="true" />
            </button>
          </div>

          <button
            type="button"
            data-testid="selection-clear-all-btn"
            class="ml-auto rounded-lg px-2 py-0.5 text-[11px] font-medium transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
            style="color: var(--wa-text-muted)"
            @click="selectionStore.clear()"
          >
            清空
          </button>
        </div>

        <!-- Uploaded Reference Document Chips (PPT Mode) -->
        <div
          v-if="uploadedAttachments.length > 0"
          data-testid="ppt-attachments-list"
          class="mb-2 flex flex-wrap items-center gap-1.5"
        >
          <span
            v-for="att in uploadedAttachments"
            :key="att.artifactId"
            :data-testid="`ppt-attachment-chip-${att.artifactId}`"
            class="inline-flex max-w-full items-center gap-1.5 rounded-xl border px-2.5 py-1 text-xs wa-subtle"
            style="color: var(--wa-text-primary)"
          >
            <FileText class="h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" aria-hidden="true" />
            <span class="max-w-[180px] truncate font-medium">{{ att.filename }}</span>
            <span v-if="att.sizeBytes > 0" class="shrink-0 text-[10.5px]" style="color: var(--wa-text-muted)">
              {{ formatBytes(att.sizeBytes) }}
            </span>
            <button
              type="button"
              :aria-label="`移除附件 ${att.filename}`"
              class="ml-0.5 rounded-full p-0.5 hover:bg-black/[0.06] dark:hover:bg-white/[0.08]"
              style="color: var(--wa-text-muted)"
              @click="removeAttachment(att.artifactId)"
            >
              <X class="h-3 w-3" aria-hidden="true" />
            </button>
          </span>
        </div>

        <label for="composer-textarea" class="visually-hidden">消息输入</label>
        <textarea
          id="composer-textarea"
          ref="textareaRef"
          v-model="inputText"
          data-testid="composer-input"
          rows="2"
          :placeholder="composerPlaceholder"
          class="wa-autogrow-textarea bg-transparent px-0.5 py-0.5 text-[14.5px] leading-relaxed outline-none"
          style="color: var(--wa-text-primary)"
          @input="syncTextareaCaret($event)"
          @click="syncTextareaCaret($event)"
          @keyup="syncTextareaCaret($event)"
          @compositionstart="isComposing = true"
          @compositionend="handleCompositionEnd"
          @keydown="handleTextareaKeydown"
        />

        <!-- Hidden File Picker for Task / PPT Input Files -->
        <input
          ref="fileInputRef"
          type="file"
          multiple
          :accept="fileAcceptTypes"
          data-testid="ppt-file-input"
          class="hidden"
          @change="handleFileChange"
        />

        <!-- Bottom Inline Controls Bar inside Card (DeepSeek-inspired pill layout) -->
        <div class="mt-2 flex items-end justify-between gap-2 pt-1">
          <!-- Left: Deep Thinking + Web Search Toggles + Active Mode Badge -->
          <div class="flex min-w-0 flex-1 flex-wrap items-center gap-1.5">
            <button
              type="button"
              data-testid="toggle-thinking-btn"
              :aria-pressed="turnStore.enableThinking"
              :title="turnStore.enableThinking ? '深度思考已开启（点击关闭）' : '点击开启深度思考'"
              class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-medium transition"
              :style="
                turnStore.enableThinking
                  ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 38%, transparent); color: var(--wa-brand-text)'
                  : 'background-color: var(--wa-bg-surface); border-color: var(--wa-border); color: var(--wa-text-secondary)'
              "
              @click="turnStore.toggleThinking()"
            >
              <Atom class="h-3.5 w-3.5" aria-hidden="true" />
              <span>深度思考</span>
            </button>

            <button
              type="button"
              data-testid="toggle-web-search-btn"
              :aria-pressed="turnStore.enableWebSearch"
              :title="
                turnStore.enableWebSearch
                  ? '智能联网搜索与网页抓取已开启（点击关闭）'
                  : '点击开启模型内置联网搜索与网页抓取'
              "
              class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-medium transition"
              :style="
                turnStore.enableWebSearch
                  ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 38%, transparent); color: var(--wa-brand-text)'
                  : 'background-color: var(--wa-bg-surface); border-color: var(--wa-border); color: var(--wa-text-secondary)'
              "
              @click="turnStore.toggleWebSearch()"
            >
              <Globe class="h-3.5 w-3.5" aria-hidden="true" />
              <span>联网搜索</span>
            </button>

            <button
              v-if="isDraftTask"
              type="button"
              data-testid="active-draft-mode-chip"
              aria-label="退出 Task 工作模式，返回普通对话"
              class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium transition hover:opacity-85"
              style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
              @click="conversationStore.selectedDraftMode = 'chat'"
            >
              <Layers class="h-3.5 w-3.5" aria-hidden="true" />
              <span>Task 模式</span>
              <X class="h-3 w-3 opacity-75" aria-hidden="true" />
            </button>

            <button
              v-else-if="isDraftPpt"
              type="button"
              data-testid="active-draft-mode-chip"
              aria-label="退出 PPT 生成模式，返回普通对话"
              class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full bg-amber-500/15 px-2.5 py-1 text-xs font-medium text-amber-700 transition hover:opacity-85 dark:text-amber-300"
              @click="conversationStore.selectedDraftMode = 'chat'"
            >
              <Presentation class="h-3.5 w-3.5" aria-hidden="true" />
              <span>PPT 生成</span>
              <X class="h-3 w-3 opacity-75" aria-hidden="true" />
            </button>

            <span
              v-else-if="conversationStore.activeConversation?.mode === 'task'"
              data-testid="locked-mode-badge"
              class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium"
              style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
            >
              <Layers class="h-3.5 w-3.5" aria-hidden="true" />
              <span>Task 模式</span>
            </span>

            <span
              v-else-if="conversationStore.activeConversation?.mode === 'ppt'"
              data-testid="locked-mode-badge"
              class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full bg-amber-500/15 px-2.5 py-1 text-xs font-medium text-amber-700 dark:text-amber-300"
            >
              <Presentation class="h-3.5 w-3.5" aria-hidden="true" />
              <span>PPT 生成</span>
            </span>

            <div
              v-if="conversationStore.currentMode === 'task' && availableSkills.length > 0"
              class="relative inline-flex"
              @mouseenter="openSkillsPopover"
              @mouseleave="scheduleSkillsHoverClose"
            >
              <button
                ref="skillsTriggerRef"
                type="button"
                data-testid="available-skills-pill"
                :aria-expanded="skillsPopoverOpen"
                class="wa-skills-anchor inline-flex min-h-7.5 items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-medium transition hover:opacity-85 wa-surface"
                style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                @mouseenter="openSkillsPopover"
                @click="toggleSkillsPopover"
              >
                <Sparkles class="h-3.5 w-3.5 text-emerald-500" aria-hidden="true" />
                <span>已挂载 {{ availableSkills.length }} 项技能</span>
              </button>

              <div
                ref="skillsPopoverRef"
                popover="auto"
                data-testid="available-skills-popover"
                class="wa-skills-popover w-80 rounded-2xl border p-2.5 shadow-xl wa-elevated"
                :class="!supportsNativePopover && !skillsPopoverOpen ? 'hidden' : ''"
                :style="skillsFallbackStyle"
                @mouseenter="cancelSkillsHoverClose"
                @mouseleave="scheduleSkillsHoverClose"
                @toggle="handleSkillsPopoverToggle"
              >
                <div class="mb-1.5 flex items-center justify-between px-1">
                  <span class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                    已挂载技能（{{ availableSkills.length }}）
                  </span>
                </div>
                <ul class="max-h-64 space-y-1.5 overflow-y-auto pr-0.5">
                  <li
                    v-for="skill in availableSkills"
                    :key="skill.name"
                    class="rounded-xl px-2.5 py-1.5 transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
                  >
                    <div class="flex items-center gap-1.5">
                      <Sparkles class="h-3.5 w-3.5 shrink-0 text-emerald-500" aria-hidden="true" />
                      <span class="truncate text-xs font-semibold" style="color: var(--wa-text-primary)">
                        {{ skill.name }}
                      </span>
                    </div>
                    <p
                      v-if="skill.description"
                      class="mt-0.5 line-clamp-3 pl-5 text-[11px] leading-relaxed"
                      style="color: var(--wa-text-muted)"
                    >
                      {{ skill.description }}
                    </p>
                  </li>
                </ul>
                <div
                  v-if="isAdmin"
                  class="mt-1.5 border-t pt-1.5"
                  style="border-color: var(--wa-border)"
                >
                  <button
                    type="button"
                    data-testid="skills-popover-manage-btn"
                    class="flex w-full items-center justify-between rounded-xl px-2 py-1.5 text-xs font-medium transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
                    style="color: var(--wa-brand-text)"
                    @click="handleOpenSkillsSettings"
                  >
                    <span>前往技能仓库管理</span>
                    <ChevronRight class="h-3.5 w-3.5" aria-hidden="true" />
                  </button>
                </div>
              </div>
            </div>
          </div>

          <!-- Right: Model Selector (DSH style) + Attachment Paperclip + Circular Send / Stop Button -->
          <div class="flex shrink-0 items-center gap-1 sm:gap-1.5">
            <ModelSelectorPopover @manage-providers="emit('open-settings', 'models')" />

            <button
              v-if="showFileUpload"
              type="button"
              data-testid="ppt-upload-btn"
              :disabled="uploadingFiles || turnStore.isRunning"
              :aria-label="uploadButtonTitle"
              :title="uploadButtonTitle"
              class="inline-flex h-8.5 w-8.5 shrink-0 items-center justify-center rounded-full transition hover:bg-black/[0.06] disabled:opacity-50 dark:hover:bg-white/[0.08]"
              style="color: var(--wa-text-secondary)"
              @click="triggerFileSelect"
            >
              <Loader2 v-if="uploadingFiles" class="h-4 w-4 animate-spin" aria-hidden="true" />
              <Paperclip v-else class="h-4 w-4" aria-hidden="true" />
            </button>

            <button
              v-if="turnStore.isRunning"
              type="button"
              data-testid="composer-stop-btn"
              aria-label="停止生成"
              :disabled="turnStore.turnStatus === 'STOPPING'"
              class="flex h-8.5 w-8.5 shrink-0 items-center justify-center rounded-full bg-red-600 text-white shadow-xs transition hover:bg-red-700 disabled:opacity-50"
              @click="turnStore.stopActiveTurn()"
            >
              <Square class="h-3.5 w-3.5 fill-current" aria-hidden="true" />
            </button>

            <button
              v-else
              type="submit"
              data-testid="composer-send-btn"
              aria-label="发送"
              :disabled="!canSend"
              class="flex h-8.5 w-8.5 shrink-0 items-center justify-center rounded-full shadow-xs transition disabled:cursor-not-allowed disabled:opacity-35"
              style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
              @click.prevent="handleSubmit"
            >
              <ArrowUp class="h-4 w-4 stroke-[2.25]" aria-hidden="true" />
            </button>
          </div>
        </div>
        </form>
      </div>

      <SessionStatsDock />
    </div>
  </div>
</template>

<style scoped>
.wa-skills-anchor {
  anchor-name: --composer-skills-pill;
}

.wa-skills-popover {
  border-color: var(--wa-border);
  position: fixed;
  z-index: 60;
}

@supports (position-area: block-start) {
  .wa-skills-popover[popover] {
    position-anchor: --composer-skills-pill;
    position-area: block-start span-inline-end;
    position-try-fallbacks: flip-block, flip-inline, flip-block flip-inline;
    inset: auto;
    margin: 0 0 8px 0;
  }
}

@supports not (position-area: block-start) {
  .wa-skills-popover[popover] {
    inset: auto;
    margin: 0;
  }
}
</style>
