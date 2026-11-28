import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import * as siteApi from '@/api/site';
import type { Conversation } from '@/types/conversation';
import type {
  CanvasTab,
  DeployVersion,
  FileTreeNode,
  LatestArtifactDto,
  SiteInfo,
} from '@/types/site';
import type { ArtifactUpdatePayload } from '@/types/sse';
import {
  buildPreviewUrl,
  buildPublishUrl,
  ensureTrailingSlash,
  parseSiteIdFromUrl,
  parseUserIdFromUrl,
  parseVersionFromUrl,
} from '@/utils/blocks';
import { pickDefaultFilePath } from '@/utils/fileTree';

export const useSiteStore = defineStore('site', () => {
  const isCanvasOpen = ref(false);
  const activeTab = ref<CanvasTab>('preview');
  const site = ref<SiteInfo | null>(null);
  const versions = ref<DeployVersion[]>([]);
  const activePreviewVersion = ref<number | null>(null);
  const activePreviewUrl = ref<string | null>(null);
  const previewRefreshNonce = ref(0);
  const loadingSite = ref(false);
  const publishing = ref(false);
  const rollingBack = ref(false);
  const downloadingSource = ref(false);
  const actionError = ref<string | null>(null);
  const actionSuccess = ref<string | null>(null);

  const fileTreeByVersion = ref<Record<string, FileTreeNode[]>>({});
  const selectedFilePathByVersion = ref<Record<string, string | null>>({});
  const fileContentCache = ref<Record<string, string>>({});
  const loadingFiles = ref(false);
  const loadingFileContent = ref(false);
  const filesError = ref<string | null>(null);
  const fileContentError = ref<string | null>(null);
  const highlightedLine = ref<number | null>(null);

  let canvasNonce = 0;
  let refreshNonce = 0;
  let fileTreeRequestNonce = 0;
  let fileContentRequestNonce = 0;

  function versionKey(siteId: number, version: number): string {
    return `${siteId}:v${version}`;
  }

  function fileKey(siteId: number, version: number, path: string): string {
    return `${siteId}:v${version}:${path}`;
  }

  const currentFileTree = computed<FileTreeNode[]>(() => {
    if (!site.value || activePreviewVersion.value == null) return [];
    return fileTreeByVersion.value[versionKey(site.value.id, activePreviewVersion.value)] ?? [];
  });

  const selectedFilePath = computed<string | null>(() => {
    if (!site.value || activePreviewVersion.value == null) return null;
    return (
      selectedFilePathByVersion.value[
        versionKey(site.value.id, activePreviewVersion.value)
      ] ?? null
    );
  });

  const selectedFileContent = computed<string | null>(() => {
    if (!site.value || activePreviewVersion.value == null || !selectedFilePath.value) {
      return null;
    }
    const key = fileKey(
      site.value.id,
      activePreviewVersion.value,
      selectedFilePath.value,
    );
    return key in fileContentCache.value ? fileContentCache.value[key] : null;
  });

  const publishableVersions = computed(() =>
    [...versions.value]
      .filter((v) => v.status !== 'FAILED' && v.status !== 'PENDING')
      .sort((a, b) => b.version - a.version),
  );

  const latestAvailableVersion = computed<number | null>(() => {
    const candidates: number[] = [];
    for (const v of publishableVersions.value) {
      candidates.push(v.version);
    }
    if (site.value?.previewVersion != null) {
      candidates.push(site.value.previewVersion);
    }
    if (site.value?.currentVersion != null) {
      candidates.push(site.value.currentVersion);
    }
    if (candidates.length === 0) return activePreviewVersion.value;
    return Math.max(...candidates);
  });

  const isViewingLatestVersion = computed<boolean>(() => {
    if (activePreviewVersion.value == null) return false;
    if (latestAvailableVersion.value == null) return true;
    return activePreviewVersion.value >= latestAvailableVersion.value;
  });

  const resolvedPublishUrl = computed(() => {
    if (!site.value || site.value.currentVersion == null) return null;
    if (site.value.publishUrl) return ensureTrailingSlash(site.value.publishUrl);
    const uid =
      site.value.userId ?? parseUserIdFromUrl(activePreviewUrl.value);
    return buildPublishUrl(uid, site.value.id);
  });

  function resetCanvas(): void {
    canvasNonce += 1;
    refreshNonce += 1;
    fileTreeRequestNonce += 1;
    fileContentRequestNonce += 1;
    isCanvasOpen.value = false;
    activeTab.value = 'preview';
    site.value = null;
    versions.value = [];
    activePreviewVersion.value = null;
    activePreviewUrl.value = null;
    previewRefreshNonce.value = 0;
    loadingSite.value = false;
    publishing.value = false;
    rollingBack.value = false;
    downloadingSource.value = false;
    actionError.value = null;
    actionSuccess.value = null;
    fileTreeByVersion.value = {};
    selectedFilePathByVersion.value = {};
    fileContentCache.value = {};
    loadingFiles.value = false;
    loadingFileContent.value = false;
    filesError.value = null;
    fileContentError.value = null;
    highlightedLine.value = null;
  }

  async function refreshSiteAndVersions(siteId: number): Promise<void> {
    const capturedCanvasNonce = canvasNonce;
    const capturedRefreshNonce = ++refreshNonce;
    loadingSite.value = true;
    try {
      const [fetchedSite, fetchedVersions] = await Promise.all([
        siteApi.getSite(siteId),
        siteApi.getSiteVersions(siteId),
      ]);
      if (
        canvasNonce !== capturedCanvasNonce ||
        refreshNonce !== capturedRefreshNonce ||
        site.value?.id !== siteId
      ) {
        return;
      }
      site.value = fetchedSite;
      versions.value = fetchedVersions;
    } catch (err) {
      if (
        canvasNonce !== capturedCanvasNonce ||
        refreshNonce !== capturedRefreshNonce ||
        site.value?.id !== siteId
      ) {
        return;
      }
      actionError.value =
        err instanceof Error ? err.message : '获取站点信息失败';
    } finally {
      if (
        canvasNonce === capturedCanvasNonce &&
        refreshNonce === capturedRefreshNonce &&
        site.value?.id === siteId
      ) {
        loadingSite.value = false;
      }
    }
  }

  function onArtifactReady(
    payload: ArtifactUpdatePayload,
    currentUserId?: number | null,
  ): void {
    const siteId =
      payload.meta?.siteId ?? parseSiteIdFromUrl(payload.previewUrl) ?? site.value?.id;
    const version =
      payload.version ?? parseVersionFromUrl(payload.previewUrl);

    if (siteId == null || version == null) return;

    canvasNonce += 1;
    publishing.value = false;
    rollingBack.value = false;
    filesError.value = null;
    fileContentError.value = null;
    loadingFiles.value = false;
    loadingFileContent.value = false;
    const uid =
      currentUserId ?? site.value?.userId ?? parseUserIdFromUrl(payload.previewUrl);
    const rawUrl =
      payload.previewUrl ?? buildPreviewUrl(uid, siteId, version);
    const normalizedUrl = rawUrl ? ensureTrailingSlash(rawUrl) : null;

    activePreviewVersion.value = version;
    activePreviewUrl.value = normalizedUrl;
    isCanvasOpen.value = true;
    activeTab.value = 'preview';
    actionError.value = null;

    if (!site.value || site.value.id !== siteId) {
      site.value = {
        id: siteId,
        userId: uid ?? undefined,
        title: payload.title || `站点 #${siteId}`,
        currentVersion: null,
        previewVersion: version,
        status: 'READY',
        previewUrl: normalizedUrl,
      };
    } else {
      site.value = {
        ...site.value,
        title: payload.title || site.value.title,
        previewVersion: version,
        status: 'READY',
        previewUrl: normalizedUrl,
      };
    }

    void refreshSiteAndVersions(siteId);
  }

  function hydrateFromConversation(
    conversation: Conversation,
    latestArtifact: LatestArtifactDto | null,
    siteInfo: SiteInfo | null,
    currentUserId?: number | null,
  ): void {
    if (conversation.mode !== 'web_app') {
      resetCanvas();
      return;
    }

    resetCanvas();

    const siteId =
      siteInfo?.id ??
      latestArtifact?.siteId ??
      latestArtifact?.meta?.siteId ??
      parseSiteIdFromUrl(latestArtifact?.previewUrl) ??
      conversation.siteId ??
      null;

    const version =
      latestArtifact?.version ??
      latestArtifact?.meta?.version ??
      siteInfo?.previewVersion ??
      siteInfo?.currentVersion ??
      parseVersionFromUrl(latestArtifact?.previewUrl) ??
      null;

    if (siteInfo) {
      site.value = siteInfo;
    } else if (siteId != null) {
      site.value = {
        id: siteId,
        userId: currentUserId ?? conversation.userId,
        conversationId: conversation.id,
        title: latestArtifact?.title || conversation.title,
        currentVersion: null,
        previewVersion: version,
        status: version != null ? 'READY' : 'EMPTY',
      };
    }

    if (siteId != null && version != null) {
      const uid =
        currentUserId ??
        siteInfo?.userId ??
        conversation.userId ??
        parseUserIdFromUrl(latestArtifact?.previewUrl);
      const rawUrl =
        latestArtifact?.previewUrl ??
        siteInfo?.previewUrl ??
        buildPreviewUrl(uid, siteId, version);
      activePreviewVersion.value = version;
      activePreviewUrl.value = rawUrl ? ensureTrailingSlash(rawUrl) : null;
      isCanvasOpen.value = true;
      activeTab.value = 'preview';
      void refreshSiteAndVersions(siteId);
    }
  }

  async function selectFile(path: string, force = false): Promise<void> {
    if (!site.value || activePreviewVersion.value == null) return;
    const sid = site.value.id;
    const ver = activePreviewVersion.value;
    const vKey = versionKey(sid, ver);
    const fKey = fileKey(sid, ver, path);
    const capturedCanvasNonce = canvasNonce;
    const requestNonce = ++fileContentRequestNonce;

    const isCurrentSelection = (): boolean =>
      canvasNonce === capturedCanvasNonce &&
      fileContentRequestNonce === requestNonce &&
      site.value?.id === sid &&
      activePreviewVersion.value === ver &&
      selectedFilePath.value === path;

    if (selectedFilePathByVersion.value[vKey] !== path) {
      highlightedLine.value = null;
    }

    selectedFilePathByVersion.value = {
      ...selectedFilePathByVersion.value,
      [vKey]: path,
    };

    if (!force && fKey in fileContentCache.value) {
      fileContentError.value = null;
      loadingFileContent.value = false;
      return;
    }

    loadingFileContent.value = true;
    fileContentError.value = null;
    try {
      const result = await siteApi.getSiteFile(sid, ver, path);
      if (canvasNonce !== capturedCanvasNonce || site.value?.id !== sid) {
        return;
      }
      fileContentCache.value = {
        ...fileContentCache.value,
        [fKey]: result.content,
      };
    } catch (err) {
      if (!isCurrentSelection()) return;
      fileContentError.value =
        err instanceof Error ? err.message : '读取文件源码失败';
    } finally {
      if (isCurrentSelection()) {
        loadingFileContent.value = false;
      }
    }
  }

  async function loadFileTree(
    siteId: number,
    version: number,
    force = false,
  ): Promise<void> {
    const vKey = versionKey(siteId, version);
    const capturedCanvasNonce = canvasNonce;
    const requestNonce = ++fileTreeRequestNonce;

    const isCurrentTreeSelection = (): boolean =>
      canvasNonce === capturedCanvasNonce &&
      fileTreeRequestNonce === requestNonce &&
      site.value?.id === siteId &&
      activePreviewVersion.value === version;

    if (!force && vKey in fileTreeByVersion.value) {
      filesError.value = null;
      loadingFiles.value = false;
      const existingSelected = selectedFilePathByVersion.value[vKey];
      const targetPath =
        existingSelected ?? pickDefaultFilePath(fileTreeByVersion.value[vKey]);
      if (targetPath) {
        await selectFile(targetPath);
      } else if (isCurrentTreeSelection()) {
        fileContentError.value = null;
        loadingFileContent.value = false;
      }
      return;
    }

    loadingFiles.value = true;
    filesError.value = null;
    try {
      const tree = await siteApi.getSiteFiles(siteId, version);
      if (canvasNonce !== capturedCanvasNonce || site.value?.id !== siteId) {
        return;
      }
      fileTreeByVersion.value = {
        ...fileTreeByVersion.value,
        [vKey]: tree,
      };
      if (!isCurrentTreeSelection()) return;
      loadingFiles.value = false;

      const existingSelected = selectedFilePathByVersion.value[vKey];
      const targetPath = existingSelected ?? pickDefaultFilePath(tree);
      if (targetPath) {
        await selectFile(targetPath);
      } else if (isCurrentTreeSelection()) {
        fileContentError.value = null;
        loadingFileContent.value = false;
      }
    } catch (err) {
      if (!isCurrentTreeSelection()) return;
      filesError.value =
        err instanceof Error ? err.message : '加载源码文件树失败';
    } finally {
      if (isCurrentTreeSelection()) {
        loadingFiles.value = false;
      }
    }
  }

  async function ensureCodeLoaded(force = false): Promise<void> {
    if (
      activeTab.value !== 'code' ||
      !site.value ||
      activePreviewVersion.value == null
    ) {
      return;
    }
    await loadFileTree(site.value.id, activePreviewVersion.value, force);
  }

  function setActiveTab(tab: CanvasTab): void {
    activeTab.value = tab;
    if (tab === 'code') {
      void ensureCodeLoaded();
    }
  }

  function selectPreviewVersion(
    version: number,
    previewUrl?: string | null,
    userId?: number | null,
    openPreviewTab = true,
  ): void {
    const matchedVersion = versions.value.find((v) => v.version === version);
    const uid =
      userId ??
      site.value?.userId ??
      parseUserIdFromUrl(activePreviewUrl.value) ??
      parseUserIdFromUrl(previewUrl);
    const sid = site.value?.id ?? parseSiteIdFromUrl(previewUrl);

    if (!site.value && sid != null) {
      site.value = {
        id: sid,
        userId: uid ?? undefined,
        title: `站点 #${sid}`,
        currentVersion: null,
        previewVersion: version,
        status: 'READY',
      };
    }

    const rawUrl =
      previewUrl ??
      matchedVersion?.previewUrl ??
      buildPreviewUrl(uid, sid, version);

    const isVersionChanged = activePreviewVersion.value !== version;
    activePreviewVersion.value = version;
    activePreviewUrl.value = rawUrl ? ensureTrailingSlash(rawUrl) : null;
    if (isVersionChanged) {
      filesError.value = null;
      fileContentError.value = null;
      loadingFileContent.value = false;
    }
    isCanvasOpen.value = true;
    if (openPreviewTab) {
      activeTab.value = 'preview';
    } else if (activeTab.value === 'code' && sid != null) {
      void loadFileTree(sid, version);
    }
  }

  async function publishVersion(version?: number | null): Promise<boolean> {
    if (!site.value || publishing.value) return false;
    const targetVersion = version ?? activePreviewVersion.value;
    if (targetVersion == null) return false;

    const siteId = site.value.id;
    const capturedCanvasNonce = canvasNonce;
    const isCurrentCanvas = (): boolean =>
      canvasNonce === capturedCanvasNonce && site.value?.id === siteId;

    publishing.value = true;
    actionError.value = null;
    actionSuccess.value = null;

    try {
      const result = await siteApi.publishSite(siteId, targetVersion);
      if (!isCurrentCanvas() || !site.value) {
        return false;
      }
      site.value = {
        ...site.value,
        currentVersion: result.currentVersion,
        publishUrl: result.publishUrl || site.value.publishUrl,
      };
      actionSuccess.value = `已成功发布 v${result.currentVersion}`;
      await refreshSiteAndVersions(siteId);
      return isCurrentCanvas();
    } catch (err) {
      if (!isCurrentCanvas()) {
        return false;
      }
      actionError.value =
        err instanceof Error ? err.message : '发布失败';
      return false;
    } finally {
      if (isCurrentCanvas()) {
        publishing.value = false;
      }
    }
  }

  async function rollbackToVersion(version: number): Promise<boolean> {
    if (!site.value || rollingBack.value) return false;

    const siteId = site.value.id;
    const capturedCanvasNonce = canvasNonce;
    const isCurrentCanvas = (): boolean =>
      canvasNonce === capturedCanvasNonce && site.value?.id === siteId;

    rollingBack.value = true;
    actionError.value = null;
    actionSuccess.value = null;

    try {
      const result = await siteApi.rollbackSite(siteId, version);
      if (!isCurrentCanvas() || !site.value) {
        return false;
      }
      site.value = {
        ...site.value,
        currentVersion: result.currentVersion,
        publishUrl: result.publishUrl || site.value.publishUrl,
      };
      actionSuccess.value = `已回滚线上版本至 v${result.currentVersion}`;
      await refreshSiteAndVersions(siteId);
      return isCurrentCanvas();
    } catch (err) {
      if (!isCurrentCanvas()) {
        return false;
      }
      actionError.value =
        err instanceof Error ? err.message : '回滚失败';
      return false;
    } finally {
      if (isCurrentCanvas()) {
        rollingBack.value = false;
      }
    }
  }

  async function downloadSourceZip(version?: number | null): Promise<boolean> {
    if (!site.value || downloadingSource.value) return false;
    const targetVersion = version ?? activePreviewVersion.value;
    if (targetVersion == null) return false;

    const siteId = site.value.id;
    const capturedCanvasNonce = canvasNonce;
    const isCurrentCanvas = (): boolean =>
      canvasNonce === capturedCanvasNonce && site.value?.id === siteId;

    downloadingSource.value = true;
    actionError.value = null;
    actionSuccess.value = null;

    try {
      const { blob, filename } = await siteApi.downloadSiteSourceZip(siteId, targetVersion);
      if (!isCurrentCanvas()) return false;

      if (typeof document !== 'undefined' && typeof URL.createObjectURL === 'function') {
        const objectUrl = URL.createObjectURL(blob);
        const anchor = document.createElement('a');
        anchor.href = objectUrl;
        anchor.download = filename;
        anchor.style.display = 'none';
        document.body.appendChild(anchor);
        anchor.click();
        anchor.remove();
        setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
      }
      actionSuccess.value = `已开始下载 v${targetVersion} 项目源码（${filename}）`;
      return true;
    } catch (err) {
      if (!isCurrentCanvas()) return false;
      actionError.value = err instanceof Error ? err.message : '下载源码压缩包失败';
      return false;
    } finally {
      if (isCurrentCanvas()) {
        downloadingSource.value = false;
      }
    }
  }

  function refreshPreview(): void {
    previewRefreshNonce.value += 1;
  }

  function toggleCanvas(open?: boolean): void {
    isCanvasOpen.value = open ?? !isCanvasOpen.value;
  }

  async function jumpToSourceLocation(
    filePath: string,
    line?: number | null,
  ): Promise<void> {
    const normalizedPath = filePath.replace(/\\/g, '/').replace(/^\.\//, '').trim();
    if (!normalizedPath) return;

    isCanvasOpen.value = true;
    activeTab.value = 'code';

    if (site.value && activePreviewVersion.value != null) {
      const vKey = versionKey(site.value.id, activePreviewVersion.value);
      if (!(vKey in fileTreeByVersion.value)) {
        await loadFileTree(site.value.id, activePreviewVersion.value);
      }
      await selectFile(normalizedPath);
    }

    highlightedLine.value =
      typeof line === 'number' && Number.isInteger(line) && line > 0 ? line : null;
  }

  return {
    isCanvasOpen,
    activeTab,
    site,
    versions,
    activePreviewVersion,
    activePreviewUrl,
    previewRefreshNonce,
    loadingSite,
    publishing,
    rollingBack,
    downloadingSource,
    actionError,
    actionSuccess,
    fileTreeByVersion,
    selectedFilePathByVersion,
    fileContentCache,
    loadingFiles,
    loadingFileContent,
    filesError,
    fileContentError,
    highlightedLine,
    currentFileTree,
    selectedFilePath,
    selectedFileContent,
    publishableVersions,
    latestAvailableVersion,
    isViewingLatestVersion,
    resolvedPublishUrl,
    resetCanvas,
    refreshSiteAndVersions,
    onArtifactReady,
    hydrateFromConversation,
    selectFile,
    loadFileTree,
    ensureCodeLoaded,
    setActiveTab,
    selectPreviewVersion,
    publishVersion,
    rollbackToVersion,
    downloadSourceZip,
    refreshPreview,
    toggleCanvas,
    jumpToSourceLocation,
  };
});
