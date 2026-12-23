<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import {
  ChevronRight,
  Compass,
  GitFork,
  Layers,
  Loader2,
  MessageSquare,
  MessageSquarePlus,
  MoreHorizontal,
  PanelLeftClose,
  Presentation,
  Search,
  Trash2,
  X,
} from 'lucide-vue-next';
import BrandLogo from '@/components/BrandLogo.vue';
import { useAuthStore } from '@/stores/auth';
import { type DraftMode, useConversationStore } from '@/stores/conversation';
import type { Conversation } from '@/types/conversation';
import type { AgentMode } from '@/types/sse';
import { getUserDisplayName, getUserInitial } from '@/utils/auth';

const emit = defineEmits<{
  (e: 'new-draft', mode: DraftMode): void;
  (e: 'select-conversation', id: number): void;
  (e: 'deleted-conversation', payload: { id: number; wasActive: boolean }): void;
  (e: 'collapse'): void;
  (e: 'open-profile'): void;
}>();

const authStore = useAuthStore();
const conversationStore = useConversationStore();

const searchOpen = ref(false);
const searchQuery = ref('');
const searchInputRef = ref<HTMLInputElement | null>(null);

const actionMenuRef = ref<HTMLElement | null>(null);
const actionMenuListRef = ref<HTMLElement | null>(null);
const menuOpen = ref(false);
const forkSubmenuOpen = ref(false);
const menuTargetConv = ref<Conversation | null>(null);
const fallbackMenuStyle = ref<Record<string, string>>({});
let lastMenuTriggerEl: HTMLButtonElement | null = null;
let pendingKeyboardEnter = false;
let suppressRestoreFocus = false;

const supportsNativePopover =
  typeof HTMLElement !== 'undefined' &&
  typeof HTMLElement.prototype.showPopover === 'function';

const supportsAnchorPositioning =
  typeof CSS !== 'undefined' &&
  typeof CSS.supports === 'function' &&
  CSS.supports('position-area: block-end');

const supportsImplicitPopoverSource =
  typeof globalThis !== 'undefined' &&
  typeof (globalThis as { ToggleEvent?: { prototype?: object } }).ToggleEvent?.prototype === 'object' &&
  'source' in ((globalThis as { ToggleEvent?: { prototype?: object } }).ToggleEvent?.prototype ?? {});

const EXPLICIT_ANCHOR_NAME = '--wa-conv-menu-trigger';
let anchoredTriggerEl: HTMLButtonElement | null = null;

function clearExplicitAnchor(): void {
  if (anchoredTriggerEl) {
    anchoredTriggerEl.style.removeProperty('anchor-name');
    anchoredTriggerEl = null;
  }
  actionMenuRef.value?.style.removeProperty('position-anchor');
}

const deleteDialogRef = ref<HTMLDialogElement | null>(null);
const pendingDeleteConv = ref<Conversation | null>(null);
const deleteError = ref<string | null>(null);
let backdropPressedOutside = false;

const userDisplayName = computed(() => getUserDisplayName(authStore.user));
const userInitial = computed(() => getUserInitial(authStore.user));

const isDeleting = computed(
  () =>
    pendingDeleteConv.value !== null &&
    conversationStore.deletingId === pendingDeleteConv.value.id,
);

function getMenuItems(): HTMLButtonElement[] {
  const list = actionMenuListRef.value;
  if (!list) return [];
  return Array.from(list.querySelectorAll<HTMLButtonElement>('[role="menuitem"]')).filter(
    (item) => !item.disabled && item.getAttribute('aria-disabled') !== 'true',
  );
}

function positionFallbackMenu(trigger: HTMLElement): void {
  if (supportsAnchorPositioning || typeof window === 'undefined') {
    fallbackMenuStyle.value = {};
    return;
  }
  const rect = trigger.getBoundingClientRect();
  const menuEl = actionMenuRef.value;
  const menuWidth = menuEl?.offsetWidth || 160;
  const menuHeight = menuEl?.offsetHeight || 92;
  const gap = 4;
  const margin = 8;

  let left = rect.left;
  if (left + menuWidth > window.innerWidth - margin) {
    left = Math.max(margin, rect.right - menuWidth);
  }
  left = Math.max(margin, Math.min(left, Math.max(margin, window.innerWidth - menuWidth - margin)));

  let top = rect.bottom + gap;
  if (top + menuHeight > window.innerHeight - margin) {
    const flippedTop = rect.top - menuHeight - gap;
    top = flippedTop >= margin ? flippedTop : Math.max(margin, window.innerHeight - menuHeight - margin);
  }

  fallbackMenuStyle.value = {
    left: `${Math.round(left)}px`,
    top: `${Math.round(top)}px`,
  };
}

