<script setup lang="ts">
import { Moon, Sun } from 'lucide-vue-next';
import { useTheme } from '@/utils/theme';

const { isDark, toggleTheme } = useTheme();
</script>

<template>
  <button
    type="button"
    data-testid="theme-toggle-btn"
    :aria-label="isDark ? '切换到浅色模式' : '切换到深色模式'"
    :aria-pressed="isDark"
    class="wa-key inline-flex min-h-8 min-w-8 items-center justify-center px-2 py-1.5 text-xs font-medium whitespace-nowrap"
    @click="toggleTheme"
  >
    <Sun v-if="isDark" class="h-4 w-4" style="color: var(--wa-brand)" aria-hidden="true" />
    <Moon v-else class="h-4 w-4" style="color: var(--wa-text-secondary)" aria-hidden="true" />
    <span class="visually-hidden">
      {{ isDark ? '切换到浅色模式' : '切换到深色模式' }}
    </span>
  </button>
</template>
