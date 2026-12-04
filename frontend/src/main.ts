import { createApp } from 'vue';
import { createPinia } from 'pinia';
import App from './App.vue';
import router from './router';
import { configureApiClient } from './api/client';
import { useAuthStore } from './stores/auth';
import './style.css';

const app = createApp(App);
const pinia = createPinia();

app.use(pinia);
app.use(router);

configureApiClient({
  getToken: () => useAuthStore(pinia).token,
  onUnauthorized: () => {
    const authStore = useAuthStore(pinia);
    authStore.clearSession();
    const current = router.currentRoute.value;
    if (
      current.name !== 'login' &&
      current.name !== 'register' &&
      current.name !== 'forgot-password' &&
      current.name !== 'oauth-callback'
    ) {
      void router.push({
        name: 'login',
        query: { redirect: current.fullPath },
      });
    }
  },
});

app.mount('#app');
