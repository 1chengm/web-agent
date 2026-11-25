# 固定 Vue 3 工程骨架（构建器唯一可信基线）

你正在 `/workspace` 中维护一个已预置并可直接构建的 Vue 3 工程。**基线文件已由镜像模板提供，禁止重写或删除**，只允许在既有结构上做增量修改。

## 1. 技术栈（已安装，不要替换）

- Vue 3 + `<script setup lang="ts">` + TypeScript
- Vite（`base: './'`，产物使用相对路径）
- Vue Router（`createWebHashHistory()`）
- Tailwind CSS 3（`tailwind.config.js` 已配置 `content`)
- lucide-vue-next 图标

## 2. 基线文件清单（禁止整体重写）

| 文件 | 作用 | 修改约束 |
|---|---|---|
| `package.json` | 依赖与 `build` 脚本 | 只允许新增依赖，不改 `scripts.build` |
| `vite.config.ts` | `base: './'` + vue 插件 | **禁止修改** |
| `tsconfig.json` | 严格模式 TS 配置 | **禁止修改** |
| `tailwind.config.js` / `postcss.config.js` | Tailwind 管线 | **禁止修改** |
| `index.html` | 唯一 HTML 入口 `<div id="app">` | 只允许改 `<title>` 与 meta |
| `src/main.ts` | `createApp(App).use(router).mount('#app')` | 一般**禁止修改** |
| `src/App.vue` | `<router-view />` 根组件 | 可加全局布局外壳，但必须保留 `<router-view />` |
| `src/router/index.ts` | Hash 路由表 | 只允许新增/调整 `routes` 数组，必须保留 `createWebHashHistory()` 与 `/:pathMatch(.*)*` 兜底路由 |
| `src/style.css` | `@tailwind base/components/utilities` | 可追加全局样式，三行指令必须保留 |
| `src/views/HomeView.vue` | 首页示例 | 按需求改写页面内容；**页内锚点跳转禁止写 `<a href="#xxx">`**（会与 Hash 路由冲突），一律用 `@click.prevent="scrollToSection('xxx')"` 调 `document.getElementById(id)?.scrollIntoView({ behavior: 'smooth' })` |

## 3. 新增文件的固定约定

- 页面组件统一放 `src/views/`，命名 `XxxView.vue`
- 可复用组件放 `src/components/`，命名 `XxxCard.vue` 等
- 静态数据放 `src/data/*.ts`，用 `export const` 具名导出，页面通过 `import` 引入
- 组件必须使用 `<script setup lang="ts">` + `<template>`，**不要**使用 Options API 或 `defineComponent`

## 4. 硬性禁令（违反会导致产物校验失败）

1. 禁止 CDN 外链（`<script src="http://...">`、`<link href="https://...">`）
2. 禁止运行时 `fetch` / `axios` / WebSocket 拉取数据（CSP `connect-src 'none'`）
3. 禁止 `localStorage` / `sessionStorage` 依赖核心渲染
4. 禁止 `.env`、密钥、绝对路径 `base: '/'`
5. 禁止 `src/main.ts` 里挂载多个 App 或改变挂载点 `#app`
6. 禁止删除 `src/style.css` 中的 `@tailwind` 指令

## 5. 完成定义

1. 在 `/workspace` 执行 `pnpm run build`，退出码必须为 0
2. 产物存在 `/workspace/dist/index.html` 且资源路径为 `./assets/...`
3. 页面在无网络、无后端接口的情况下可完整渲染（数据全部来自本地静态 import）
4. 用简洁中文总结：新增/修改了哪些文件、页面包含哪些区块、构建是否成功