<script setup lang="ts">
withDefaults(
  defineProps<{
    compact?: boolean;
  }>(),
  {
    compact: false,
  },
);

const ICP_NUMBER = '陕ICP备2025066079号-2';
const MIIT_URL = 'https://beian.miit.gov.cn/';
</script>

<template>
  <footer
    aria-label="网站备案信息"
    class="w-full text-center"
    :class="compact ? 'py-2 text-[11px]' : 'py-3 text-xs'"
    style="color: var(--wa-text-muted)"
  >
    <div class="inline-flex flex-wrap items-center justify-center gap-x-2 gap-y-1">
      <span>&copy; {{ new Date().getFullYear() }} Epsilon</span>
      <span aria-hidden="true">·</span>
      <a
        :href="MIIT_URL"
        target="_blank"
        rel="noopener noreferrer nofollow"
        data-testid="icp-beian-link"
        class="underline-offset-4 transition-colors hover:underline"
        style="color: inherit"
      >
        {{ ICP_NUMBER }}
      </a>
    </div>
  </footer>
</template>
