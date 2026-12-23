<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import {
  AlertCircle,
  CheckCircle2,
  Cpu,
  Edit3,
  Loader2,
  PlugZap,
  Plus,
  Sparkles,
  Trash2,
  X,
} from 'lucide-vue-next';
import { ApiError } from '@/api/client';
import * as providerApi from '@/api/provider';
import { useModelStore } from '@/stores/model';
import {
  PROVIDER_PRESETS,
  type ModelProtocol,
  type ModelProvider,
  type ProviderModelItem,
  type ProviderPreset,
} from '@/types/provider';

const props = defineProps<{
  active: boolean;
}>();

const modelStore = useModelStore();

const providers = ref<ModelProvider[]>([]);
const loading = ref(false);
const loadedOnce = ref(false);
const listError = ref<string | null>(null);

const formMode = ref<'presets' | 'custom'>('presets');
const editingId = ref<number | null>(null);
const providerCode = ref('');
const displayName = ref('');
const protocol = ref<ModelProtocol>('OPENAI_COMPAT');
const baseUrl = ref('');
const apiKey = ref('');
const enabled = ref(true);
const models = ref<ProviderModelItem[]>([{ id: '', label: '', supportsThinking: false }]);

const saving = ref(false);
const testing = ref(false);
const testingProviderId = ref<number | null>(null);
const deletingId = ref<number | null>(null);
const deleteConfirmId = ref<number | null>(null);

const formError = ref<string | null>(null);
const formNotice = ref<string | null>(null);
const testResult = ref<{ ok: boolean; text: string } | null>(null);

const isEditing = computed(() => editingId.value !== null);

const platformModelName = computed(
  () => modelStore.available?.platformDefault?.label || '平台默认模型',
);

function describeError(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) return err.message;
  return fallback;
}

async function loadProviders(): Promise<void> {
  loading.value = true;
  listError.value = null;
  try {
    providers.value = await providerApi.listModelProviders();
    loadedOnce.value = true;
  } catch (err) {
    listError.value = describeError(err, '加载自定义模型供应商失败');
  } finally {
    loading.value = false;
  }
}

watch(
  () => props.active,
  (isActive) => {
    if (isActive && !loadedOnce.value && !loading.value) {
      void loadProviders();
      void modelStore.loadAvailableModels();
    }
  },
  { immediate: true },
);

function resetForm(): void {
  editingId.value = null;
  providerCode.value = '';
  displayName.value = '';
  protocol.value = 'OPENAI_COMPAT';
  baseUrl.value = '';
  apiKey.value = '';
  enabled.value = true;
  models.value = [{ id: '', label: '', supportsThinking: false }];
  formError.value = null;
  formNotice.value = null;
  testResult.value = null;
}

function applyPreset(preset: ProviderPreset): void {
  editingId.value = null;
  providerCode.value = preset.providerCode;
  displayName.value = preset.displayName;
  protocol.value = preset.protocol;
  baseUrl.value = preset.baseUrl;
  apiKey.value = '';
  enabled.value = true;
  models.value = preset.suggestedModels.map((m) => ({
    id: m.id,
    label: m.label ?? m.id,
    supportsThinking: Boolean(m.supportsThinking),
  }));
  formError.value = null;
  formNotice.value = `已预填 ${preset.displayName} 参数，请填入 API 密钥并按需增删模型`;
  testResult.value = null;
  formMode.value = 'custom';
}

function startEdit(item: ModelProvider): void {
  editingId.value = item.id;
  providerCode.value = item.providerCode;
  displayName.value = item.displayName;
  protocol.value = item.protocol;
  baseUrl.value = item.baseUrl;
  apiKey.value = '';
  enabled.value = item.enabled;
  models.value =
    item.models.length > 0
      ? item.models.map((m) => ({
          id: m.id,
          label: m.label ?? m.id,
          supportsThinking: Boolean(m.supportsThinking),
        }))
      : [{ id: '', label: '', supportsThinking: false }];
  formError.value = null;
  formNotice.value = null;
  testResult.value = null;
  formMode.value = 'custom';
}

function addModelRow(): void {
  if (models.value.length >= 50) return;
  models.value.push({ id: '', label: '', supportsThinking: false });
}

function removeModelRow(index: number): void {
  if (models.value.length <= 1) {
    models.value = [{ id: '', label: '', supportsThinking: false }];
    return;
  }
  models.value.splice(index, 1);
}

