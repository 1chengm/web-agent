<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { AppWindow, PanelLeftOpen, PanelRight } from 'lucide-vue-next';
import ChatStream from '@/components/ChatStream.vue';
import Composer from '@/components/Composer.vue';
import ProfileDialog from '@/components/ProfileDialog.vue';
import Sidebar from '@/components/Sidebar.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import WebAppCanvas from '@/components/WebAppCanvas.vue';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useSiteStore } from '@/stores/site';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const conversationStore = useConversationStore();
const siteStore = useSiteStore();

const sidebarOpen = ref(true);
const profileOpen = ref(false);
const composerRef = ref<InstanceType<typeof Composer> | null>(null);

const canShowCanvasToggle = computed(
  () =>
    conversationStore.isWebAppMode &&
    siteStore.site !== null &&
    (siteStore.activePreviewVersion !== null ||
      siteStore.site.previewVersion !== null ||
      siteStore.versions.length > 0),
);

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

onMounted(async () => {
  void conversationStore.loadConversations();
  await syncConversationFromRoute();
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
      document.title = title ? `${title} | Web-Agent` : '工作台 | Web-Agent';
    }
  },
  { immediate: true },
);

async function handleNewDraft(mode: 'chat' | 'web_app'): Promise<void> {
  conversationStore.startNewDraft(mode);
  if (route.name !== 'workspace') {
    await router.push({ name: 'workspace' });
  }
}

async function handleSelectConversation(id: number): Promise<void> {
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

async function handleAccountDeleted(): Promise<void> {
  profileOpen.value = false;
  authStore.clearSession();
  await router.replace({ name: 'login', query: { deleted: '1' } });
}

function handleUsePrompt(prompt: string): void {
  composerRef.value?.setDraftText(prompt);
}
</script>

<template>
  <div class="flex h-screen w-screen overflow-hidden wa-canvas-bg">
    <a href="#workspace-heading" class="skip-link visually-hidden">跳转到主工作区</a>

    <!-- Left Sidebar (drawer on small viewports, fixed rail on md+) -->
    <div
      v-if="sidebarOpen"
      class="fixed inset-0 z-20 bg-slate-950/35 backdrop-blur-[1px] md:hidden"
      aria-hidden="true"
      @click="sidebarOpen = false"
    />
    <Sidebar
      v-if="sidebarOpen"
      class="fixed inset-y-0 left-0 z-30 shadow-2xl md:static md:z-auto md:shadow-none"
      @new-draft="handleNewDraft"
      @select-conversation="handleSelectConversation"
      @deleted-conversation="handleDeletedConversation"
      @logout="handleLogout"
      @collapse="sidebarOpen = false"
      @open-profile="profileOpen = true"
    />

    <ProfileDialog
      :open="profileOpen"
      @close="profileOpen = false"
      @logout="handleLogout"
      @deleted="handleAccountDeleted"
    />

    <!-- Main Workspace Area -->
    <div class="flex min-w-0 flex-1 flex-col overflow-hidden">
      <!-- Compact Single-Row Top Bar (DeepSeek minimalist style) -->
      <header class="flex h-12 shrink-0 items-center justify-between gap-3 px-4 wa-glass-header">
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
            v-if="conversationStore.activeConversation && conversationStore.isWebAppMode"
            class="hidden shrink-0 items-center gap-1 whitespace-nowrap rounded-full px-2 py-0.5 text-[11px] font-medium xl:inline-flex"
            style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
          >
            <AppWindow class="h-3 w-3" aria-hidden="true" />
            <span>Web 应用构建</span>
          </span>
        </div>

        <div class="flex shrink-0 items-center gap-1.5">
          <button
            v-if="canShowCanvasToggle"
            type="button"
            data-testid="toggle-canvas-btn"
            :aria-pressed="siteStore.isCanvasOpen"
            class="inline-flex min-h-8 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full border px-3 py-1 text-xs font-medium transition hover:shadow-2xs wa-surface"
            style="color: var(--wa-text-primary)"
            @click="siteStore.toggleCanvas()"
          >
            <PanelRight class="h-3.5 w-3.5 shrink-0 text-emerald-500" aria-hidden="true" />
            <span>{{ siteStore.isCanvasOpen ? '隐藏画布' : '预览画布' }}</span>
          </button>

          <ThemeToggle />
        </div>
      </header>

      <!-- Adaptive Split Content -->
      <main class="flex min-h-0 flex-1 overflow-hidden">
        <!-- Left/Center Chat Column -->
        <div
          data-testid="chat-pane"
          class="flex min-h-0 flex-col transition-all duration-200 wa-canvas-bg"
          :class="
            siteStore.isCanvasOpen
              ? 'hidden lg:flex lg:w-[44%] lg:min-w-[380px] lg:max-w-[580px] lg:border-r'
              : 'flex-1'
          "
          :style="siteStore.isCanvasOpen ? 'border-color: var(--wa-border)' : undefined"
        >
          <ChatStream @use-prompt="handleUsePrompt" />
          <Composer ref="composerRef" />
        </div>

        <!-- Right WebAppCanvas -->
        <WebAppCanvas v-if="siteStore.isCanvasOpen" />
      </main>
    </div>
  </div>
</template>
