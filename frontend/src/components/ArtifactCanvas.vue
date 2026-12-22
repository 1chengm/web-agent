<script setup lang="ts">
import { computed } from 'vue';
import { AppWindow, Files } from 'lucide-vue-next';
import { useCanvasShell } from '@/composables/useCanvasShell';
import { useConversationStore } from '@/stores/conversation';
import { useFileArtifactStore } from '@/stores/fileArtifact';
import { usePptStore } from '@/stores/ppt';
import { useSiteStore } from '@/stores/site';
import FileArtifactCanvas from './FileArtifactCanvas.vue';
import PptCanvas from './ppt/PptCanvas.vue';
import WebAppCanvas from './WebAppCanvas.vue';

const conversationStore = useConversationStore();
const siteStore = useSiteStore();
const fileArtifactStore = useFileArtifactStore();
const pptStore = usePptStore();
const { isCanvasFullscreen } = useCanvasShell();

const hasWebApp = computed(
  () =>
    siteStore.site !== null &&
    (siteStore.activePreviewVersion !== null ||
      siteStore.site.previewVersion !== null ||
      siteStore.versions.length > 0),
);

const hasFiles = computed(() => fileArtifactStore.hasFiles);

const activeCanvasKind = computed<'ppt' | 'web_app' | 'files'>(() => {
  if (conversationStore.isPptMode) return 'ppt';
  if (pptStore.isCanvasOpen && !siteStore.isCanvasOpen && !fileArtifactStore.isCanvasOpen) {
    return 'ppt';
  }
  if (hasFiles.value && hasWebApp.value) {
    return fileArtifactStore.preferredTaskView === 'files' ? 'files' : 'web_app';
  }
  if (fileArtifactStore.isCanvasOpen || (hasFiles.value && !siteStore.isCanvasOpen)) {
    return 'files';
  }
  return 'web_app';
});

const showTaskDualSwitcher = computed(
  () => activeCanvasKind.value !== 'ppt' && hasWebApp.value && hasFiles.value,
);

function switchTaskCanvas(view: 'web_app' | 'files'): void {
  fileArtifactStore.setPreferredTaskView(view);
  if (view === 'files') {
    fileArtifactStore.toggleCanvas(true);
  } else {
    siteStore.toggleCanvas(true);
  }
}
</script>

<template>
  <div
    class="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden wa-canvas-frame"
    :class="isCanvasFullscreen ? 'rounded-none border-0' : 'lg:rounded-2xl lg:border'"
  >
    <PptCanvas v-if="activeCanvasKind === 'ppt'" />
    <div v-else class="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden">
      <!-- Sleek Compact Dual-Artifact Switcher Pill (shown only when both WebApp & Workspace Files exist) -->
      <div
        v-if="showTaskDualSwitcher"
        data-testid="task-canvas-dual-switcher"
        role="tablist"
        aria-label="产物视图切换"
        class="flex shrink-0 items-center justify-between gap-2 border-b px-3 py-1.5 wa-subtle"
        style="border-color: var(--wa-border)"
      >
        <div
          class="inline-flex items-center gap-0.5 rounded-lg border p-0.5 wa-surface"
          style="border-color: var(--wa-border)"
        >
          <button
            type="button"
            role="tab"
            data-testid="switch-task-webapp-btn"
            :aria-selected="activeCanvasKind === 'web_app'"
            :aria-pressed="activeCanvasKind === 'web_app'"
            class="inline-flex min-h-6 items-center gap-1.5 rounded-md px-2.5 py-0.5 text-xs font-medium transition"
            :class="activeCanvasKind === 'web_app' ? 'wa-elevated shadow-2xs' : 'opacity-75 hover:opacity-100'"
            :style="
              activeCanvasKind === 'web_app'
                ? 'background-color: var(--wa-brand-soft); color: var(--wa-brand-text)'
                : 'color: var(--wa-text-secondary)'
            "
            @click="switchTaskCanvas('web_app')"
          >
            <AppWindow class="h-3.5 w-3.5" aria-hidden="true" />
            <span>网页应用</span>
          </button>

          <button
            type="button"
            role="tab"
            data-testid="switch-task-files-btn"
            :aria-selected="activeCanvasKind === 'files'"
            :aria-pressed="activeCanvasKind === 'files'"
            class="inline-flex min-h-6 items-center gap-1.5 rounded-md px-2.5 py-0.5 text-xs font-medium transition"
            :class="activeCanvasKind === 'files' ? 'wa-elevated shadow-2xs' : 'opacity-75 hover:opacity-100'"
            :style="
              activeCanvasKind === 'files'
                ? 'background-color: var(--wa-brand-soft); color: var(--wa-brand-text)'
                : 'color: var(--wa-text-secondary)'
            "
            @click="switchTaskCanvas('files')"
          >
            <Files class="h-3.5 w-3.5" aria-hidden="true" />
            <span>工作区文件</span>
            <span
              class="rounded-full px-1.5 py-0 font-mono text-[10px] leading-4"
              style="background-color: color-mix(in oklab, var(--wa-brand) 14%, transparent)"
            >
              {{ fileArtifactStore.files.length }}
            </span>
          </button>
        </div>

        <span
          class="hidden text-[11px] sm:inline"
          style="color: var(--wa-text-muted)"
        >
          同一工作区双产物随时切换
        </span>
      </div>

      <FileArtifactCanvas v-if="activeCanvasKind === 'files'" />
      <WebAppCanvas v-else />
    </div>
  </div>
</template>
