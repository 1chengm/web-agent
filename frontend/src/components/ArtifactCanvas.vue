<script setup lang="ts">
import { computed } from 'vue';
import { AppWindow, Files } from 'lucide-vue-next';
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
  <PptCanvas v-if="activeCanvasKind === 'ppt'" />
  <div v-else class="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden">
    <!-- Dual-Artifact Switcher when a Task conversation produces both WebApp and Workspace Files -->
    <div
      v-if="showTaskDualSwitcher"
      data-testid="task-canvas-dual-switcher"
      class="flex shrink-0 items-center gap-1.5 border-b px-3 py-1.5 wa-subtle"
      style="border-color: var(--wa-border)"
    >
      <button
        type="button"
        data-testid="switch-task-webapp-btn"
        :aria-pressed="activeCanvasKind === 'web_app'"
        class="inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium transition"
        :class="activeCanvasKind === 'web_app' ? 'wa-elevated shadow-2xs' : ''"
        :style="
          activeCanvasKind === 'web_app'
            ? 'color: var(--wa-brand-text)'
            : 'color: var(--wa-text-secondary)'
        "
        @click="switchTaskCanvas('web_app')"
      >
        <AppWindow class="h-3.5 w-3.5" aria-hidden="true" />
        <span>网页应用预览</span>
      </button>

      <button
        type="button"
        data-testid="switch-task-files-btn"
        :aria-pressed="activeCanvasKind === 'files'"
        class="inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium transition"
        :class="activeCanvasKind === 'files' ? 'wa-elevated shadow-2xs' : ''"
        :style="
          activeCanvasKind === 'files'
            ? 'color: var(--wa-brand-text)'
            : 'color: var(--wa-text-secondary)'
        "
        @click="switchTaskCanvas('files')"
      >
        <Files class="h-3.5 w-3.5" aria-hidden="true" />
        <span>工作区文件 ({{ fileArtifactStore.files.length }})</span>
      </button>
    </div>

    <FileArtifactCanvas v-if="activeCanvasKind === 'files'" />
    <WebAppCanvas v-else />
  </div>
</template>
