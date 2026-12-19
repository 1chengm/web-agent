import { apiRequest } from './client';
import type {
  SkillDetail,
  SkillGitImportRequest,
  SkillGitImportResult,
  SkillSaveRequest,
  SkillSummary,
} from '@/types/skill';

export async function listAvailableSkills(): Promise<SkillSummary[]> {
  const res = await apiRequest<SkillSummary[]>('/api/skills/available');
  return Array.isArray(res) ? res : [];
}

export async function listSkills(): Promise<SkillSummary[]> {
  const res = await apiRequest<SkillSummary[]>('/api/skills');
  return Array.isArray(res) ? res : [];
}

export async function getSkillDetail(name: string): Promise<SkillDetail> {
  return apiRequest<SkillDetail>(`/api/skills/detail?name=${encodeURIComponent(name)}`);
}

export async function saveSkill(payload: SkillSaveRequest): Promise<SkillDetail> {
  return apiRequest<SkillDetail>('/api/skills/save', {
    method: 'POST',
    body: payload,
  });
}

export async function toggleSkill(name: string, enabled: boolean): Promise<SkillSummary> {
  return apiRequest<SkillSummary>('/api/skills/status', {
    method: 'POST',
    body: { name, enabled },
  });
}

export async function deleteSkill(name: string): Promise<void> {
  await apiRequest<void>('/api/skills/delete', {
    method: 'POST',
    body: { name },
  });
}

export async function importSkillsFromGit(
  payload: SkillGitImportRequest,
): Promise<SkillGitImportResult> {
  return apiRequest<SkillGitImportResult>('/api/skills/import-git', {
    method: 'POST',
    body: payload,
  });
}
