<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import {
  AlertTriangle,
  CheckCircle2,
  GitBranch,
  Loader2,
  Plus,
  RefreshCw,
  Save,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Trash2,
  X,
} from 'lucide-vue-next';
import {
  deleteSkill,
  getSkillDetail,
  importSkillsFromGit,
  listSkills,
  saveSkill,
  toggleSkill,
} from '@/api/skill';
import type {
  SkillDetail,
  SkillGitImportResult,
  SkillSummary,
} from '@/types/skill';

const props = defineProps<{
  open: boolean;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
}>();

interface ResourceEntry {
  path: string;
  content: string;
}

const dialogRef = ref<HTMLDialogElement | null>(null);
const activeTab = ref<'manage' | 'git'>('manage');

const skills = ref<SkillSummary[]>([]);
const loadingList = ref(false);
const listError = ref<string | null>(null);

const selectedName = ref<string | null>(null);
const isCreatingNew = ref(false);
const loadingDetail = ref(false);
const saving = ref(false);
const deleting = ref(false);
const togglingName = ref<string | null>(null);
const actionNotice = ref<string | null>(null);
const actionError = ref<string | null>(null);

const formName = ref('');
const formDescription = ref('');
const formSkillContent = ref('');
const formEnabled = ref(true);
const formResources = ref<ResourceEntry[]>([]);
const currentDetail = ref<SkillDetail | null>(null);

const gitRepoUrl = ref('');
const gitBranch = ref('');
const gitSubPath = ref('');
const gitOverwrite = ref(false);
const importingGit = ref(false);
const gitError = ref<string | null>(null);
const gitResult = ref<SkillGitImportResult | null>(null);

const supportsClosedBy = computed(
  () => typeof HTMLDialogElement !== 'undefined' && 'closedBy' in HTMLDialogElement.prototype,
);
let pointerPressedOutside = false;

function isOutsideDialog(e: PointerEvent, dialog: HTMLDialogElement): boolean {
  const r = dialog.getBoundingClientRect();
  return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
}

function handlePointerDown(e: PointerEvent): void {
  if (supportsClosedBy.value || !dialogRef.value) return;
  pointerPressedOutside = isOutsideDialog(e, dialogRef.value);
}

function handlePointerUp(e: PointerEvent): void {
  if (supportsClosedBy.value || !dialogRef.value) return;
  if (pointerPressedOutside && isOutsideDialog(e, dialogRef.value)) {
    dialogRef.value.close();
  }
  pointerPressedOutside = false;
}

function handleDialogClose(): void {
  if (dialogRef.value) {
    dialogRef.value.returnValue = '';
  }
  emit('close');
}

function closeModal(): void {
  if (dialogRef.value?.open) {
    dialogRef.value.close();
  } else {
    emit('close');
  }
}

watch(
  () => props.open,
  async (isOpen) => {
    await nextTick();
    const dlg = dialogRef.value;
    if (!dlg) return;
    if (isOpen) {
      if (!dlg.open) {
        dlg.showModal();
      }
      actionNotice.value = null;
      actionError.value = null;
      gitError.value = null;
      await refreshSkills();
    } else if (dlg.open) {
      dlg.close();
    }
  },
  { immediate: true },
);

async function refreshSkills(): Promise<void> {
  loadingList.value = true;
  listError.value = null;
  try {
    skills.value = await listSkills();
    if (!isCreatingNew.value && selectedName.value) {
      if (!skills.value.some((s) => s.name === selectedName.value)) {
        selectedName.value = null;
        currentDetail.value = null;
      }
    }
  } catch (err) {
    listError.value = err instanceof Error ? err.message : '加载 Skill 列表失败';
  } finally {
    loadingList.value = false;
  }
}

function startCreateNew(): void {
  activeTab.value = 'manage';
  isCreatingNew.value = true;
  selectedName.value = null;
  currentDetail.value = null;
  formName.value = '';
  formDescription.value = '';
  formSkillContent.value = '# 新技能说明\n\n请在此编写该 Skill 的使用说明、步骤规范与脚本调用方式。\n';
  formEnabled.value = true;
  formResources.value = [];
  actionNotice.value = null;
  actionError.value = null;
}