function closeActionMenu(restoreFocus = false): void {
  const menuEl = actionMenuRef.value;
  const triggerToRestore = lastMenuTriggerEl;

  if (supportsNativePopover && menuEl) {
    suppressRestoreFocus = !restoreFocus;
    try {
      if (menuEl.matches(':popover-open')) {
        menuEl.hidePopover();
      }
    } catch {
      // Ignore environments without :popover-open selector support
    }
  }

  menuOpen.value = false;
  forkSubmenuOpen.value = false;
  menuTargetConv.value = null;
  pendingKeyboardEnter = false;
  clearExplicitAnchor();

  if (restoreFocus && triggerToRestore && typeof triggerToRestore.focus === 'function') {
    triggerToRestore.focus();
  }
}

async function openActionMenu(
  conv: Conversation,
  trigger: HTMLButtonElement,
  fromKeyboard: boolean,
): Promise<void> {
  const isSameOpen = menuOpen.value && menuTargetConv.value?.id === conv.id;
  if (isSameOpen) {
    closeActionMenu(fromKeyboard);
    return;
  }

  clearExplicitAnchor();
  menuTargetConv.value = conv;
  forkSubmenuOpen.value = false;
  lastMenuTriggerEl = trigger;
  pendingKeyboardEnter = fromKeyboard;
  suppressRestoreFocus = false;

  const menuEl = actionMenuRef.value;
  if (!menuEl) return;

  if (supportsAnchorPositioning && !supportsImplicitPopoverSource) {
    trigger.style.setProperty('anchor-name', EXPLICIT_ANCHOR_NAME);
    menuEl.style.setProperty('position-anchor', EXPLICIT_ANCHOR_NAME);
    anchoredTriggerEl = trigger;
  }

  if (supportsNativePopover) {
    try {
      if (menuEl.matches(':popover-open')) {
        menuEl.hidePopover();
      }
    } catch {
      // Ignore
    }
    try {
      (menuEl as HTMLElement & { showPopover: (options?: { source?: Element }) => void }).showPopover({
        source: trigger,
      });
    } catch {
      menuEl.showPopover();
    }
    menuOpen.value = true;
    await nextTick();
    positionFallbackMenu(trigger);
    if (fromKeyboard) {
      getMenuItems()[0]?.focus({ preventScroll: true });
    }
  } else {
    menuOpen.value = true;
    await nextTick();
    positionFallbackMenu(trigger);
    if (fromKeyboard) {
      getMenuItems()[0]?.focus({ preventScroll: true });
    }
  }
}

function handleMoreButtonClick(conv: Conversation, event: MouseEvent): void {
  const trigger = event.currentTarget as HTMLButtonElement | null;
  if (!trigger) return;
  const fromKeyboard = event.detail === 0;
  void openActionMenu(conv, trigger, fromKeyboard);
}

function handleMoreButtonKeydown(conv: Conversation, event: KeyboardEvent): void {
  const trigger = event.currentTarget as HTMLButtonElement | null;
  if (!trigger) return;
  if (event.key === 'ArrowDown') {
    event.preventDefault();
    if (menuOpen.value && menuTargetConv.value?.id === conv.id) {
      getMenuItems()[0]?.focus({ preventScroll: true });
    } else {
      void openActionMenu(conv, trigger, true);
    }
  } else if (event.key === 'Escape' && menuOpen.value && menuTargetConv.value?.id === conv.id) {
    event.preventDefault();
    closeActionMenu(true);
  }
}

function handleActionMenuToggle(event: Event): void {
  const toggleEvent = event as Event & { newState?: string };
  if (toggleEvent.newState === 'open') {
    menuOpen.value = true;
    if (lastMenuTriggerEl) {
      positionFallbackMenu(lastMenuTriggerEl);
    }
    if (pendingKeyboardEnter) {
      pendingKeyboardEnter = false;
      getMenuItems()[0]?.focus({ preventScroll: true });
    }
  } else if (toggleEvent.newState === 'closed') {
    const shouldRestore = !suppressRestoreFocus;
    suppressRestoreFocus = false;
    menuOpen.value = false;
    forkSubmenuOpen.value = false;
    menuTargetConv.value = null;
    pendingKeyboardEnter = false;
    clearExplicitAnchor();
    if (shouldRestore && lastMenuTriggerEl) {
      lastMenuTriggerEl.focus();
    }
  }
}

