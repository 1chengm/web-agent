export interface SkillScanFinding {
  patternId: string;
  severity: string;
  category: string;
  file?: string | null;
  line?: number;
  description: string;
}

export interface SkillSummary {
  name: string;
  description: string;
  source?: string | null;
  enabled: boolean;
  resourceCount?: number;
  scanVerdict?: 'SAFE' | 'CAUTION' | 'DANGEROUS' | string | null;
  gitRepoUrl?: string | null;
  gitBranch?: string | null;
  updatedAt?: string | null;
}

export interface SkillDetail {
  name: string;
  description: string;
  skillContent: string;
  source: string;
  enabled: boolean;
  scanVerdict: 'SAFE' | 'CAUTION' | 'DANGEROUS' | string;
  gitRepoUrl?: string | null;
  gitBranch?: string | null;
  updatedAt?: string | null;
  resources: Record<string, string>;
  findings: SkillScanFinding[];
}

export interface SkillSaveRequest {
  name: string;
  description: string;
  skillContent: string;
  source?: string;
  enabled?: boolean;
  overwrite?: boolean;
  resources?: Record<string, string>;
}

export interface SkillGitImportRequest {
  repoUrl: string;
  branch?: string;
  subPath?: string;
  overwrite?: boolean;
}

export interface SkillGitImportResult {
  repoUrl: string;
  branch: string;
  discoveredCount: number;
  imported: Array<{
    name: string;
    scanVerdict: string;
    resourceCount: number;
  }>;
  skipped: Array<{
    name: string;
    reason: string;
  }>;
  blocked: Array<{
    name: string;
    scanVerdict: string;
    findings: SkillScanFinding[];
  }>;
}