async function selectSkill(name: string): Promise<void> {
  activeTab.value = 'manage';
  isCreatingNew.value = false;
  selectedName.value = name;
  loadingDetail.value = true;
  actionNotice.value = null;
  actionError.value = null;
  try {
    const detail = await getSkillDetail(name);
    currentDetail.value = detail;
    formName.value = detail.name;
    formDescription.value = detail.description ?? '';
    formSkillContent.value = detail.skillContent ?? '';
    formEnabled.value = detail.enabled;
    formResources.value = Object.entries(detail.resources ?? {}).map(([path, content]) => ({
      path,
      content,
    }));
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : '加载 Skill 详情失败';
  } finally {
    loadingDetail.value = false;
  }
}

function addResourceRow(): void {
  formResources.value.push({ path: 'scripts/run.py', content: '' });
}

function removeResourceRow(idx: number): void {
  formResources.value.splice(idx, 1);
}

async function handleSave(): Promise<void> {
  const name = formName.value.trim();
  const description = formDescription.value.trim();
  if (!name || !description) {
    actionError.value = 'Skill 名称和简介不能为空';
    return;
  }

  const resources: Record<string, string> = {};
  for (const r of formResources.value) {
    const p = r.path.trim();
    if (p) {
      resources[p] = r.content;
    }
  }

  saving.value = true;
  actionError.value = null;
  actionNotice.value = null;
  try {
    const saved = await saveSkill({
      name,
      description,
      skillContent: formSkillContent.value,
      enabled: formEnabled.value,
      overwrite: !isCreatingNew.value,
      resources,
    });
    isCreatingNew.value = false;
    selectedName.value = saved.name;
    currentDetail.value = saved;
    actionNotice.value = `Skill「${saved.name}」已保存（扫描结论：${saved.scanVerdict}）`;
    await refreshSkills();
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : '保存 Skill 失败';
  } finally {
    saving.value = false;
  }
}

async function handleToggle(item: SkillSummary): Promise<void> {
  if (togglingName.value) return;
  togglingName.value = item.name;
  actionError.value = null;
  try {
    const updated = await toggleSkill(item.name, !item.enabled);
    item.enabled = updated.enabled;
    if (currentDetail.value?.name === item.name) {
      currentDetail.value.enabled = updated.enabled;
      formEnabled.value = updated.enabled;
    }
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : '切换启停状态失败';
  } finally {
    togglingName.value = null;
  }
}

async function handleDelete(): Promise<void> {
  const target = selectedName.value;
  if (!target || deleting.value) return;
  deleting.value = true;
  actionError.value = null;
  try {
    await deleteSkill(target);
    selectedName.value = null;
    currentDetail.value = null;
    isCreatingNew.value = false;
    actionNotice.value = `Skill「${target}」已删除`;
    await refreshSkills();
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : '删除 Skill 失败';
  } finally {
    deleting.value = false;
  }
}

async function handleGitImport(): Promise<void> {
  const repoUrl = gitRepoUrl.value.trim();
  if (!repoUrl || importingGit.value) return;
  importingGit.value = true;
  gitError.value = null;
  gitResult.value = null;
  try {
    const res = await importSkillsFromGit({
      repoUrl,
      branch: gitBranch.value.trim() || undefined,
      subPath: gitSubPath.value.trim() || undefined,
      overwrite: gitOverwrite.value,
    });
    gitResult.value = res;
    await refreshSkills();
  } catch (err) {
    gitError.value = err instanceof Error ? err.message : '从 Git 仓库导入失败';
  } finally {
    importingGit.value = false;
  }
}

function verdictBadgeClass(verdict?: string | null): string {
  const upper = (verdict ?? '').toUpperCase();
  if (upper === 'DANGEROUS') return 'bg-red-500/15 text-red-600 dark:text-red-400';
  if (upper === 'CAUTION') return 'bg-amber-500/15 text-amber-700 dark:text-amber-300';
  return 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300';
}
</script>