function handleMenuKeydown(event: KeyboardEvent): void {
  const items = getMenuItems();
  if (event.key === 'Escape') {
    event.preventDefault();
    event.stopPropagation();
    closeActionMenu(true);
    return;
  }
  if (event.key === 'Tab') {
    closeActionMenu(false);
    return;
  }
  if (items.length === 0) return;

  const currentIdx = items.indexOf(document.activeElement as HTMLButtonElement);
  if (event.key === 'ArrowDown') {
    event.preventDefault();
    const next = currentIdx < 0 ? 0 : (currentIdx + 1) % items.length;
    items[next].focus({ preventScroll: true });
  } else if (event.key === 'ArrowUp') {
    event.preventDefault();
    const prev = currentIdx <= 0 ? items.length - 1 : currentIdx - 1;
    items[prev].focus({ preventScroll: true });
  } else if (event.key === 'Home') {
    event.preventDefault();
    items[0].focus({ preventScroll: true });
  } else if (event.key === 'End') {
    event.preventDefault();
    items[items.length - 1].focus({ preventScroll: true });
  }
}

function handleDocumentPointerDown(event: PointerEvent): void {
  if (!menuOpen.value || supportsNativePopover) return;
  const target = event.target as Node | null;
  if (!target) return;
  if (actionMenuRef.value?.contains(target) || lastMenuTriggerEl?.contains(target)) {
    return;
  }
  closeActionMenu(false);
}

function handleDocumentFocusIn(event: FocusEvent): void {
  if (!menuOpen.value) return;
  const target = event.target as Node | null;
  if (!target) return;
  if (actionMenuRef.value?.contains(target) || lastMenuTriggerEl?.contains(target)) {
    return;
  }
  closeActionMenu(false);
}

onMounted(() => {
  document.addEventListener('pointerdown', handleDocumentPointerDown);
  document.addEventListener('focusin', handleDocumentFocusIn);
});

onBeforeUnmount(() => {
  clearExplicitAnchor();
  document.removeEventListener('pointerdown', handleDocumentPointerDown);
  document.removeEventListener('focusin', handleDocumentFocusIn);
});

async function handleForkFromMenu(): Promise<void> {
  const target = menuTargetConv.value;
  if (!target || conversationStore.forking) return;
  closeActionMenu(false);
  const forked = await conversationStore.forkConversationById(target.id);
  if (forked) {
    emit('select-conversation', forked.id);
  }
}

async function handleForkToMode(targetMode: 'chat' | 'task' | 'ppt'): Promise<void> {
  const target = menuTargetConv.value;
  if (!target || conversationStore.forking) return;
  closeActionMenu(false);
  const created =
    targetMode === 'chat'
      ? await conversationStore.forkConversationById(target.id)
      : await conversationStore.promoteConversationById(target.id, { targetMode });
  if (created) {
    emit('select-conversation', created.id);
  }
}

function handleDeleteFromMenu(): void {
  const target = menuTargetConv.value;
  if (!target) return;
  closeActionMenu(false);
  openDeleteDialog(target);
}

async function toggleSearch(): Promise<void> {
  searchOpen.value = !searchOpen.value;
  if (searchOpen.value) {
    await nextTick();
    searchInputRef.value?.focus();
  } else {
    searchQuery.value = '';
  }
}

function openDeleteDialog(conv: Conversation): void {
  pendingDeleteConv.value = conv;
  deleteError.value = null;
  const dialog = deleteDialogRef.value;
  if (dialog && typeof dialog.showModal === 'function' && !dialog.open) {
    dialog.showModal();
  }
}

function closeDeleteDialog(): void {
  const dialog = deleteDialogRef.value;
  if (dialog && dialog.open && typeof dialog.close === 'function') {
    dialog.close('cancel');
  } else {
    pendingDeleteConv.value = null;
    deleteError.value = null;
  }
}

function handleDialogClose(): void {
  const dialog = deleteDialogRef.value;
  if (dialog) {
    dialog.returnValue = '';
  }
  pendingDeleteConv.value = null;
  deleteError.value = null;
}

