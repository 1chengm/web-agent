export type SiteStatus = 'EMPTY' | 'BUILDING' | 'READY' | 'FAILED';
export type DeployVersionStatus = 'PENDING' | 'PREVIEW' | 'ACTIVE' | 'FAILED' | 'ROLLED_BACK';
export type CanvasTab = 'preview' | 'code';

export interface SiteInfo {
  id: number;
  userId?: number;
  conversationId?: number | null;
  title: string;
  workspaceRef?: string | null;
  currentVersion: number | null;
  previewVersion: number | null;
  status: SiteStatus;
  publishUrl?: string | null;
  previewUrl?: string | null;
  lastBuildAt?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface DeployVersion {
  id?: number;
  siteId?: number;
  turnId?: number | null;
  version: number;
  contentHash?: string;
  status: DeployVersionStatus;
  fileCount?: number | null;
  sizeBytes?: number | null;
  previewUrl?: string | null;
  errorMsg?: string | null;
  createdAt: string;
  activatedAt?: string | null;
}

export interface LatestArtifactDto {
  id?: number;
  artifactId?: number;
  kind: string;
  status: 'GENERATING' | 'READY' | 'FAILED' | string;
  title?: string | null;
  siteId?: number | null;
  version?: number | null;
  previewUrl?: string | null;
  meta?: {
    siteId?: number;
    version?: number;
    canPublish?: boolean;
    [key: string]: unknown;
  };
}

export interface FileTreeNode {
  name: string;
  path: string;
  type: 'file' | 'directory';
  size?: number;
  children?: FileTreeNode[];
}

export interface SiteFileContent {
  path: string;
  content: string;
}

export interface PublishResult {
  siteId: number;
  currentVersion: number;
  publishUrl: string;
}
