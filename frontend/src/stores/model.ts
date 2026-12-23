import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import * as providerApi from '@/api/provider';
import * as quotaApi from '@/api/quota';
import * as userApi from '@/api/user';
import type { AvailableModelOption, AvailableModelsData } from '@/types/provider';
import type { UserQuota } from '@/types/quota';
import { useAuthStore } from './auth';

export const PLATFORM_MODEL_REF = 'platform';

export const useModelStore = defineStore('model', () => {
  const available = ref<AvailableModelsData | null>(null);
  const selectedModelRef = ref<string>(PLATFORM_MODEL_REF);
  const loadingModels = ref(false);
  const savingPreference = ref(false);

  const quota = ref<UserQuota | null>(null);
  const loadingQuota = ref(false);

  const activeOption = computed<AvailableModelOption | null>(() => {
    const data = available.value;
    if (!data || !data.platformDefault) return null;
    if (selectedModelRef.value === PLATFORM_MODEL_REF) {
      return data.platformDefault;
    }
    for (const group of data.customGroups ?? []) {
      const found = (group.models ?? []).find((m) => m.modelRef === selectedModelRef.value);
      if (found) return found;
    }
    return data.platformDefault;
  });

  const activeGroupName = computed<string | null>(() => {
    const data = available.value;
    if (!data || selectedModelRef.value === PLATFORM_MODEL_REF) return null;
    for (const group of data.customGroups ?? []) {
      if ((group.models ?? []).some((m) => m.modelRef === selectedModelRef.value)) {
        return group.displayName;
      }
    }
    return null;
  });

  async function loadAvailableModels(force = false): Promise<void> {
    if (loadingModels.value || (!force && available.value !== null)) {
      return;
    }
    loadingModels.value = true;
    try {
      const data = await providerApi.fetchAvailableModels();
      if (data && data.platformDefault) {
        available.value = {
          defaultModelRef: data.defaultModelRef || PLATFORM_MODEL_REF,
          platformDefault: data.platformDefault,
          customGroups: Array.isArray(data.customGroups) ? data.customGroups : [],
        };
        selectedModelRef.value = available.value.defaultModelRef;
      }
    } catch {
      // 静默兜底，不阻断对话输入
    } finally {
      loadingModels.value = false;
    }
  }

  async function loadQuota(force = false): Promise<void> {
    if (loadingQuota.value || (!force && quota.value !== null)) {
      return;
    }
    loadingQuota.value = true;
    try {
      quota.value = await quotaApi.fetchMyQuota('LLM_TOKEN');
    } catch {
      // 静默兜底
    } finally {
      loadingQuota.value = false;
    }
  }

  async function selectModel(modelRef: string): Promise<void> {
    const nextRef = modelRef || PLATFORM_MODEL_REF;
    const prevRef = selectedModelRef.value;
    selectedModelRef.value = nextRef;
    savingPreference.value = true;
    try {
      const updatedUser = await userApi.updateModelPreference(nextRef);
      useAuthStore().setUser(updatedUser);
      if (available.value) {
        available.value = {
          ...available.value,
          defaultModelRef: nextRef,
        };
      }
    } catch (err) {
      selectedModelRef.value = prevRef;
      throw err;
    } finally {
      savingPreference.value = false;
    }
  }

  function resetState(): void {
    available.value = null;
    selectedModelRef.value = PLATFORM_MODEL_REF;
    quota.value = null;
    loadingModels.value = false;
    loadingQuota.value = false;
  }

  return {
    available,
    selectedModelRef,
    loadingModels,
    savingPreference,
    quota,
    loadingQuota,
    activeOption,
    activeGroupName,
    loadAvailableModels,
    loadQuota,
    selectModel,
    resetState,
  };
});