function isPointerOutsideDialog(event: PointerEvent, dialog: HTMLDialogElement): boolean {
  const rect = dialog.getBoundingClientRect();
  return (
    event.clientX < rect.left ||
    event.clientX > rect.right ||
    event.clientY < rect.top ||
    event.clientY > rect.bottom
  );
}

function handleDialogPointerDown(event: PointerEvent): void {
  const dialog = deleteDialogRef.value;
  if (!dialog || 'closedBy' in HTMLDialogElement.prototype) return;
  backdropPressedOutside = isPointerOutsideDialog(event, dialog);
}

function handleDialogPointerUp(event: PointerEvent): void {
  const dialog = deleteDialogRef.value;
  if (!dialog || 'closedBy' in HTMLDialogElement.prototype) return;
  if (backdropPressedOutside && isPointerOutsideDialog(event, dialog) && !isDeleting.value) {
    closeDeleteDialog();
  }
  backdropPressedOutside = false;
}

async function confirmDeleteConversation(): Promise<void> {
  const target = pendingDeleteConv.value;
  if (!target || isDeleting.value) return;

  deleteError.value = null;
  const wasActive = conversationStore.activeConversationId === target.id;
  const ok = await conversationStore.deleteConversation(target.id);
  if (ok) {
    closeDeleteDialog();
    emit('deleted-conversation', { id: target.id, wasActive });
  } else {
    deleteError.value = conversationStore.error || '删除会话失败，请稍后重试';
  }
}

function getBucketLabel(conv: Conversation, now: Date): string {
  const raw = conv.lastMessageAt || conv.updatedAt || conv.createdAt;
  if (!raw) return '更早';
  const parsed = new Date(raw);
  if (Number.isNaN(parsed.getTime())) return '更早';

  const startOfToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  const startOfDate = new Date(
    parsed.getFullYear(),
    parsed.getMonth(),
    parsed.getDate(),
  ).getTime();
  const diffDays = Math.floor((startOfToday - startOfDate) / 86_400_000);

  if (diffDays <= 0) return '今天';
  if (diffDays === 1) return '昨天';
  if (diffDays <= 7) return '7 天内';
  if (diffDays <= 30) return '30 天内';
  return '更早';
}

const groupedConversations = computed(() => {
  const q = searchQuery.value.trim().toLowerCase();
  const filtered = q
    ? conversationStore.conversations.filter((c) => c.title.toLowerCase().includes(q))
    : conversationStore.conversations;

  const order = ['今天', '昨天', '7 天内', '30 天内', '更早'];
  const map = new Map<string, Conversation[]>();
  const now = new Date();

  for (const conv of filtered) {
    const label = getBucketLabel(conv, now);
    const list = map.get(label) ?? [];
    list.push(conv);
    map.set(label, list);
  }

  return order
    .filter((label) => (map.get(label)?.length ?? 0) > 0)
    .map((label) => ({
      label,
      items: map.get(label)!,
    }));
});

function modeIcon(mode: AgentMode) {
  switch (mode) {
    case 'task':
      return Layers;
    case 'ppt':
      return Presentation;
    case 'deep_research':
      return Compass;
    default:
      return MessageSquare;
  }
}

function channelBadgeMeta(conv: Conversation): { label: string; className: string } | null {
  const ch = conv.sourceChannel;
  if (!ch || ch === 'web') return null;
  const isGroup = conv.sourceScope === 'group';
  if (ch === 'feishu') {
    return {
      label: isGroup ? '飞书群' : '飞书',
      className: 'bg-sky-500/12 text-sky-700 dark:text-sky-300',
    };
  }
  if (ch === 'qq_bot') {
    return {
      label: isGroup ? 'QQ群' : 'QQ',
      className: 'bg-indigo-500/12 text-indigo-700 dark:text-indigo-300',
    };
  }
  if (ch === 'telegram') {
    return {
      label: isGroup ? 'TG群' : 'TG',
      className: 'bg-cyan-500/12 text-cyan-700 dark:text-cyan-300',
    };
  }
  return null;
}
</script>

