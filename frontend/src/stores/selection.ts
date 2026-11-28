import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import {
  getSelectionKey,
  MAX_VISUAL_SELECTIONS,
  type VisualSelectionTarget,
} from '@/types/selection';

export const useSelectionStore = defineStore('selection', () => {
  const inspectMode = ref(false);
  const targets = ref<VisualSelectionTarget[]>([]);
  const limitNotice = ref<string | null>(null);

  const count = computed(() => targets.value.length);
  const hasTargets = computed(() => targets.value.length > 0);
  const isFull = computed(() => targets.value.length >= MAX_VISUAL_SELECTIONS);

  const keyIndexMap = computed<Record<string, number>>(() => {
    const map: Record<string, number> = {};
    targets.value.forEach((item, idx) => {
      map[getSelectionKey(item)] = idx + 1;
    });
    return map;
  });

  function setInspectMode(enabled: boolean): void {
    inspectMode.value = enabled;
    if (!enabled) {
      limitNotice.value = null;
    }
  }

  function toggleInspectMode(force?: boolean): void {
    setInspectMode(force ?? !inspectMode.value);
  }

  function addTarget(target: VisualSelectionTarget): boolean {
    const key = getSelectionKey(target);
    const existingIdx = targets.value.findIndex((t) => getSelectionKey(t) === key);
    if (existingIdx >= 0) {
      targets.value[existingIdx] = target;
      limitNotice.value = null;
      return true;
    }

    if (targets.value.length >= MAX_VISUAL_SELECTIONS) {
      limitNotice.value = `单次最多选择 ${MAX_VISUAL_SELECTIONS} 个元素或区块`;
      return false;
    }

    targets.value.push(target);
    limitNotice.value = null;
    return true;
  }

  function toggleTarget(target: VisualSelectionTarget): 'added' | 'removed' | 'limit' {
    const key = getSelectionKey(target);
    const existingIdx = targets.value.findIndex((t) => getSelectionKey(t) === key);
    if (existingIdx >= 0) {
      targets.value.splice(existingIdx, 1);
      limitNotice.value = null;
      return 'removed';
    }
    return addTarget(target) ? 'added' : 'limit';
  }

  function removeTarget(index: number): void {
    if (index < 0 || index >= targets.value.length) return;
    targets.value.splice(index, 1);
    limitNotice.value = null;
  }

  function removeByKey(key: string): void {
    const idx = targets.value.findIndex((t) => getSelectionKey(t) === key);
    if (idx >= 0) {
      targets.value.splice(idx, 1);
      limitNotice.value = null;
    }
  }

  function clear(): void {
    targets.value = [];
    limitNotice.value = null;
  }

  function reset(): void {
    inspectMode.value = false;
    targets.value = [];
    limitNotice.value = null;
  }

  return {
    inspectMode,
    targets,
    limitNotice,
    count,
    hasTargets,
    isFull,
    keyIndexMap,
    setInspectMode,
    toggleInspectMode,
    addTarget,
    toggleTarget,
    removeTarget,
    removeByKey,
    clear,
    reset,
  };
});
