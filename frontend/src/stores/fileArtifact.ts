import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import type { WorkspaceFileArtifact } from '@/types/conversation';
import type { ArtifactBlock } from '@/types/message';
import type { ArtifactUpdatePayload } from '@/types/sse';

export type TaskCanvasView = 'files' | 'web_app';

function inferExtension(filename: string): string {
  const idx = filename.lastIndexOf('.');
  if (idx < 0 || idx === filename.length - 1) return '';
  return filename.slice(idx + 1).toLowerCase();
}

function inferPreviewMode(ext: string): string {
  const lower = ext.toLowerCase();
  if (['png', 'jpg', 'jpeg', 'gif', 'webp'].includes(lower)) return 'image';
  if (lower === 'pdf') return 'pdf';
  if (lower === 'md' || lower === 'markdown') return 'markdown';
  if (lower === 'csv' || lower === 'tsv') return 'table';
  if (lower === 'html' || lower === 'htm') return 'html';
  if (lower === 'svg') return 'svg';
  if (
    ['txt', 'json', 'py', 'js', 'ts', 'tsx', 'jsx', 'vue', 'xml', 'yaml', 'yml', 'sql', 'sh', 'css', 'log'].includes(
      lower,
    )
  ) {
    return 'code';
  }
  return 'download';
}

export const useFileArtifactStore = defineStore('fileArtifact', () => {
  const files = ref<WorkspaceFileArtifact[]>([]);
  const activeArtifactId = ref<number | null>(null);
  const isCanvasOpen = ref(false);
  const preferredTaskView = ref<TaskCanvasView>('files');

  const hasFiles = computed(() => files.value.length > 0);
  const activeFile = computed<WorkspaceFileArtifact | null>(() => {
    if (files.value.length === 0) return null;
    if (activeArtifactId.value != null) {
      const found = files.value.find((f) => f.artifactId === activeArtifactId.value);
      if (found) return found;
    }
    return files.value[files.value.length - 1] ?? null;
  });

  function upsertFile(item: WorkspaceFileArtifact): void {
    const idx = files.value.findIndex((f) => f.artifactId === item.artifactId);
    if (idx >= 0) {
      files.value[idx] = { ...files.value[idx], ...item };
    } else {
      files.value.push(item);
    }
  }

  function hydrateFromConversation(
    workspaceFiles: WorkspaceFileArtifact[] | null | undefined,
    openByDefault: boolean,
  ): void {
    resetCanvas();
    const list = Array.isArray(workspaceFiles) ? workspaceFiles : [];
    if (list.length === 0) return;
    files.value = [...list];
    activeArtifactId.value = list[list.length - 1]?.artifactId ?? null;
    if (openByDefault) {
      isCanvasOpen.value = true;
      preferredTaskView.value = 'files';
    }
  }

  function onArtifactReady(payload: ArtifactUpdatePayload): void {
    if (!payload.artifactId || payload.artifactId <= 0) return;
    const filename =
      (typeof payload.meta?.filename === 'string' && payload.meta.filename.trim()) ||
      (payload.title && payload.title.trim()) ||
      `file-${payload.artifactId}`;
    const ext =
      (typeof payload.meta?.extension === 'string' && payload.meta.extension.trim()) ||
      inferExtension(filename);
    const previewMode =
      (typeof payload.meta?.previewMode === 'string' && payload.meta.previewMode.trim()) ||
      inferPreviewMode(ext);

    upsertFile({
      artifactId: payload.artifactId,
      title: payload.title ?? filename,
      filename,
      sourcePath: typeof payload.meta?.sourcePath === 'string' ? payload.meta.sourcePath : null,
      contentType: typeof payload.meta?.contentType === 'string' ? payload.meta.contentType : null,
      sizeBytes: typeof payload.meta?.sizeBytes === 'number' ? payload.meta.sizeBytes : null,
      extension: ext,
      previewMode,
      description: typeof payload.meta?.description === 'string' ? payload.meta.description : null,
      previewUrl: payload.previewUrl ?? `/api/artifacts/${payload.artifactId}/raw`,
      downloadUrl: payload.downloadUrl ?? `/api/artifacts/${payload.artifactId}/download`,
      createdAt: new Date().toISOString(),
    });
    activeArtifactId.value = payload.artifactId;
    isCanvasOpen.value = true;
    preferredTaskView.value = 'files';
  }

  function openFromBlock(block: ArtifactBlock): void {
    if (!block.artifactId || block.artifactId <= 0) return;
    const existing = files.value.find((f) => f.artifactId === block.artifactId);
    if (!existing) {
      const meta = block.meta ?? {};
      const filename =
        (typeof meta.filename === 'string' && meta.filename.trim()) ||
        (block.title && block.title.trim()) ||
        `file-${block.artifactId}`;
      const ext =
        (typeof meta.extension === 'string' && meta.extension.trim()) ||
        inferExtension(filename);
      const previewMode =
        (typeof meta.previewMode === 'string' && meta.previewMode.trim()) ||
        inferPreviewMode(ext);
      upsertFile({
        artifactId: block.artifactId,
        title: block.title ?? filename,
        filename,
        sourcePath: typeof meta.sourcePath === 'string' ? meta.sourcePath : null,
        contentType: typeof meta.contentType === 'string' ? meta.contentType : null,
        sizeBytes: typeof meta.sizeBytes === 'number' ? meta.sizeBytes : null,
        extension: ext,
        previewMode,
        description: typeof meta.description === 'string' ? meta.description : null,
        previewUrl: block.previewUrl ?? `/api/artifacts/${block.artifactId}/raw`,
        downloadUrl: block.downloadUrl ?? `/api/artifacts/${block.artifactId}/download`,
      });
    }
    activeArtifactId.value = block.artifactId;
    isCanvasOpen.value = true;
    preferredTaskView.value = 'files';
  }

  function selectFile(artifactId: number, openCanvas = true): void {
    activeArtifactId.value = artifactId;
    if (openCanvas) {
      isCanvasOpen.value = true;
      preferredTaskView.value = 'files';
    }
  }

  function setPreferredTaskView(view: TaskCanvasView): void {
    preferredTaskView.value = view;
  }

  function toggleCanvas(force?: boolean): void {
    const next = force !== undefined ? force : !isCanvasOpen.value;
    isCanvasOpen.value = next;
    if (next) {
      preferredTaskView.value = 'files';
    }
  }

  function resetCanvas(): void {
    files.value = [];
    activeArtifactId.value = null;
    isCanvasOpen.value = false;
    preferredTaskView.value = 'files';
  }

  return {
    files,
    activeArtifactId,
    isCanvasOpen,
    preferredTaskView,
    hasFiles,
    activeFile,
    hydrateFromConversation,
    onArtifactReady,
    openFromBlock,
    selectFile,
    setPreferredTaskView,
    toggleCanvas,
    resetCanvas,
  };
});
