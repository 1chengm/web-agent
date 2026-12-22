<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { Layers, PanelLeftOpen, PanelRight, Presentation } from 'lucide-vue-next';
import ArtifactCanvas from '@/components/ArtifactCanvas.vue';
import ChatStream from '@/components/ChatStream.vue';
import Composer from '@/components/Composer.vue';
import IcpFooter from '@/components/IcpFooter.vue';
import ProfileDialog from '@/components/ProfileDialog.vue';
import Sidebar from '@/components/Sidebar.vue';
import SkillManagerModal from '@/components/SkillManagerModal.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import {
  MAX_CHAT_RATIO,
  MIN_CHAT_RATIO,
  useCanvasShell,
} from '@/composables/useCanvasShell';
import { useAuthStore } from '@/stores/auth';
import { type DraftMode, useConversationStore } from '@/stores/conversation';
import { useFileArtifactStore } from '@/stores/fileArtifact';
import { usePptStore } from '@/stores/ppt';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const conversationStore = useConversationStore();
const siteStore = useSiteStore();
const fileArtifactStore = useFileArtifactStore();
const pptStore = usePptStore();
const turnStore = useTurnStore();

const {
  chatPaneRatio,
  isCanvasFullscreen,
  isResizingSplit,
  setChatPaneRatio,
  resetChatPaneRatio,
  setCanvasFullscreen,
  setResizingSplit,
} = useCanvasShell();

function isMobileViewport(): boolean {
  return typeof window !== 'undefined' && window.innerWidth < 768;
}

const sidebarOpen = ref(!isMobileViewport());
const profileOpen = ref(false);
const skillManagerOpen = ref(false);
const profileInitialTab = ref<'profile' | 'security' | 'memory'>('profile');
const profileNotice = ref<string | null>(null);
const composerRef = ref<InstanceType<typeof Composer> | null>(null);
const mainSplitRef = ref<HTMLElement | null>(null);

const isAnyCanvasOpen = computed(
  () => siteStore.isCanvasOpen || fileArtifactStore.isCanvasOpen || pptStore.isCanvasOpen,
);

watch(isAnyCanvasOpen, (open) => {
  if (!open && isCanvasFullscreen.value) {
    setCanvasFullscreen(false);
  }
});

const isEmptyCenteredLayout = computed(
  () =>
    !isAnyCanvasOpen.value &&
    !conversationStore.activeConversation &&
    conversationStore.messages.length === 0 &&
    !turnStore.isRunning &&
    turnStore.streamingBlocks.length === 0 &&
    turnStore.liveStatus === null &&
    turnStore.connectionState === 'idle',
);

const canShowCanvasToggle = computed(() => {
  if (conversationStore.isPptMode) {
    return pptStore.deck !== null;
  }
  if (!conversationStore.isTaskMode) return false;
  const hasWebApp =
    siteStore.site !== null &&
    (siteStore.activePreviewVersion !== null ||
      siteStore.site.previewVersion !== null ||
      siteStore.versions.length > 0);
  return hasWebApp || fileArtifactStore.hasFiles;
});

function toggleActiveCanvas(): void {
  if (conversationStore.isPptMode || (pptStore.deck !== null && !conversationStore.isTaskMode)) {
    pptStore.toggleCanvas();
    return;
  }
  if (isAnyCanvasOpen.value) {
    setCanvasFullscreen(false);
    siteStore.toggleCanvas(false);
    fileArtifactStore.toggleCanvas(false);
    return;
  }
  if (fileArtifactStore.preferredTaskView === 'files' && fileArtifactStore.hasFiles) {
    fileArtifactStore.toggleCanvas(true);
  } else if (siteStore.site !== null && siteStore.activePreviewVersion !== null) {
    siteStore.toggleCanvas(true);
  } else if (fileArtifactStore.hasFiles) {
    fileArtifactStore.toggleCanvas(true);
  } else {
    siteStore.toggleCanvas(true);
  }
}

function handleSplitPointerDown(event: PointerEvent): void {
  const container = mainSplitRef.value;
  if (!container) return;
  const rect = container.getBoundingClientRect();
  if (rect.width <= 0) return;

  event.preventDefault();
  setResizingSplit(true);
  const target = event.currentTarget as HTMLElement | null;
  target?.setPointerCapture?.(event.pointerId);

  const onMove = (moveEvent: PointerEvent) => {
    const pct = ((moveEvent.clientX - rect.left) / rect.width) * 100;
    setChatPaneRatio(pct, false);
  };

  const onEnd = (endEvent: PointerEvent) => {
    setResizingSplit(false);
    const pct = ((endEvent.clientX - rect.left) / rect.width) * 100;
    setChatPaneRatio(pct, true);
    window.removeEventListener('pointermove', onMove);
    window.removeEventListener('pointerup', onEnd);
    window.removeEventListener('pointercancel', onEnd);
  };

  window.addEventListener('pointermove', onMove);
  window.addEventListener('pointerup', onEnd);
  window.addEventListener('pointercancel', onEnd);
}

