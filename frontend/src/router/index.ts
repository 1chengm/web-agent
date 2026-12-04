import { createRouter, createWebHistory, type Router } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import ForgotPasswordView from '@/views/ForgotPasswordView.vue';
import LoginView from '@/views/LoginView.vue';
import OAuthCallbackView from '@/views/OAuthCallbackView.vue';
import RegisterView from '@/views/RegisterView.vue';
import WorkspaceView from '@/views/WorkspaceView.vue';

export const routes = [
  {
    path: '/login',
    name: 'login',
    component: LoginView,
    meta: { guestOnly: true, title: '登录 | Epsilon' },
  },
  {
    path: '/register',
    name: 'register',
    component: RegisterView,
    meta: { guestOnly: true, title: '注册账号 | Epsilon' },
  },
  {
    path: '/forgot-password',
    name: 'forgot-password',
    component: ForgotPasswordView,
    meta: { guestOnly: true, title: '找回密码 | Epsilon' },
  },
  {
    path: '/oauth/:provider/callback',
    name: 'oauth-callback',
    component: OAuthCallbackView,
    meta: { title: '第三方授权 | Epsilon' },
  },
  {
    path: '/',
    name: 'workspace',
    component: WorkspaceView,
    meta: { requiresAuth: true, title: '工作台 | Epsilon' },
  },
  {
    path: '/c/:conversationId',
    name: 'conversation',
    component: WorkspaceView,
    meta: { requiresAuth: true, title: '会话工作台 | Epsilon' },
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/',
  },
];

export function setupAuthGuards(targetRouter: Router): void {
  targetRouter.beforeEach(async (to) => {
    const authStore = useAuthStore();
    if (!authStore.hydrated) {
      await authStore.hydrateSession();
    }

    if (to.meta.requiresAuth && !authStore.isAuthenticated) {
      return { name: 'login', query: { redirect: to.fullPath } };
    }

    if (to.meta.guestOnly && authStore.isAuthenticated) {
      return { name: 'workspace' };
    }

    return true;
  });

  targetRouter.afterEach((to) => {
    if (typeof document !== 'undefined' && typeof to.meta.title === 'string') {
      document.title = to.meta.title;
    }
  });
}

export function createAppRouter(history = createWebHistory()): Router {
  const router = createRouter({
    history,
    routes,
  });
  setupAuthGuards(router);
  return router;
}

const router = createAppRouter();

export default router;
