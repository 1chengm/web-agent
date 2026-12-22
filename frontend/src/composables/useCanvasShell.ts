import { ref } from 'vue';

const SPLIT_STORAGE_KEY = 'wa:canvas-chat-ratio';
const DEFAULT_CHAT_RATIO = 40;
export const MIN_CHAT_RATIO = 26;
export const MAX_CHAT_RATIO = 58;

function readInitialRatio(): number {
  if (typeof window === 'undefined') return DEFAULT_CHAT_RATIO;
  try {
    const raw = window.localStorage.getItem(SPLIT_STORAGE_KEY);
    if (!raw) return DEFAULT_CHAT_RATIO;
    const parsed = Number(raw);
    if (Number.isFinite(parsed) && parsed >= MIN_CHAT_RATIO && parsed <= MAX_CHAT_RATIO) {
      return parsed;
    }
  } catch {
    // Ignore storage read errors in restricted environments
  }
  return DEFAULT_CHAT_RATIO;
}

const chatPaneRatio = ref<number>(readInitialRatio());
const isCanvasFullscreen = ref<boolean>(false);
const isResizingSplit = ref<boolean>(false);

export function useCanvasShell() {
  function setChatPaneRatio(next: number, persist = true): void {
    const clamped = Math.min(MAX_CHAT_RATIO, Math.max(MIN_CHAT_RATIO, Math.round(next * 10) / 10));
    chatPaneRatio.value = clamped;
    if (persist && typeof window !== 'undefined') {
      try {
        window.localStorage.setItem(SPLIT_STORAGE_KEY, String(clamped));
      } catch {
        // Ignore storage write errors
      }
    }
  }

  function resetChatPaneRatio(): void {
    setChatPaneRatio(DEFAULT_CHAT_RATIO, true);
  }

  function setCanvasFullscreen(next: boolean): void {
    isCanvasFullscreen.value = next;
  }

  function toggleCanvasFullscreen(): void {
    isCanvasFullscreen.value = !isCanvasFullscreen.value;
  }

  function setResizingSplit(active: boolean): void {
    isResizingSplit.value = active;
  }

  function resetShellState(): void {
    isCanvasFullscreen.value = false;
    isResizingSplit.value = false;
    chatPaneRatio.value = DEFAULT_CHAT_RATIO;
  }

  return {
    chatPaneRatio,
    isCanvasFullscreen,
    isResizingSplit,
    setChatPaneRatio,
    resetChatPaneRatio,
    setCanvasFullscreen,
    toggleCanvasFullscreen,
    setResizingSplit,
    resetShellState,
  };
}