function handleSplitKeydown(event: KeyboardEvent): void {
  if (event.key === 'ArrowLeft') {
    event.preventDefault();
    setChatPaneRatio(chatPaneRatio.value - 2, true);
  } else if (event.key === 'ArrowRight') {
    event.preventDefault();
    setChatPaneRatio(chatPaneRatio.value + 2, true);
  } else if (event.key === 'Home') {
    event.preventDefault();
    setChatPaneRatio(MIN_CHAT_RATIO, true);
  } else if (event.key === 'End') {
    event.preventDefault();
    setChatPaneRatio(MAX_CHAT_RATIO, true);
  } else if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault();
    resetChatPaneRatio();
  }
}

const chatPaneStyle = computed<Record<string, string> | undefined>(() => {
  if (!isAnyCanvasOpen.value || isCanvasFullscreen.value) return undefined;
  return {
    '--wa-chat-split-width': `${chatPaneRatio.value}%`,
    borderColor: 'var(--wa-border)',
  };
});

async function syncConversationFromRoute(): Promise<void> {
  const rawParam = route.params.conversationId;
  if (typeof rawParam === 'string' && rawParam.length > 0) {
    const id = Number(rawParam);
    if (!Number.isNaN(id) && id > 0) {
      if (conversationStore.activeConversationId !== id) {
        await conversationStore.selectConversation(id);
      }
      return;
    }
  }

  if (route.name === 'workspace' && conversationStore.activeConversationId !== null) {
    conversationStore.startNewDraft(conversationStore.selectedDraftMode);
  }
}

const VISIBILITY_SYNC_COOLDOWN_MS = 15_000;
let lastVisibilitySyncAt = 0;

function handleVisibilityResume(): void {
  if (typeof document !== 'undefined' && document.visibilityState !== 'visible') {
    return;
  }
  turnStore.ensureLiveConnection();
  void syncImConversationsOnResume();
}

async function syncImConversationsOnResume(): Promise<void> {
  const now = Date.now();
  if (now - lastVisibilitySyncAt < VISIBILITY_SYNC_COOLDOWN_MS) {
    return;
  }
  lastVisibilitySyncAt = now;

  const prevActive = conversationStore.activeConversation;
  const prevId = prevActive?.id ?? null;
  const prevChannel = prevActive?.sourceChannel;
  const prevLastMessageAt = prevActive?.lastMessageAt;
  const prevMessageCount = prevActive?.messageCount;

  try {
    const latestList = await conversationStore.loadConversations();
    if (
      prevId == null ||
      !prevChannel ||
      prevChannel === 'web' ||
      turnStore.isRunning ||
      conversationStore.activeConversationId !== prevId
    ) {
      return;
    }
    const latest = latestList.find((c) => c.id === prevId);
    if (
      latest &&
      (latest.lastMessageAt !== prevLastMessageAt || latest.messageCount !== prevMessageCount)
    ) {
      await conversationStore.selectConversation(prevId);
    }
  } catch {
    // 切屏静默同步失败不干扰用户当前视图
  }
}

function consumeOAuthBoundNotice(): void {
  const bound = route.query.oauthBound;
  if (typeof bound === 'string' && bound.trim().length > 0) {
    const normalized = bound.trim().toLowerCase();
    const providerLabel =
      normalized === 'github' ? 'GitHub' : normalized === 'qq' ? 'QQ' : bound.trim().toUpperCase();
    profileInitialTab.value = 'security';
    profileNotice.value = `${providerLabel} 账号已成功绑定`;
    profileOpen.value = true;
    const nextQuery = { ...route.query };
    delete nextQuery.oauthBound;
    void router.replace({
      name: (route.name as string) || 'workspace',
      params: route.params,
      query: nextQuery,
    });
  }
}

onMounted(async () => {
  if (typeof document !== 'undefined') {
    document.addEventListener('visibilitychange', handleVisibilityResume);
  }
  if (typeof window !== 'undefined') {
    window.addEventListener('online', handleVisibilityResume);
  }
  consumeOAuthBoundNotice();
  lastVisibilitySyncAt = Date.now();
  void conversationStore.loadConversations();
  await syncConversationFromRoute();
});

