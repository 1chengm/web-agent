import { apiDownloadBlob, apiRequest } from './client';
import type {
  DeployVersion,
  FileTreeNode,
  PublishResult,
  SiteFileContent,
  SiteInfo,
} from '@/types/site';
import { normalizeFileTree } from '@/utils/fileTree';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function unwrapArray<T>(raw: unknown): T[] {
  if (Array.isArray(raw)) return raw as T[];
  if (isRecord(raw)) {
    const list = raw.items ?? raw.records ?? raw.list ?? raw.versions;
    if (Array.isArray(list)) return list as T[];
  }
  return [];
}

export async function listSites(): Promise<SiteInfo[]> {
  const raw = await apiRequest<unknown>('/api/sites');
  return unwrapArray<SiteInfo>(raw);
}

export async function getSite(siteId: number): Promise<SiteInfo> {
  return apiRequest<SiteInfo>(`/api/sites/${siteId}`);
}

export async function getSiteVersions(siteId: number): Promise<DeployVersion[]> {
  const raw = await apiRequest<unknown>(`/api/sites/${siteId}/versions`);
  return unwrapArray<DeployVersion>(raw);
}

export async function getSiteFiles(
  siteId: number,
  version: number,
): Promise<FileTreeNode[]> {
  const raw = await apiRequest<unknown>(
    `/api/sites/${siteId}/files?version=${version}`,
  );
  return normalizeFileTree(raw);
}

export async function getSiteFile(
  siteId: number,
  version: number,
  path: string,
): Promise<SiteFileContent> {
  const raw = await apiRequest<unknown>(
    `/api/sites/${siteId}/files/content?version=${version}&path=${encodeURIComponent(path)}`,
    { acceptText: true },
  );
  if (typeof raw === 'string') {
    return { path, content: raw };
  }
  if (isRecord(raw)) {
    return {
      path: typeof raw.path === 'string' ? raw.path : path,
      content: typeof raw.content === 'string' ? raw.content : String(raw.content ?? ''),
    };
  }
  return { path, content: '' };
}

export async function publishSite(
  siteId: number,
  version?: number | null,
): Promise<PublishResult> {
  const body = version != null ? { version } : {};
  const raw = await apiRequest<Record<string, unknown>>(
    `/api/sites/${siteId}/publish`,
    {
      method: 'POST',
      body,
    },
  );
  return {
    siteId: Number(raw.siteId ?? siteId),
    currentVersion: Number(raw.currentVersion ?? version ?? 1),
    publishUrl: typeof raw.publishUrl === 'string' ? raw.publishUrl : '',
  };
}

export async function rollbackSite(
  siteId: number,
  version: number,
): Promise<PublishResult> {
  const raw = await apiRequest<Record<string, unknown>>(
    `/api/sites/${siteId}/rollback`,
    {
      method: 'POST',
      body: { version },
    },
  );
  return {
    siteId: Number(raw.siteId ?? siteId),
    currentVersion: Number(raw.currentVersion ?? version),
    publishUrl: typeof raw.publishUrl === 'string' ? raw.publishUrl : '',
  };
}

export async function downloadSiteSourceZip(
  siteId: number,
  version: number,
): Promise<{ blob: Blob; filename: string }> {
  return apiDownloadBlob(
    `/api/sites/${siteId}/download?version=${version}`,
    `web-agent-site-${siteId}-v${version}.zip`,
  );
}
