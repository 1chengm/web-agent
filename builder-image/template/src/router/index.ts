import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'
import HomeView from '../views/HomeView.vue'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'home',
    component: HomeView,
  },
  // 兜底路由：防止单页中 <a href="#menu"> 等锚点被 Hash 路由识别为 /menu 时白屏
  {
    path: '/:pathMatch(.*)*',
    name: 'fallback',
    component: HomeView,
  },
]

const router = createRouter({
  history: createWebHashHistory(),
  routes,
  scrollBehavior(to) {
    if (to.hash) {
      return { el: to.hash, behavior: 'smooth' }
    }
    const sectionId = to.path.replace(/^\/+/, '')
    if (sectionId && /^[A-Za-z][A-Za-z0-9_-]*$/.test(sectionId)) {
      if (typeof document !== 'undefined' && document.getElementById(sectionId)) {
        return { el: `#${sectionId}`, behavior: 'smooth' }
      }
    }
    return { top: 0 }
  },
})

// 单页应用已挂载时，若 <a href="#menu"> 触发兜底路由，直接平滑滚至对应区块并保持在 #/，支持重复点击
router.beforeEach((to) => {
  if (to.name !== 'fallback' || typeof document === 'undefined') {
    return true
  }
  const sectionId = to.path.replace(/^\/+/, '')
  if (sectionId && /^[A-Za-z][A-Za-z0-9_-]*$/.test(sectionId)) {
    const target = document.getElementById(sectionId)
    if (target) {
      target.scrollIntoView({ behavior: 'smooth', block: 'start' })
      return { path: '/', replace: true }
    }
  }
  return true
})

export default router