<template>
  <aside
    data-testid="sidebar"
    aria-label="会话导航侧边栏"
    class="flex h-full w-68 shrink-0 flex-col border-r wa-sidebar-bg"
  >
    <!-- DeepSeek-style Clean Brand + Search + Collapse Header -->
    <div class="flex h-14 items-center justify-between px-4">
      <div class="flex items-center gap-2.5">
        <BrandLogo size-class="h-8.5 w-8.5 rounded-xl" />
        <span
          class="text-[19px] font-bold tracking-tight"
          style="color: var(--wa-text-primary)"
        >
          Epsilon
        </span>
      </div>

      <div class="flex items-center gap-0.5">
        <button
          type="button"
          data-testid="sidebar-search-toggle"
          :aria-label="searchOpen ? '关闭会话搜索' : '搜索历史会话'"
          :aria-pressed="searchOpen"
          class="inline-flex min-h-8 min-w-8 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
          style="color: var(--wa-text-muted)"
          @click="toggleSearch"
        >
          <Search class="h-4 w-4" aria-hidden="true" />
        </button>

        <button
          type="button"
          aria-label="收起侧边栏"
          class="inline-flex min-h-8 min-w-8 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
          style="color: var(--wa-text-muted)"
          @click="emit('collapse')"
        >
          <PanelLeftClose class="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
    </div>

    <!-- Inline Search Input (toggled on demand) -->
    <div v-if="searchOpen" class="wa-sidebar-search px-3 pb-2 wa-enter">
      <div
        class="flex items-center gap-1.5 rounded-full border px-3 py-1.5 text-xs transition wa-surface focus-within:border-slate-400/50 dark:focus-within:border-slate-500/50"
      >
        <Search class="h-3.5 w-3.5 shrink-0" style="color: var(--wa-text-muted)" aria-hidden="true" />
        <label for="sidebar-conv-search" class="visually-hidden">搜索历史会话</label>
        <input
          id="sidebar-conv-search"
          ref="searchInputRef"
          v-model="searchQuery"
          data-testid="sidebar-search-input"
          type="search"
          placeholder="搜索会话标题…"
          class="min-w-0 flex-1 bg-transparent text-xs outline-none"
          style="color: var(--wa-text-primary)"
        />
        <button
          v-if="searchQuery"
          type="button"
          aria-label="清空搜索"
          class="rounded-full p-0.5 hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
          style="color: var(--wa-text-muted)"
          @click="searchQuery = ''"
        >
          <X class="h-3 w-3" aria-hidden="true" />
        </button>
      </div>
    </div>

    <!-- Single Clean Full-Width New Chat Pill (mode chosen inside chat composer) -->
    <div class="px-3 pt-1 pb-2.5">
      <button
        type="button"
        data-testid="new-chat-btn"
        class="flex min-h-9.5 w-full items-center justify-center gap-1.5 rounded-full border px-3.5 py-2 text-[13px] font-medium shadow-2xs transition hover:border-blue-500/35 hover:shadow-xs wa-elevated"
        style="color: var(--wa-text-primary)"
        @click="emit('new-draft', 'chat')"
      >
        <MessageSquarePlus class="h-4 w-4" style="color: var(--wa-brand)" aria-hidden="true" />
        <span>开启新对话</span>
      </button>
    </div>

    <!-- Time-Grouped Conversation History -->
    <nav
      aria-label="历史会话"
      class="mt-0.5 flex-1 overflow-y-auto px-2.5 pb-3"
    >
      <div
        v-if="conversationStore.loadingList && conversationStore.conversations.length === 0"
        class="space-y-2 px-1 py-2"
      >
        <div class="h-9 animate-pulse rounded-xl wa-subtle" />
        <div class="h-9 animate-pulse rounded-xl wa-subtle" />
        <div class="h-9 animate-pulse rounded-xl wa-subtle" />
      </div>

      <div
        v-else-if="conversationStore.conversations.length === 0"
        class="mx-1 mt-4 rounded-xl border border-dashed px-3 py-6 text-center text-xs"
        style="border-color: var(--wa-border); color: var(--wa-text-muted)"
      >
        暂无历史会话，开始一个新对话吧
      </div>

      <div
        v-else-if="groupedConversations.length === 0"
        class="mx-1 mt-4 rounded-xl px-3 py-6 text-center text-xs"
        style="color: var(--wa-text-muted)"
      >
        未找到匹配的会话
      </div>

      <div v-else class="space-y-4">
        <section v-for="group in groupedConversations" :key="group.label">
          <h2
            class="mb-1 px-2.5 text-[11px] font-medium"
            style="color: var(--wa-text-muted)"
          >
            {{ group.label }}
          </h2>

          <ul role="list" class="space-y-0.5">
            <li
              v-for="conv in group.items"
              :key="conv.id"
              class="wa-msg-group group/row relative flex items-center rounded-xl transition"
              :class="
                conv.id === conversationStore.activeConversationId
                  ? ''
                  : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'
              "
              :style="
                conv.id === conversationStore.activeConversationId
                  ? 'background-color: var(--wa-brand-soft)'
                  : undefined
              "
            >
              <button
                type="button"
                :data-testid="`conv-item-${conv.id}`"
                :aria-current="
                  conv.id === conversationStore.activeConversationId ? 'page' : undefined
                "
                class="flex min-h-9 min-w-0 flex-1 items-center gap-2 rounded-xl py-2 pr-1 pl-2.5 text-left text-[13px]"
                :class="
                  conv.id === conversationStore.activeConversationId ? 'font-medium' : ''
                "
                :style="
                  conv.id === conversationStore.activeConversationId
                    ? 'color: var(--wa-brand-text)'
                    : 'color: var(--wa-text-primary)'
                "
                @click="emit('select-conversation', conv.id)"
              >
                <component
                  :is="modeIcon(conv.mode)"
                  class="h-3.5 w-3.5 shrink-0"
                  :class="
                    conv.mode === 'task'
                      ? 'text-emerald-500'
                      : conv.mode === 'ppt'
                        ? 'text-amber-500'
                        : 'opacity-65'
                  "
                  aria-hidden="true"
                />
                <span class="min-w-0 flex-1 truncate">{{ conv.title }}</span>
                <span
                  v-if="channelBadgeMeta(conv)"
                  :data-testid="`conv-channel-badge-${conv.id}`"
                  class="shrink-0 rounded-md px-1.5 py-0.5 text-[10px] font-medium leading-none"
                  :class="channelBadgeMeta(conv)!.className"
                >
                  {{ channelBadgeMeta(conv)!.label }}
                </span>
                <GitFork
                  v-if="conv.parentConversationId != null"
                  class="h-3 w-3 shrink-0 opacity-60"
                  aria-hidden="true"
                />
              </button>

              <button
                type="button"
                :data-testid="`conv-more-btn-${conv.id}`"
                aria-haspopup="menu"
                aria-controls="sidebar-conv-action-menu"
                :aria-expanded="menuOpen && menuTargetConv?.id === conv.id"
                :aria-label="`更多操作：${conv.title}`"
                title="更多操作"
                class="wa-msg-hover-actions mr-1 inline-flex min-h-7 min-w-7 shrink-0 items-center justify-center rounded-lg p-1 transition hover:bg-black/[0.06] dark:hover:bg-white/[0.08]"
                :class="
                  menuOpen && menuTargetConv?.id === conv.id
                    ? '!opacity-100 bg-black/[0.06] dark:bg-white/[0.08]'
                    : ''
                "
                style="color: var(--wa-text-muted)"
                @click.stop="handleMoreButtonClick(conv, $event)"
                @keydown="handleMoreButtonKeydown(conv, $event)"
              >
                <MoreHorizontal class="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </li>
          </ul>
        </section>
      </div>
    </nav>

    <!-- Shared Native Popover Action Menu (Popover API + @supports-gated Anchor Positioning) -->
    <div
      id="sidebar-conv-action-menu"
      ref="actionMenuRef"
      popover="auto"
      data-testid="conv-action-menu"
      :hidden="!supportsNativePopover && !menuOpen"
      class="wa-action-menu-popover z-50 border shadow-lg wa-elevated"
      :style="supportsAnchorPositioning ? undefined : fallbackMenuStyle"
      @toggle="handleActionMenuToggle"
    >
      <div
        ref="actionMenuListRef"
        role="menu"
        aria-label="会话操作菜单"
        class="flex flex-col gap-0.5 p-1.5"
        @keydown="handleMenuKeydown"
      >
        <template v-if="menuTargetConv?.mode === 'chat'">
          <div
            class="relative"
            @mouseenter="forkSubmenuOpen = true"
            @mouseleave="forkSubmenuOpen = false"
          >
            <button
              type="button"
              role="menuitem"
              data-testid="menu-fork-conv-btn"
              aria-haspopup="menu"
              :aria-expanded="forkSubmenuOpen"
              :disabled="conversationStore.forking"
              class="flex min-h-8 w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs font-medium transition hover:bg-black/[0.05] focus-visible:bg-black/[0.05] disabled:cursor-not-allowed disabled:opacity-50 dark:hover:bg-white/[0.06] dark:focus-visible:bg-white/[0.06]"
              style="color: var(--wa-text-primary)"
              @click="forkSubmenuOpen = !forkSubmenuOpen"
              @keydown.arrow-right.prevent="forkSubmenuOpen = true"
              @keydown.arrow-left.prevent="forkSubmenuOpen = false"
            >
              <span class="inline-flex items-center gap-2">
                <span
                  class="inline-flex h-4 w-4 shrink-0 items-center justify-center"
                  style="color: var(--wa-text-secondary)"
                  aria-hidden="true"
                >
                  <Loader2 v-if="conversationStore.forking" class="h-3.5 w-3.5 animate-spin" />
                  <GitFork v-else class="h-3.5 w-3.5" />
                </span>
                <span>分叉会话</span>
              </span>
              <ChevronRight
                class="h-3.5 w-3.5 shrink-0 opacity-60 transition-transform"
                :class="forkSubmenuOpen ? 'rotate-90 sm:rotate-0' : ''"
                aria-hidden="true"
              />
            </button>

            <div
              v-if="forkSubmenuOpen"
              data-testid="menu-fork-submenu"
              role="menu"
              aria-label="选择分叉目标模式"
              class="mt-0.5 pl-2 sm:absolute sm:top-0 sm:left-full sm:z-10 sm:mt-0 sm:pl-1.5"
            >
              <div
                class="flex min-w-38 flex-col gap-0.5 rounded-xl border p-1.5 shadow-lg wa-elevated"
                style="border-color: var(--wa-border)"
              >
                <button
                  type="button"
                  role="menuitem"
                  data-testid="menu-fork-chat-btn"
                  :disabled="conversationStore.forking"
                  class="flex min-h-8 w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs font-medium transition hover:bg-black/[0.05] focus-visible:bg-black/[0.05] disabled:opacity-50 dark:hover:bg-white/[0.06]"
                  style="color: var(--wa-text-primary)"
                  @click="handleForkToMode('chat')"
                >
                  <MessageSquare class="h-3.5 w-3.5 shrink-0 opacity-70" aria-hidden="true" />
                  <span>继续对话</span>
                </button>

                <button
                  type="button"
                  role="menuitem"
                  data-testid="menu-fork-task-btn"
                  :disabled="conversationStore.forking"
                  class="flex min-h-8 w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs font-medium transition hover:bg-black/[0.05] focus-visible:bg-black/[0.05] disabled:opacity-50 dark:hover:bg-white/[0.06]"
                  style="color: var(--wa-text-primary)"
                  @click="handleForkToMode('task')"
                >
                  <Layers class="h-3.5 w-3.5 shrink-0 text-emerald-500" aria-hidden="true" />
                  <span>工作模式（Task）</span>
                </button>

                <button
                  type="button"
                  role="menuitem"
                  data-testid="menu-fork-ppt-btn"
                  :disabled="conversationStore.forking"
                  class="flex min-h-8 w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs font-medium transition hover:bg-black/[0.05] focus-visible:bg-black/[0.05] disabled:opacity-50 dark:hover:bg-white/[0.06]"
                  style="color: var(--wa-text-primary)"
                  @click="handleForkToMode('ppt')"
                >
                  <Presentation class="h-3.5 w-3.5 shrink-0 text-amber-500" aria-hidden="true" />
                  <span>PPT 生成</span>
                </button>
              </div>
            </div>
          </div>

          <hr class="my-0.5 border-0 border-t" style="border-color: var(--wa-border)" />
        </template>

        <template v-else-if="menuTargetConv?.mode !== 'task'">
          <button
            type="button"
            role="menuitem"
            data-testid="menu-fork-conv-btn"
            :disabled="conversationStore.forking"
            class="flex min-h-8 w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs font-medium transition hover:bg-black/[0.05] focus-visible:bg-black/[0.05] disabled:cursor-not-allowed disabled:opacity-50 dark:hover:bg-white/[0.06] dark:focus-visible:bg-white/[0.06]"
            style="color: var(--wa-text-primary)"
            @click="handleForkFromMenu"
          >
            <span
              class="inline-flex h-4 w-4 shrink-0 items-center justify-center"
              style="color: var(--wa-text-secondary)"
              aria-hidden="true"
            >
              <Loader2 v-if="conversationStore.forking" class="h-3.5 w-3.5 animate-spin" />
              <GitFork v-else class="h-3.5 w-3.5" />
            </span>
            <span>分叉会话</span>
          </button>

          <hr class="my-0.5 border-0 border-t" style="border-color: var(--wa-border)" />
        </template>

        <button
          type="button"
          role="menuitem"
          data-testid="menu-delete-conv-btn"
          class="flex min-h-8 w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs font-medium text-red-600 transition hover:bg-red-500/10 focus-visible:bg-red-500/10 dark:text-red-400"
          @click="handleDeleteFromMenu"
        >
          <span
            class="inline-flex h-4 w-4 shrink-0 items-center justify-center"
            aria-hidden="true"
          >
            <Trash2 class="h-3.5 w-3.5" />
          </span>
          <span>删除会话</span>
        </button>
      </div>
    </div>

    <!-- Clean Borderless User Footer -->
    <div class="border-t px-2.5 py-2.5" style="border-color: var(--wa-border)">
      <div class="flex items-center justify-between gap-1.5">
        <button
          type="button"
          data-testid="profile-entry-btn"
          aria-label="打开个人主页"
          title="个人主页"
          class="flex min-h-9 min-w-0 flex-1 items-center gap-2.5 rounded-xl px-2 py-1 text-left transition hover:bg-black/[0.04] dark:hover:bg-white/[0.05]"
          @click="emit('open-profile')"
        >
          <span
            class="flex h-7 w-7 shrink-0 items-center justify-center overflow-hidden rounded-full text-xs font-bold text-white"
            style="background-color: var(--wa-brand)"
            aria-hidden="true"
          >
            <img
              v-if="authStore.user?.avatarUrl"
              :src="authStore.user.avatarUrl"
              alt=""
              class="h-full w-full object-cover"
            />
            <template v-else>{{ userInitial }}</template>
          </span>
          <div class="min-w-0 flex-1">
            <p class="truncate text-[13px] font-medium" style="color: var(--wa-text-primary)">
              {{ userDisplayName }}
            </p>
            <p
              v-if="authStore.user?.email"
              data-testid="sidebar-user-email"
              class="truncate text-[11px]"
              style="color: var(--wa-text-muted)"
            >
              {{ authStore.user.email }}
            </p>
          </div>
        </button>
      </div>
    </div>

    <!-- Native Modal Confirmation Dialog for Conversation Deletion -->
    <dialog
      ref="deleteDialogRef"
      data-testid="delete-conv-dialog"
      aria-labelledby="delete-conv-title"
      closedby="any"
      class="m-auto w-[min(92vw,24rem)] rounded-2xl border p-0 shadow-2xl wa-elevated"
      @close="handleDialogClose"
      @pointerdown="handleDialogPointerDown"
      @pointerup="handleDialogPointerUp"
    >
      <div v-if="pendingDeleteConv" class="space-y-4 p-5">
        <div class="space-y-1.5">
          <h1
            id="delete-conv-title"
            class="text-base font-semibold"
            style="color: var(--wa-text-primary)"
          >
            删除该会话？
          </h1>
          <p class="text-xs leading-relaxed" style="color: var(--wa-text-secondary)">
            将删除「<span class="font-medium" style="color: var(--wa-text-primary)">{{ pendingDeleteConv.title }}</span>」，删除后该会话将不再出现在左侧历史列表中。
          </p>
        </div>

        <p
          v-if="deleteError"
          role="alert"
          data-testid="delete-conv-error"
          class="rounded-xl bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400"
        >
          {{ deleteError }}
        </p>

        <div class="flex items-center justify-end gap-2 pt-1">
          <button
            type="button"
            autofocus
            data-testid="delete-conv-cancel-btn"
            :disabled="isDeleting"
            class="inline-flex min-h-9 items-center justify-center rounded-xl border px-4 py-1.5 text-xs font-medium transition hover:bg-black/[0.04] disabled:opacity-50 dark:hover:bg-white/[0.05] wa-surface"
            style="color: var(--wa-text-primary)"
            @click="closeDeleteDialog"
          >
            取消
          </button>
          <button
            type="button"
            data-testid="delete-conv-confirm-btn"
            :disabled="isDeleting"
            class="inline-flex min-h-9 items-center justify-center gap-1.5 rounded-xl bg-red-600 px-4 py-1.5 text-xs font-semibold text-white transition hover:bg-red-700 disabled:opacity-50"
            @click="confirmDeleteConversation"
          >
            <Loader2 v-if="isDeleting" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
            <span>确认删除</span>
          </button>
        </div>
      </div>
    </dialog>
  </aside>
</template>