onBeforeUnmount(() => {
  setResizingSplit(false);
  if (typeof document !== 'undefined') {
    document.removeEventListener('visibilitychange', handleVisibilityResume);
  }
  if (typeof window !== 'undefined') {
    window.removeEventListener('online', handleVisibilityResume);
  }
});

watch(
  () => route.params.conversationId,
  () => {
    void syncConversationFromRoute();
  },
);

watch(
  () => conversationStore.activeConversation?.title,
  (title) => {
    if (typeof document !== 'undefined') {
      document.title = title ? `${title} | Epsilon` : '工作台 | Epsilon';
    }
  },
  { immediate: true },
);

async function handleNewDraft(mode: DraftMode): Promise<void> {
  if (isMobileViewport()) {
    sidebarOpen.value = false;
  }
  setCanvasFullscreen(false);
  conversationStore.startNewDraft(mode);
  if (route.name !== 'workspace') {
    await router.push({ name: 'workspace' });
  }
}

async function handleSelectConversation(id: number): Promise<void> {
  if (isMobileViewport()) {
    sidebarOpen.value = false;
  }
  setCanvasFullscreen(false);
  if (route.params.conversationId !== String(id)) {
    await router.push({
      name: 'conversation',
      params: { conversationId: String(id) },
    });
  } else {
    await conversationStore.selectConversation(id);
  }
}

async function handleDeletedConversation(payload: {
  id: number;
  wasActive: boolean;
}): Promise<void> {
  if (payload.wasActive && route.name !== 'workspace') {
    await router.replace({ name: 'workspace' });
  }
}

async function handleLogout(): Promise<void> {
  profileOpen.value = false;
  await authStore.logout();
  await router.replace({ name: 'login' });
}

function handleUsePrompt(prompt: string): void {
  composerRef.value?.setDraftText(prompt);
}
</script>

