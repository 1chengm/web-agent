import { computed, onBeforeUnmount, ref } from 'vue';

export function useEmailCountdown() {
  const remainingSeconds = ref(0);
  let timer: ReturnType<typeof setInterval> | null = null;

  const isCountingDown = computed(() => remainingSeconds.value > 0);

  function stop(): void {
    if (timer !== null) {
      clearInterval(timer);
      timer = null;
    }
    remainingSeconds.value = 0;
  }

  function start(seconds = 60): void {
    stop();
    const initial = Math.max(1, Math.floor(seconds));
    remainingSeconds.value = initial;
    timer = setInterval(() => {
      if (remainingSeconds.value <= 1) {
        stop();
      } else {
        remainingSeconds.value -= 1;
      }
    }, 1000);
  }

  onBeforeUnmount(() => {
    stop();
  });

  return {
    remainingSeconds,
    isCountingDown,
    start,
    stop,
  };
}
