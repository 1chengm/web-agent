<script setup lang="ts">
withDefaults(
  defineProps<{
    sizeClass?: string;
  }>(),
  {
    sizeClass: 'h-7 w-7',
  },
);
</script>

<template>
  <span
    :class="sizeClass"
    class="inline-flex shrink-0 items-center justify-center overflow-hidden rounded-xl border border-black/[0.08] bg-[#F7F6F2] shadow-2xs dark:border-white/[0.12]"
    aria-hidden="true"
  >
    <svg
      xmlns="http://www.w3.org/2000/svg"
      viewBox="0 0 64 64"
      fill="none"
      class="h-full w-full"
    >
      <!-- Top-left navy quadrant arc of ε -->
      <path d="M20.5 21.5 A11.5 11.5 0 0 1 32 10" stroke="#183153" stroke-width="9" stroke-linecap="butt" />
      <!-- Crisp white cutout pixel on navy quadrant -->
      <rect x="19" y="18.2" width="3.2" height="3.2" fill="#F7F6F2" />
      <!-- Top-right teal quadrant arc -->
      <path d="M32 10 A11.5 11.5 0 0 1 43.5 21.5" stroke="#0D6E76" stroke-width="9" stroke-linecap="butt" />
      <!-- Mid-left teal waist connecting upper and lower loops + center bar -->
      <path d="M20.5 21.5 A11.5 11.5 0 0 0 32 32.5 H37.5" stroke="#0D6E76" stroke-width="9" stroke-linecap="butt" />
      <path d="M32 32.5 A11.5 11.5 0 0 0 20.5 43.5" stroke="#0D6E76" stroke-width="9" stroke-linecap="butt" />
      <!-- Bottom terracotta U-arc -->
      <path d="M20.5 43.5 A11.5 11.5 0 0 0 43.5 43.5" stroke="#B53E24" stroke-width="9" stroke-linecap="butt" />
      <!-- Floating geometric accent pixels -->
      <rect x="43" y="30.2" width="4" height="4" fill="#0D6E76" />
      <rect x="37.5" y="36.8" width="4.4" height="4.4" fill="#EAB028" />
    </svg>
  </span>
</template>