function collectValidModels(): ProviderModelItem[] {
  return models.value
    .map((m) => ({
      id: m.id.trim(),
      label: (m.label || '').trim() || m.id.trim(),
      supportsThinking: Boolean(m.supportsThinking),
    }))
    .filter((m) => m.id.length > 0);
}

async function handleTestForm(): Promise<void> {
  formError.value = null;
  testResult.value = null;
  const cleanedModels = collectValidModels();
  if (!baseUrl.value.trim()) {
    formError.value = '请先填写 API 地址';
    return;
  }
  if (!isEditing.value && !apiKey.value.trim()) {
    formError.value = '请先填写 API 密钥';
    return;
  }
  if (cleanedModels.length === 0) {
    formError.value = '请至少填写 1 个模型 ID';
    return;
  }

  testing.value = true;
  try {
    const res = await providerApi.testModelProvider({
      providerId: editingId.value ?? undefined,
      protocol: protocol.value,
      baseUrl: baseUrl.value.trim(),
      apiKey: apiKey.value.trim() || undefined,
      modelId: cleanedModels[0].id,
    });
    testResult.value = {
      ok: res.success,
      text: res.success
        ? `连接成功（${res.modelId} · ${res.latencyMs}ms）`
        : `连接失败：${res.message}`,
    };
  } catch (err) {
    testResult.value = {
      ok: false,
      text: describeError(err, '连通性探测失败'),
    };
  } finally {
    testing.value = false;
  }
}

async function handleTestSavedProvider(item: ModelProvider): Promise<void> {
  if (testingProviderId.value !== null) return;
  testingProviderId.value = item.id;
  listError.value = null;
  formNotice.value = null;
  try {
    const res = await providerApi.testModelProvider({
      providerId: item.id,
      modelId: item.models[0]?.id,
    });
    if (res.success) {
      formNotice.value = `${item.displayName} 测试通过（${res.modelId} · ${res.latencyMs}ms）`;
    } else {
      listError.value = `${item.displayName} 连接失败：${res.message}`;
    }
  } catch (err) {
    listError.value = `${item.displayName} 探测异常：${describeError(err, '连接失败')}`;
  } finally {
    testingProviderId.value = null;
  }
}

async function handleSave(): Promise<void> {
  formError.value = null;
  formNotice.value = null;
  testResult.value = null;

  const code = providerCode.value.trim().toLowerCase();
  const name = displayName.value.trim();
  const url = baseUrl.value.trim();
  const key = apiKey.value.trim();
  const cleanedModels = collectValidModels();

  if (!/^[a-z][a-z0-9_-]{1,63}$/.test(code)) {
    formError.value = 'Provider ID 须以小写字母开头，由 2-64 位小写字母、数字、短横线或下划线组成';
    return;
  }
  if (!name) {
    formError.value = '请填写显示名称';
    return;
  }
  if (!url.toLowerCase().startsWith('https://')) {
    formError.value = 'API 地址必须为公网 https:// 地址';
    return;
  }
  if (!isEditing.value && !key) {
    formError.value = '新增提供商必须填写 API 密钥';
    return;
  }
  if (cleanedModels.length === 0) {
    formError.value = '请至少添加 1 个模型';
    return;
  }

  saving.value = true;
  try {
    const saved = await providerApi.saveModelProvider({
      id: editingId.value ?? undefined,
      providerCode: code,
      displayName: name,
      protocol: protocol.value,
      baseUrl: url,
      apiKey: key || undefined,
      models: cleanedModels,
      enabled: enabled.value,
    });
    const idx = providers.value.findIndex((p) => p.id === saved.id);
    if (idx >= 0) {
      providers.value[idx] = saved;
    } else {
      providers.value.unshift(saved);
    }
    const actionLabel = isEditing.value ? '已更新模型供应商' : '已创建模型供应商';
    resetForm();
    formNotice.value = `${actionLabel}：${saved.displayName}`;
    void modelStore.loadAvailableModels(true);
  } catch (err) {
    formError.value = describeError(err, '保存模型供应商失败');
  } finally {
    saving.value = false;
  }
}

async function handleToggleEnabled(item: ModelProvider): Promise<void> {
  listError.value = null;
  try {
    const saved = await providerApi.saveModelProvider({
      id: item.id,
      providerCode: item.providerCode,
      displayName: item.displayName,
      protocol: item.protocol,
      baseUrl: item.baseUrl,
      models: item.models,
      enabled: !item.enabled,
    });
    const idx = providers.value.findIndex((p) => p.id === saved.id);
    if (idx >= 0) providers.value[idx] = saved;
    void modelStore.loadAvailableModels(true);
  } catch (err) {
    listError.value = describeError(err, '更新启停状态失败');
  }
}