<template>
  <div class="flex h-dvh w-full max-w-full overflow-hidden wa-canvas-bg">
    <a href="#workspace-heading" class="skip-link visually-hidden">跳转到主工作区</a>

    <!-- Left Sidebar (drawer on small viewports, fixed rail on md+) -->
    <div
      v-if="sidebarOpen"
      class="fixed inset-0 z-40 bg-slate-950/35 backdrop-blur-[1px] md:hidden"
      aria-hidden="true"
      @click="sidebarOpen = false"
    />
    <Sidebar
      v-if="sidebarOpen && !isCanvasFullscreen"
      class="fixed inset-y-0 left-0 z-50 shadow-2xl md:static md:z-auto md:shadow-none"
      @new-draft="handleNewDraft"
      @select-conversation="handleSelectConversation"
      @deleted-conversation="handleDeletedConversation"
      @logout="handleLogout"
      @collapse="sidebarOpen = false"
      @open-profile="
        profileInitialTab = 'profile';
        profileNotice = null;
        profileOpen = true;
      "
      @open-skill-manager="skillManagerOpen = true"
    />

    <ProfileDialog
      :open="profileOpen"
      :initial-tab="profileInitialTab"
      :notice="profileNotice"
      @close="
        profileOpen = false;
        profileNotice = null;
      "
      @logout="handleLogout"
    />

    <SkillManagerModal v-if="skillManagerOpen" :open="skillManagerOpen" @close="skillManagerOpen = false" />

    <!-- Main Workspace Area -->
    <div class="flex min-w-0 flex-1 flex-col overflow-hidden">
      <!-- Compact Single-Row Top Bar (hidden during fullscreen canvas to maximize stage height) -->
      <header
        v-if="!isCanvasFullscreen"
        class="flex h-12 shrink-0 items-center justify-between gap-2 border-b px-3 sm:gap-3 sm:px-4 wa-glass-header"
      >
        <div class="flex min-w-0 flex-1 items-center gap-2.5">
          <button
            v-if="!sidebarOpen"
            type="button"
            aria-label="展开侧边栏"
            class="inline-flex min-h-8 min-w-8 shrink-0 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
            style="color: var(--wa-text-secondary)"
            @click="sidebarOpen = true"
          >
            <PanelLeftOpen class="h-4 w-4" aria-hidden="true" />
          </button>

          <h1
            id="workspace-heading"
            tabindex="-1"
            class="min-w-0 truncate text-[14.5px] font-semibold tracking-tight outline-none"
            style="color: var(--wa-text-primary)"
          >
            {{ conversationStore.activeConversation?.title || '新对话' }}
          </h1>

          <span
            v-if="conversationStore.activeConversation && conversationStore.isTaskMode"
            data-testid="header-task-badge"
            class="hidden shrink-0 items-center gap-1 whitespace-nowrap rounded-full px-2 py-0.5 text-[11px] font-medium xl:inline-flex"
            style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
          >
            <Layers class="h-3 w-3" aria-hidden="true" />
            <span>Task 工作模式</span>
          </span>

          <span
            v-else-if="conversationStore.activeConversation && conversationStore.isPptMode"
            data-testid="header-ppt-badge"
            class="hidden shrink-0 items-center gap-1 whitespace-nowrap rounded-full bg-amber-500/12 px-2 py-0.5 text-[11px] font-medium text-amber-700 dark:text-amber-300 xl:inline-flex"
          >
            <Presentation class="h-3 w-3" aria-hidden="true" />
            <span>PPT 生成</span>
          </span>
        </div>

        <div class="flex shrink-0 items-center gap-1.5">
          <button
            v-if="canShowCanvasToggle"
            type="button"
            data-testid="toggle-canvas-btn"
            :aria-pressed="isAnyCanvasOpen"
            class="inline-flex min-h-8 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full border px-3 py-1 text-xs font-medium transition hover:shadow-2xs wa-surface"
            style="color: var(--wa-text-primary)"
            @click="toggleActiveCanvas"
          >
            <PanelRight
              class="h-3.5 w-3.5 shrink-0"
              :class="conversationStore.isPptMode ? 'text-amber-500' : 'text-emerald-500'"
              aria-hidden="true"
            />
            <span>{{ isAnyCanvasOpen ? '隐藏画布' : '预览画布' }}</span>
          </button>

          <ThemeToggle />
        </div>
      </header>

      <!-- Adaptive Resizable Split Content -->
      <main
        ref="mainSplitRef"
        class="flex min-h-0 min-w-0 flex-1 overflow-hidden"
        :class="isAnyCanvasOpen ? 'wa-canvas-outer' : ''"
      >
        <!-- Left/Center Chat Column -->
        <div
          v-show="!isCanvasFullscreen"
          data-testid="chat-pane"
          class="flex min-h-0 min-w-0 flex-col overflow-hidden wa-canvas-bg"
          :class="[
            isResizingSplit ? '' : 'transition-[width] duration-150',
            isAnyCanvasOpen
              ? 'hidden lg:flex lg:w-[var(--wa-chat-split-width,40%)] lg:min-w-[320px] lg:shrink-0 lg:border-r'
              : 'w-full max-w-full flex-1',
          ]"
          :style="chatPaneStyle"
        >
          <div
            class="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden"
            :class="isEmptyCenteredLayout ? 'justify-center pb-8' : ''"
          >
            <ChatStream :centered-empty="isEmptyCenteredLayout" @use-prompt="handleUsePrompt" />
            <Composer ref="composerRef" />
          </div>
          <IcpFooter v-if="isEmptyCenteredLayout" compact class="shrink-0 pb-2" />
        </div>

        <!-- Draggable Split Handle (Desktop Split Mode) -->
        <div
          v-if="isAnyCanvasOpen && !isCanvasFullscreen"
          data-testid="canvas-split-handle"
          role="separator"
          tabindex="0"
          aria-orientation="vertical"
          aria-label="拖动调节对话区与画布宽度（双击还原默认比例）"
          :aria-valuemin="MIN_CHAT_RATIO"
          :aria-valuemax="MAX_CHAT_RATIO"
          :aria-valuenow="Math.round(chatPaneRatio)"
          :data-dragging="isResizingSplit ? 'true' : undefined"
          title="左右拖动调节宽度，双击还原默认比例"
          class="hidden shrink-0 select-none lg:flex wa-split-handle"
          @pointerdown="handleSplitPointerDown"
          @dblclick="resetChatPaneRatio"
          @keydown="handleSplitKeydown"
        />

        <!-- Right Polymorphic Framed ArtifactCanvas -->
        <div
          v-if="isAnyCanvasOpen"
          class="relative flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden"
          :class="isCanvasFullscreen ? 'p-0' : 'lg:py-2 lg:pr-2 lg:pl-0.5'"
        >
          <ArtifactCanvas />
          <!-- Transparent pointer shield during split-pane drag so iframes never swallow pointermove -->
          <div v-if="isResizingSplit" class="absolute inset-0 z-50 cursor-col-resize" aria-hidden="true" />
        </div>
      </main>
    </div>
  </div>
</template>
