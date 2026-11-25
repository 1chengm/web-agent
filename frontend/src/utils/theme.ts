import { computed, ref } from 'vue';

export type ResolvedTheme = 'light' | 'dark';
export type StoredScheme = 'light' | 'dark' | null;

const STORAGE_KEY = 'color-scheme';

const storedScheme = ref<StoredScheme>(null);
const systemDark = ref(false);
let initialized = false;

function readSystemDark(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
    return false;
  }
  return window.matchMedia('(prefers-color-scheme: dark)').matches;
}

function readStoredScheme(): StoredScheme {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    return raw === 'light' || raw === 'dark' ? raw : null;
  } catch {
    return null;
  }
}

function syncDomColorScheme(value: StoredScheme): void {
  if (typeof document === 'undefined') return;
  let meta = document.querySelector<HTMLMetaElement>('meta[name="color-scheme"]');
  if (!meta) {
    meta = document.createElement('meta');
    meta.name = 'color-scheme';
    document.head?.appendChild(meta);
  }
  meta.content = value ?? 'light dark';

  if (value) {
    document.documentElement.dataset.colorScheme = value;
  } else {
    delete document.documentElement.dataset.colorScheme;
  }
}

export function initTheme(): void {
  if (initialized || typeof window === 'undefined') return;
  initialized = true;

  systemDark.value = readSystemDark();
  storedScheme.value = readStoredScheme();
  syncDomColorScheme(storedScheme.value);

  if (typeof window.matchMedia === 'function') {
    const mql = window.matchMedia('(prefers-color-scheme: dark)');
    const onSystemChange = (e: MediaQueryListEvent) => {
      // Keep any explicit stored override intact; only update systemDark signal
      systemDark.value = e.matches;
    };
    if (typeof mql.addEventListener === 'function') {
      mql.addEventListener('change', onSystemChange);
    }
  }

  window.addEventListener('storage', (event) => {
    if (event.key === STORAGE_KEY) {
      const next =
        event.newValue === 'light' || event.newValue === 'dark' ? event.newValue : null;
      storedScheme.value = next;
      syncDomColorScheme(next);
    }
  });
}

export function useTheme() {
  initTheme();

  const resolvedTheme = computed<ResolvedTheme>(() => {
    if (storedScheme.value) return storedScheme.value;
    return systemDark.value ? 'dark' : 'light';
  });

  const isDark = computed(() => resolvedTheme.value === 'dark');

  function toggleTheme(): void {
    const currentSystem: ResolvedTheme = readSystemDark() ? 'dark' : 'light';
    systemDark.value = currentSystem === 'dark';

    const target: ResolvedTheme = resolvedTheme.value === 'dark' ? 'light' : 'dark';
    const nextStored: StoredScheme = target === currentSystem ? null : target;

    storedScheme.value = nextStored;
    try {
      if (nextStored === null) {
        localStorage.removeItem(STORAGE_KEY);
      } else {
        localStorage.setItem(STORAGE_KEY, nextStored);
      }
    } catch {
      // Still apply to current document even if storage is blocked
    }
    syncDomColorScheme(nextStored);
  }

  return {
    storedScheme,
    resolvedTheme,
    isDark,
    toggleTheme,
  };
}