async function handleDelete(item: ModelProvider): Promise<void> {
  deletingId.value = item.id;
  listError.value = null;
  try {
    await providerApi.deleteModelProvider(item.id);
    providers.value = providers.value.filter((p) => p.id !== item.id);
    deleteConfirmId.value = null;
    if (editingId.value === item.id) {
      resetForm();
    }
    formNotice.value = `已删除模型供应商：${item.displayName}`;
    void modelStore.loadAvailableModels(true);
  } catch (err) {
    listError.value = describeError(err, '删除模型供应商失败');
  } finally {
    deletingId.value = null;
  }
}

function protocolBadge(proto: ModelProtocol): string {
  return proto === 'ANTHROPIC' ? 'Anthropic' : 'OpenAI 兼容';
}
</script>

<template>
  <div data-testid="model-provider-panel" class="space-y-4">
    <!-- Built-in Platform Provider Row -->
    <div
      class="flex items-center justify-between gap-3 rounded-2xl border px-4 py-3 wa-surface"
      style="border-color: var(--wa-border)"
    >
      <div class="min-w-0">
        <div class="flex items-center gap-2">
          <Sparkles class="h-4 w-4 text-emerald-500" aria-hidden="true" />
          <span class="text-sm font-semibold" style="color: var(--wa-text-primary)">
            平台默认模型
          </span>
          <span class="h-2 w-2 rounded-full bg-emerald-500" aria-hidden="true" />
          <span class="text-xs text-emerald-600 dark:text-emerald-400">已就绪</span>
        </div>
        <p class="mt-0.5 truncate text-xs" style="color: var(--wa-text-muted)">
          默认槽位：{{ platformModelName }} · 消耗平台免费 Token 配额
        </p>
      </div>
      <span
        class="shrink-0 rounded-full border px-2.5 py-0.5 text-[11px] font-medium wa-subtle"
        style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
      >
        平台托管
      </span>
    </div>

    <!-- Global Feedback -->
    <div
      v-if="listError"
      role="alert"
      class="flex items-center gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-300"
    >
      <AlertCircle class="h-4 w-4 shrink-0" aria-hidden="true" />
      <span>{{ listError }}</span>
    </div>

    <div
      v-if="formNotice"
      role="status"
      class="flex items-center gap-2 rounded-xl bg-emerald-500/10 px-3 py-2 text-xs"
      style="color: var(--wa-emerald-text)"
    >
      <CheckCircle2 class="h-4 w-4 shrink-0" aria-hidden="true" />
      <span>{{ formNotice }}</span>
    </div>

    <!-- Saved Custom Providers List -->
    <div v-if="loading && !loadedOnce" class="flex items-center justify-center gap-2 py-6 text-xs" style="color: var(--wa-text-muted)">
      <Loader2 class="h-4 w-4 animate-spin" aria-hidden="true" />
      <span>正在加载自定义供应商…</span>
    </div>

    <div v-else-if="providers.length > 0" class="space-y-2.5">
      <div
        v-for="item in providers"
        :key="item.id"
        :data-testid="`provider-card-${item.providerCode}`"
        class="rounded-2xl border px-4 py-3 wa-surface"
        style="border-color: var(--wa-border)"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="min-w-0 flex-1">
            <div class="flex flex-wrap items-center gap-2">
              <span class="truncate text-sm font-semibold" style="color: var(--wa-text-primary)">
                {{ item.displayName }}
              </span>
              <span
                class="rounded-md border px-1.5 py-0.5 text-[10.5px] font-medium wa-subtle"
                style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
              >
                自定义
              </span>
              <span
                class="rounded-md px-1.5 py-0.5 text-[10.5px] font-medium"
                :class="
                  item.protocol === 'ANTHROPIC'
                    ? 'bg-amber-500/12 text-amber-700 dark:text-amber-300'
                    : 'bg-sky-500/12 text-sky-700 dark:text-sky-300'
                "
              >
                {{ protocolBadge(item.protocol) }}
              </span>
              <span
                class="h-2 w-2 rounded-full"
                :class="item.enabled ? 'bg-emerald-500' : 'bg-slate-400'"
                :title="item.enabled ? '已启用' : '已停用'"
              />
            </div>
            <p class="mt-1 truncate font-mono text-[11px]" style="color: var(--wa-text-muted)">
              {{ item.providerCode }} · {{ item.baseUrl }} · {{ item.apiKeyMasked }} · {{ item.models.length }} 个模型
            </p>
          </div>

          <div class="flex shrink-0 items-center gap-1.5">
            <button
              type="button"
              :data-testid="`provider-test-btn-${item.providerCode}`"
              :disabled="testingProviderId === item.id"
              class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:opacity-85 disabled:opacity-50 wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
              @click="handleTestSavedProvider(item)"
            >
              <Loader2 v-if="testingProviderId === item.id" class="h-3 w-3 animate-spin" aria-hidden="true" />
              <PlugZap v-else class="h-3 w-3" aria-hidden="true" />
              <span>测试</span>
            </button>

            <button
              type="button"
              :data-testid="`provider-toggle-btn-${item.providerCode}`"
              class="inline-flex min-h-7.5 items-center rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:opacity-85 wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
              @click="handleToggleEnabled(item)"
            >
              {{ item.enabled ? '停用' : '启用' }}
            </button>

            <button
              type="button"
              :data-testid="`provider-edit-btn-${item.providerCode}`"
              class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:opacity-85 wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              @click="startEdit(item)"
            >
              <Edit3 class="h-3 w-3" aria-hidden="true" />
              <span>编辑</span>
            </button>

            <template v-if="deleteConfirmId === item.id">
              <button
                type="button"
                :data-testid="`provider-confirm-delete-btn-${item.providerCode}`"
                :disabled="deletingId === item.id"
                class="inline-flex min-h-7.5 items-center gap-1 rounded-lg bg-red-600 px-2.5 py-1 text-xs font-medium text-white transition hover:bg-red-700 disabled:opacity-50"
                @click="handleDelete(item)"
              >
                <Loader2 v-if="deletingId === item.id" class="h-3 w-3 animate-spin" aria-hidden="true" />
                <span>确认删除</span>
              </button>
              <button
                type="button"
                class="inline-flex min-h-7.5 items-center rounded-lg px-2 py-1 text-xs"
                style="color: var(--wa-text-muted)"
                @click="deleteConfirmId = null"
              >
                取消
              </button>
            </template>
            <button
              v-else
              type="button"
              :data-testid="`provider-delete-btn-${item.providerCode}`"
              class="inline-flex min-h-7.5 items-center gap-1 rounded-lg px-2 py-1 text-xs font-medium text-red-500 transition hover:bg-red-500/10"
              @click="deleteConfirmId = item.id"
            >
              <Trash2 class="h-3 w-3" aria-hidden="true" />
              <span>删除</span>
            </button>
          </div>
        </div>
      </div>
    </div>

    <!-- Bottom Add / Edit Card (DeepSeek Harness 2-Tab Style) -->
    <section
      class="rounded-2xl border p-4 wa-subtle"
      style="border-color: var(--wa-border)"
    >
      <div class="mb-3 flex flex-wrap items-center justify-between gap-2">
        <div
          role="tablist"
          aria-label="添加模型供应商方式"
          class="inline-flex items-center gap-1 rounded-xl border p-0.5 wa-surface"
          style="border-color: var(--wa-border)"
        >
          <button
            type="button"
            role="tab"
            data-testid="provider-mode-presets"
            :aria-selected="formMode === 'presets'"
            class="rounded-lg px-3 py-1 text-xs font-medium transition"
            :class="formMode === 'presets' ? 'wa-subtle shadow-2xs' : 'hover:opacity-80'"
            :style="formMode === 'presets' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
            @click="formMode = 'presets'"
          >
            第三方模型提供商
          </button>
          <button
            type="button"
            role="tab"
            data-testid="provider-mode-custom"
            :aria-selected="formMode === 'custom'"
            class="rounded-lg px-3 py-1 text-xs font-medium transition"
            :class="formMode === 'custom' ? 'wa-subtle shadow-2xs' : 'hover:opacity-80'"
            :style="formMode === 'custom' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
            @click="formMode = 'custom'"
          >
            {{ isEditing ? '编辑自定义模型 API' : '自定义模型 API' }}
          </button>
        </div>

        <button
          v-if="isEditing"
          type="button"
          class="inline-flex items-center gap-1 text-xs hover:underline"
          style="color: var(--wa-text-muted)"
          @click="resetForm"
        >
          <X class="h-3.5 w-3.5" aria-hidden="true" />
          <span>退出编辑</span>
        </button>
      </div>

      <!-- Preset Cards Grid -->
      <div v-if="formMode === 'presets'" class="space-y-2.5">
        <p class="text-xs" style="color: var(--wa-text-muted)">
          选择常用服务商快速填充协议、API 地址与推荐模型（支持 OpenAI 兼容与 Anthropic Messages 协议）。
        </p>
        <div class="grid grid-cols-1 gap-2 sm:grid-cols-2">
          <button
            v-for="preset in PROVIDER_PRESETS"
            :key="preset.key"
            type="button"
            :data-testid="`provider-preset-${preset.key}`"
            class="flex flex-col items-start rounded-xl border p-3 text-left transition hover:border-[#0D6E76]/50 wa-surface"
            style="border-color: var(--wa-border)"
            @click="applyPreset(preset)"
          >
            <div class="flex w-full items-center justify-between gap-2">
              <span class="text-xs font-semibold" style="color: var(--wa-text-primary)">
                {{ preset.displayName }}
              </span>
              <span
                class="rounded-md px-1.5 py-0.5 text-[10px] font-medium"
                :class="
                  preset.protocol === 'ANTHROPIC'
                    ? 'bg-amber-500/12 text-amber-700 dark:text-amber-300'
                    : 'bg-sky-500/12 text-sky-700 dark:text-sky-300'
                "
              >
                {{ protocolBadge(preset.protocol) }}
              </span>
            </div>
            <p class="mt-1 line-clamp-1 text-[11px]" style="color: var(--wa-text-muted)">
              {{ preset.description }}
            </p>
            <span class="mt-1.5 truncate font-mono text-[10.5px]" style="color: var(--wa-text-secondary)">
              {{ preset.baseUrl }}
            </span>
          </button>
        </div>
      </div>

      <!-- Custom Provider Form (Aligned with DeepSeek Harness Screenshot, No Context Window Input) -->
      <form v-else class="space-y-3.5" @submit.prevent="handleSave">
        <p class="text-xs" style="color: var(--wa-text-muted)">
          连接中转站、自部署服务或其他兼容 OpenAI / Anthropic 协议的公网 HTTPS 接口，需填写 API 地址、协议、密钥和模型名称。使用自有模型免扣平台配额。
        </p>

        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <div class="space-y-1">
            <label for="provider-code-input" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
              Provider ID
            </label>
            <input
              id="provider-code-input"
              v-model="providerCode"
              data-testid="provider-code-input"
              type="text"
              placeholder="acme-gateway"
              class="min-h-9 w-full rounded-xl border px-3 py-1.5 font-mono text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
            />
            <p class="text-[10.5px]" style="color: var(--wa-text-muted)">
              以小写字母开头的标识，在账号内唯一识别该提供商。
            </p>
          </div>

          <div class="space-y-1">
            <label for="provider-name-input" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
              显示名称
            </label>
            <input
              id="provider-name-input"
              v-model="displayName"
              data-testid="provider-name-input"
              type="text"
              placeholder="例如：DeepSeek API / Magpie"
              class="min-h-9 w-full rounded-xl border px-3 py-1.5 text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
            />
          </div>

          <div class="space-y-1">
            <label for="provider-protocol-select" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
              API 协议
            </label>
            <select
              id="provider-protocol-select"
              v-model="protocol"
              data-testid="provider-protocol-select"
              class="min-h-9 w-full rounded-xl border px-3 py-1.5 text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
            >
              <option value="OPENAI_COMPAT">OpenAI Chat Completions</option>
              <option value="ANTHROPIC">Anthropic Messages</option>
            </select>
          </div>

          <div class="space-y-1">
            <label for="provider-url-input" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
              API 地址
            </label>
            <input
              id="provider-url-input"
              v-model="baseUrl"
              data-testid="provider-url-input"
              type="url"
              placeholder="https://gateway.example/v1"
              class="min-h-9 w-full rounded-xl border px-3 py-1.5 font-mono text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
            />
          </div>
        </div>

        <div class="space-y-1">
          <label for="provider-apikey-input" class="text-xs font-medium" style="color: var(--wa-text-secondary)">
            API 密钥
          </label>
          <input
            id="provider-apikey-input"
            v-model="apiKey"
            data-testid="provider-apikey-input"
            type="password"
            autocomplete="new-password"
            :placeholder="isEditing ? '留空则保留原加密存储的 API 密钥不变' : '输入 API 密钥（服务端 AES-256-GCM 加密存储）'"
            class="min-h-9 w-full rounded-xl border px-3 py-1.5 font-mono text-xs outline-none transition focus:border-[#0D6E76] wa-surface"
            style="border-color: var(--wa-border); color: var(--wa-text-primary)"
          />
        </div>

        <!-- Models List (Only model ID, optional display label, optional thinking flag; NO context window) -->
        <div class="space-y-2">
          <div class="flex items-center justify-between">
            <span class="inline-flex items-center gap-1.5 text-xs font-medium" style="color: var(--wa-text-secondary)">
              <Cpu class="h-3.5 w-3.5" aria-hidden="true" />
              <span>模型</span>
            </span>
            <button
              type="button"
              data-testid="provider-add-model-btn"
              class="inline-flex min-h-7 items-center gap-1 rounded-lg border px-2.5 py-1 text-[11.5px] font-medium transition hover:opacity-85 wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              @click="addModelRow"
            >
              <Plus class="h-3 w-3" aria-hidden="true" />
              <span>添加模型</span>
            </button>
          </div>

          <div class="space-y-2">
            <div
              v-for="(row, idx) in models"
              :key="idx"
              class="flex flex-wrap items-center gap-2 rounded-xl border p-2 wa-surface"
              style="border-color: var(--wa-border)"
            >
              <input
                v-model="row.id"
                :data-testid="`provider-model-id-${idx}`"
                type="text"
                placeholder="模型名称 / ID（如 deepseek-chat）"
                class="min-h-8 min-w-[160px] flex-1 rounded-lg border px-2.5 py-1 font-mono text-xs outline-none focus:border-[#0D6E76]"
                style="border-color: var(--wa-border); color: var(--wa-text-primary); background-color: transparent"
              />
              <input
                v-model="row.label"
                :data-testid="`provider-model-label-${idx}`"
                type="text"
                placeholder="展示名（可选）"
                class="min-h-8 w-36 rounded-lg border px-2.5 py-1 text-xs outline-none focus:border-[#0D6E76]"
                style="border-color: var(--wa-border); color: var(--wa-text-primary); background-color: transparent"
              />
              <label
                class="inline-flex cursor-pointer items-center gap-1.5 px-1 text-[11.5px]"
                style="color: var(--wa-text-secondary)"
              >
                <input v-model="row.supportsThinking" type="checkbox" class="accent-[#0D6E76]" />
                <span>支持思考</span>
              </label>
              <button
                type="button"
                aria-label="移除该模型"
                class="inline-flex h-7 w-7 items-center justify-center rounded-lg text-red-500 transition hover:bg-red-500/10"
                @click="removeModelRow(idx)"
              >
                <Trash2 class="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </div>
          </div>
        </div>

        <p v-if="formError" role="alert" data-testid="provider-form-error" class="rounded-lg bg-red-500/10 px-3 py-2 text-xs text-red-500">
          {{ formError }}
        </p>

        <p
          v-if="testResult"
          role="status"
          data-testid="provider-test-result"
          class="rounded-lg px-3 py-2 text-xs"
          :class="testResult.ok ? 'bg-emerald-500/10' : 'bg-red-500/10 text-red-500'"
          :style="testResult.ok ? 'color: var(--wa-emerald-text)' : ''"
        >
          {{ testResult.text }}
        </p>

        <div class="flex flex-wrap items-center justify-between gap-2 pt-1">
          <button
            type="button"
            data-testid="provider-form-test-btn"
            :disabled="testing || saving"
            class="inline-flex min-h-8.5 items-center gap-1.5 rounded-xl border px-3 py-1.5 text-xs font-medium transition hover:opacity-85 disabled:opacity-50 wa-surface"
            style="border-color: var(--wa-border); color: var(--wa-text-primary)"
            @click="handleTestForm"
          >
            <Loader2 v-if="testing" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
            <PlugZap v-else class="h-3.5 w-3.5" aria-hidden="true" />
            <span>测试连接</span>
          </button>

          <div class="flex items-center gap-2">
            <button
              type="button"
              class="inline-flex min-h-8.5 items-center rounded-xl border px-3.5 py-1.5 text-xs font-medium transition hover:opacity-85 wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
              @click="resetForm"
            >
              取消
            </button>
            <button
              type="submit"
              data-testid="provider-save-btn"
              :disabled="saving"
              class="inline-flex min-h-8.5 items-center gap-1.5 rounded-xl px-4 py-1.5 text-xs font-semibold transition disabled:opacity-50"
              style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
            >
              <Loader2 v-if="saving" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
              <span>{{ isEditing ? '保存修改' : '创建提供商' }}</span>
            </button>
          </div>
        </div>
      </form>
    </section>
  </div>
</template>
