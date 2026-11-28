<script setup lang="ts">
import { computed } from 'vue';
import { useConversationStore } from '@/stores/conversation';
import { usePptStore } from '@/stores/ppt';
import { useSiteStore } from '@/stores/site';
import PptCanvas from './ppt/PptCanvas.vue';
import WebAppCanvas from './WebAppCanvas.vue';

const conversationStore = useConversationStore();
const siteStore = useSiteStore();
const pptStore = usePptStore();

const activeCanvasKind = computed<'ppt' | 'web_app'>(() => {
  if (conversationStore.currentMode === 'ppt') return 'ppt';
  if (pptStore.isCanvasOpen && !siteStore.isCanvasOpen) return 'ppt';
  return 'web_app';
});
</script>

<template>
  <PptCanvas v-if="activeCanvasKind === 'ppt'" />
  <WebAppCanvas v-else />
</template>