<template>
  <dialog
    ref="dialogRef"
    data-testid="skill-manager-modal"
    aria-labelledby="skill-manager-modal-title"
    closedby="any"
    class="m-auto h-[min(86vh,46rem)] w-[min(94vw,64rem)] overflow-hidden rounded-2xl border p-0 shadow-2xl wa-elevated"
    @close="handleDialogClose"
    @pointerdown="handlePointerDown"
    @pointerup="handlePointerUp"
  >
    <div class="flex h-full flex-col overflow-hidden">
      <!-- Top Header -->
      <header
        class="flex shrink-0 items-center justify-between gap-3 border-b px-5 py-3.5"
        style="border-color: var(--wa-border)"
      >
        <div class="flex items-center gap-2.5">
          <Sparkles class="h-4.5 w-4.5 text-emerald-500" aria-hidden="true" />
          <h1
            id="skill-manager-modal-title"
            class="text-[15px] font-semibold"
            style="color: var(--wa-text-primary)"
          >
            技能仓库管理
          </h1>
        </div>

        <div class="flex items-center gap-2">
          <div
            role="tablist"
            aria-label="技能视图切换"
            class="inline-flex rounded-xl border p-0.5 wa-subtle"
            style="border-color: var(--wa-border)"
          >
            <button
              type="button"
              role="tab"
              :aria-selected="activeTab === 'manage'"
              data-testid="skill-tab-manage"
              class="rounded-lg px-3 py-1 text-xs font-medium transition"
              :class="activeTab === 'manage' ? 'wa-elevated shadow-2xs' : ''"
              :style="activeTab === 'manage' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-muted)'"
              @click="activeTab = 'manage'"
            >
              技能列表 ({{ skills.length }})
            </button>
            <button
              type="button"
              role="tab"
              :aria-selected="activeTab === 'git'"
              data-testid="skill-tab-git"
              class="inline-flex items-center gap-1 rounded-lg px-3 py-1 text-xs font-medium transition"
              :class="activeTab === 'git' ? 'wa-elevated shadow-2xs' : ''"
              :style="activeTab === 'git' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-muted)'"
              @click="activeTab = 'git'"
            >
              <GitBranch class="h-3.5 w-3.5" aria-hidden="true" />
              <span>Git 一键导入</span>
            </button>
          </div>

          <button
            type="button"
            aria-label="关闭技能管理弹窗"
            class="inline-flex min-h-8 min-w-8 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
            style="color: var(--wa-text-muted)"
            @click="closeModal"
          >
            <X class="h-4 w-4" aria-hidden="true" />
          </button>
        </div>
      </header>

      <!-- Tab 1: Skill List + Editor -->
      <div v-if="activeTab === 'manage'" class="flex min-h-0 flex-1 overflow-hidden">
        <!-- Left List -->
        <div
          role="region"
          aria-label="Skill 列表"
          class="flex w-72 shrink-0 flex-col border-r wa-sidebar-bg"
          style="border-color: var(--wa-border)"
        >
          <div class="flex items-center justify-between gap-2 border-b px-3 py-2.5" style="border-color: var(--wa-border)">
            <button
              type="button"
              data-testid="skill-new-btn"
              class="inline-flex min-h-8 flex-1 items-center justify-center gap-1.5 rounded-xl px-3 py-1.5 text-xs font-medium shadow-2xs transition"
              style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
              @click="startCreateNew"
            >
              <Plus class="h-3.5 w-3.5" aria-hidden="true" />
              <span>新建 Skill</span>
            </button>
            <button
              type="button"
              aria-label="刷新列表"
              :disabled="loadingList"
              class="inline-flex min-h-8 min-w-8 items-center justify-center rounded-xl border p-1.5 wa-surface"
              style="color: var(--wa-text-secondary)"
              @click="refreshSkills"
            >
              <RefreshCw class="h-3.5 w-3.5" :class="loadingList ? 'animate-spin' : ''" aria-hidden="true" />
            </button>
          </div>

          <div class="flex-1 space-y-1 overflow-y-auto p-2">
            <p v-if="listError" class="rounded-xl bg-red-500/10 p-2.5 text-xs text-red-600 dark:text-red-400">
              {{ listError }}
            </p>
            <div
              v-else-if="skills.length === 0 && !loadingList"
              class="rounded-xl border border-dashed p-5 text-center text-xs"
              style="border-color: var(--wa-border); color: var(--wa-text-muted)"
            >
              暂无平台 Skill，可点击上方新建或从 Git 仓库导入。
            </div>

            <div
              v-for="item in skills"
              :key="item.name"
              :data-testid="`skill-row-${item.name}`"
              class="group flex items-start justify-between gap-2 rounded-xl border p-2.5 transition"
              :style="
                selectedName === item.name
                  ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 42%, transparent)'
                  : 'border-color: transparent'
              "
            >
              <button
                type="button"
                class="min-w-0 flex-1 text-left"
                @click="selectSkill(item.name)"
              >
                <div class="flex items-center gap-1.5">
                  <span class="truncate text-xs font-semibold" style="color: var(--wa-text-primary)">
                    {{ item.name }}
                  </span>
                  <span
                    class="shrink-0 rounded-full px-1.5 py-0.5 text-[10px] font-medium"
                    :class="verdictBadgeClass(item.scanVerdict)"
                  >
                    {{ item.scanVerdict || 'SAFE' }}
                  </span>
                </div>
                <p class="mt-0.5 line-clamp-2 text-[11px]" style="color: var(--wa-text-muted)">
                  {{ item.description || '无描述' }}
                </p>
                <p class="mt-1 text-[10px]" style="color: var(--wa-text-muted)">
                  来源: {{ item.source || 'manual' }} · 附件 {{ item.resourceCount ?? 0 }}
                </p>
              </button>

              <button
                type="button"
                :data-testid="`skill-toggle-${item.name}`"
                :disabled="togglingName === item.name"
                :aria-pressed="item.enabled"
                :title="item.enabled ? '已启用（点击停用）' : '已停用（点击启用）'"
                class="mt-0.5 shrink-0 rounded-full px-2 py-0.5 text-[10.5px] font-medium transition"
                :class="
                  item.enabled
                    ? 'bg-emerald-500/15 text-emerald-700 hover:bg-emerald-500/25 dark:text-emerald-300'
                    : 'wa-subtle hover:opacity-80'
                "
                :style="!item.enabled ? 'color: var(--wa-text-muted)' : undefined"
                @click="handleToggle(item)"
              >
                {{ item.enabled ? '启用' : '停用' }}
              </button>
            </div>
          </div>
        </div>

        <!-- Right Editor -->
        <div class="flex min-h-0 flex-1 flex-col overflow-y-auto p-5">
          <div
            v-if="loadingDetail"
            class="flex flex-1 items-center justify-center gap-2 text-xs"
            style="color: var(--wa-text-muted)"
          >
            <Loader2 class="h-4 w-4 animate-spin" aria-hidden="true" />
            <span>加载 Skill 详情…</span>
          </div>

          <div
            v-else-if="!isCreatingNew && !selectedName"
            class="flex flex-1 flex-col items-center justify-center gap-2 text-center text-xs"
            style="color: var(--wa-text-muted)"
          >
            <Sparkles class="h-7 w-7 opacity-40" aria-hidden="true" />
            <p>选择左侧 Skill 查看或编辑，或点击「新建 Skill」/「Git 一键导入」。</p>
          </div>

          <form v-else class="space-y-4" @submit.prevent="handleSave">
            <p
              v-if="actionNotice"
              role="status"
              class="flex items-center gap-1.5 rounded-xl bg-emerald-500/10 px-3 py-2 text-xs text-emerald-700 dark:text-emerald-300"
            >
              <CheckCircle2 class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>{{ actionNotice }}</span>
            </p>
            <p
              v-if="actionError"
              role="alert"
              class="flex items-center gap-1.5 rounded-xl bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400"
            >
              <AlertTriangle class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>{{ actionError }}</span>
            </p>

            <div class="grid gap-3 sm:grid-cols-2">
              <div class="space-y-1">
                <label for="skill-name-input" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
                  Skill 名称（kebab-case）
                </label>
                <input
                  id="skill-name-input"
                  v-model="formName"
                  :disabled="!isCreatingNew"
                  required
                  placeholder="例如：data-chart-analyst"
                  class="w-full rounded-xl border px-3 py-2 text-xs outline-none disabled:opacity-60 wa-surface"
                  style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                />
              </div>
              <div class="flex items-end pb-1.5">
                <label class="inline-flex cursor-pointer items-center gap-2 text-xs font-medium" style="color: var(--wa-text-primary)">
                  <input v-model="formEnabled" type="checkbox" class="h-4 w-4 rounded" />
                  <span>启用该 Skill（对所有 Task 会话立即可见）</span>
                </label>
              </div>
            </div>

            <div class="space-y-1">
              <label for="skill-desc-input" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
                简介（注入模型目录与 IM Router，建议 1 句话精准说明触发场景）
              </label>
              <input
                id="skill-desc-input"
                v-model="formDescription"
                required
                placeholder="例如：分析 CSV/Excel 业务数据并使用 Python matplotlib 生成中文高清图表与摘要报告"
                class="w-full rounded-xl border px-3 py-2 text-xs outline-none wa-surface"
                style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              />
            </div>

            <div class="space-y-1">
              <label for="skill-content-input" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
                SKILL.md 正文（Markdown 操作手册）
              </label>
              <textarea
                id="skill-content-input"
                v-model="formSkillContent"
                rows="9"
                class="w-full rounded-xl border p-3 font-mono text-xs leading-relaxed outline-none wa-surface"
                style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              />
            </div>

            <!-- Attached Resource Files -->
            <div class="space-y-2">
              <div class="flex items-center justify-between">
                <span class="text-xs font-medium" style="color: var(--wa-text-secondary)">
                  附加脚本与参考文件（scripts/ 同步至容器时自动授予 0755 可执行权限）
                </span>
                <button
                  type="button"
                  class="inline-flex items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium wa-surface"
                  style="color: var(--wa-text-primary)"
                  @click="addResourceRow"
                >
                  <Plus class="h-3.5 w-3.5" aria-hidden="true" />
                  <span>添加文件</span>
                </button>
              </div>

              <div
                v-for="(res, idx) in formResources"
                :key="idx"
                class="space-y-1.5 rounded-xl border p-3 wa-subtle"
                style="border-color: var(--wa-border)"
              >
                <div class="flex items-center gap-2">
                  <input
                    v-model="res.path"
                    placeholder="相对路径，例如 scripts/plot.py 或 references/guide.md"
                    class="flex-1 rounded-lg border px-2.5 py-1.5 font-mono text-xs outline-none wa-surface"
                    style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                  />
                  <button
                    type="button"
                    aria-label="移除该附加文件"
                    class="rounded-lg p-1.5 text-red-500 hover:bg-red-500/10"
                    @click="removeResourceRow(idx)"
                  >
                    <Trash2 class="h-3.5 w-3.5" aria-hidden="true" />
                  </button>
                </div>
                <textarea
                  v-model="res.content"
                  rows="4"
                  placeholder="文件内容…"
                  class="w-full rounded-lg border p-2.5 font-mono text-xs outline-none wa-surface"
                  style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                />
              </div>
            </div>

            <!-- Security Scan Findings -->
            <div
              v-if="currentDetail?.findings && currentDetail.findings.length > 0"
              class="space-y-1.5 rounded-xl border border-amber-500/30 bg-amber-500/8 p-3 text-xs"
            >
              <div class="flex items-center gap-1.5 font-semibold text-amber-700 dark:text-amber-300">
                <ShieldAlert class="h-4 w-4" aria-hidden="true" />
                <span>安全扫描提示（{{ currentDetail.scanVerdict }}）</span>
              </div>
              <ul class="space-y-1 text-[11px]" style="color: var(--wa-text-secondary)">
                <li v-for="(f, fIdx) in currentDetail.findings" :key="fIdx">
                  [{{ f.severity }}] {{ f.category }} · {{ f.file || 'SKILL.md' }}{{ f.line ? `:${f.line}` : '' }} — {{ f.description }}
                </li>
              </ul>
            </div>

            <div class="flex items-center justify-between gap-2 border-t pt-3" style="border-color: var(--wa-border)">
              <button
                v-if="!isCreatingNew && selectedName"
                type="button"
                data-testid="skill-delete-btn"
                :disabled="deleting"
                class="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-red-500/30 px-3.5 py-1.5 text-xs font-medium text-red-600 transition hover:bg-red-500/10 disabled:opacity-50 dark:text-red-400"
                @click="handleDelete"
              >
                <Loader2 v-if="deleting" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                <Trash2 v-else class="h-3.5 w-3.5" aria-hidden="true" />
                <span>删除 Skill</span>
              </button>
              <span v-else />

              <button
                type="submit"
                data-testid="skill-save-btn"
                :disabled="saving"
                class="inline-flex min-h-9 items-center gap-1.5 rounded-xl px-4 py-1.5 text-xs font-semibold shadow-xs transition disabled:opacity-50"
                style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
              >
                <Loader2 v-if="saving" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                <Save v-else class="h-3.5 w-3.5" aria-hidden="true" />
                <span>保存并安全扫描</span>
              </button>
            </div>
          </form>
        </div>
      </div>

      <!-- Tab 2: 1-Step Public HTTPS Git Import -->
      <div v-else class="flex-1 space-y-5 overflow-y-auto p-6">
        <form class="mx-auto max-w-2xl space-y-4" @submit.prevent="handleGitImport">
          <div class="space-y-1">
            <h2 class="text-sm font-semibold" style="color: var(--wa-text-primary)">
              从 Git 仓库或技能页面链接一键导入
            </h2>
            <p class="text-xs" style="color: var(--wa-text-muted)">
              支持直接粘贴仓库地址、GitHub/Gitee/CNB 的目录或 SKILL.md 网页链接，以及 skills.sh 链接（白名单：github.com / gitee.com / cnb.cool / skills.sh）。导入时自动浅克隆并调用安全扫描器：SAFE / CAUTION 入库，DANGEROUS 硬拦截。
            </p>
          </div>

          <div class="space-y-1">
            <label for="git-repo-url" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
              仓库或技能网页链接（HTTPS）
            </label>
            <input
              id="git-repo-url"
              v-model="gitRepoUrl"
              data-testid="skill-git-url"
              type="url"
              required
              placeholder="例如：https://github.com/vercel-labs/agent-browser 或 https://skills.sh/vercel-labs/agent-browser/agent-browser"
              class="w-full rounded-xl border px-3 py-2 text-xs outline-none wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
            />
          </div>

          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1">
              <label for="git-branch" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
                分支名（可选，留空自动识别）
              </label>
              <input
                id="git-branch"
                v-model="gitBranch"
                placeholder="留空自动识别默认分支或链接中分支"
                class="w-full rounded-xl border px-3 py-2 text-xs outline-none wa-surface"
                style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              />
            </div>
            <div class="space-y-1">
              <label for="git-subpath" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
                子目录 / Skill 路径（可选，留空自动扫全仓）
              </label>
              <input
                id="git-subpath"
                v-model="gitSubPath"
                placeholder="留空自动发现，也可填 skills/agent-browser 或 find-skills"
                class="w-full rounded-xl border px-3 py-2 text-xs outline-none wa-surface"
                style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              />
            </div>
          </div>

          <label class="inline-flex cursor-pointer items-center gap-2 text-xs" style="color: var(--wa-text-primary)">
            <input v-model="gitOverwrite" type="checkbox" class="h-4 w-4 rounded" />
            <span>覆盖平台内已存在的同名 Skill</span>
          </label>

          <p
            v-if="gitError"
            role="alert"
            class="rounded-xl bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400"
          >
            {{ gitError }}
          </p>

          <div>
            <button
              type="submit"
              data-testid="skill-git-submit"
              :disabled="importingGit || !gitRepoUrl.trim()"
              class="inline-flex min-h-9 items-center gap-1.5 rounded-xl px-4 py-2 text-xs font-semibold shadow-xs transition disabled:opacity-50"
              style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
            >
              <Loader2 v-if="importingGit" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
              <GitBranch v-else class="h-3.5 w-3.5" aria-hidden="true" />
              <span>{{ importingGit ? '正在拉取并扫描…' : '立即拉取并扫描导入' }}</span>
            </button>
          </div>
        </form>

        <!-- Structured Import Report -->
        <div
          v-if="gitResult"
          data-testid="skill-git-result"
          class="mx-auto max-w-2xl space-y-3 rounded-2xl border p-4 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <div class="flex flex-wrap items-center justify-between gap-2 text-xs">
            <span class="font-semibold" style="color: var(--wa-text-primary)">
              导入报告（共发现 {{ gitResult.discoveredCount }} 个 Skill）
            </span>
            <span style="color: var(--wa-text-muted)">
              成功 {{ gitResult.imported.length }} · 跳过 {{ gitResult.skipped.length }} · 拦截 {{ gitResult.blocked.length }}
            </span>
          </div>

          <div v-if="gitResult.imported.length > 0" class="space-y-1">
            <p class="flex items-center gap-1 text-xs font-medium text-emerald-700 dark:text-emerald-300">
              <ShieldCheck class="h-3.5 w-3.5" aria-hidden="true" />
              <span>已导入 ({{ gitResult.imported.length }})</span>
            </p>
            <ul class="space-y-1 pl-4 text-xs" style="color: var(--wa-text-secondary)">
              <li v-for="imp in gitResult.imported" :key="imp.name">
                {{ imp.name }}（{{ imp.scanVerdict }} · 附件 {{ imp.resourceCount }}）
              </li>
            </ul>
          </div>

          <div v-if="gitResult.skipped.length > 0" class="space-y-1">
            <p class="text-xs font-medium" style="color: var(--wa-text-secondary)">
              已跳过 ({{ gitResult.skipped.length }})
            </p>
            <ul class="space-y-1 pl-4 text-xs" style="color: var(--wa-text-muted)">
              <li v-for="sk in gitResult.skipped" :key="sk.name">
                {{ sk.name }} — {{ sk.reason }}
              </li>
            </ul>
          </div>

          <div v-if="gitResult.blocked.length > 0" class="space-y-2 rounded-xl border border-red-500/30 bg-red-500/8 p-3">
            <p class="flex items-center gap-1 text-xs font-semibold text-red-600 dark:text-red-400">
              <ShieldAlert class="h-3.5 w-3.5" aria-hidden="true" />
              <span>高危拦截 ({{ gitResult.blocked.length }})</span>
            </p>
            <div v-for="blk in gitResult.blocked" :key="blk.name" class="space-y-1 text-xs">
              <p class="font-medium text-red-700 dark:text-red-300">{{ blk.name }}（{{ blk.scanVerdict }}）</p>
              <ul class="space-y-0.5 pl-3 text-[11px]" style="color: var(--wa-text-secondary)">
                <li v-for="(f, fIdx) in blk.findings" :key="fIdx">
                  [{{ f.severity }}] {{ f.category }} · {{ f.file || 'SKILL.md' }}{{ f.line ? `:${f.line}` : '' }} — {{ f.description }}
                </li>
              </ul>
            </div>
          </div>
        </div>
      </div>
    </div>
  </dialog>
</template>
