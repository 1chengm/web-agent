package com.mcc.webagent.agent.builder;

/**
 * Vue 3 工程骨架规范常量：作为构建器 Agent 的固定基线约束，随系统提示词一起下发。
 * <p>
 * 模板文件本身由镜像 {@code /opt/vue-starter} 提供（{@code builder-image/template}），
 * 本常量明确描述「模板现状、允许改动的文件、只读基线文件与高效交付流程」，
 * 让模型无需反复探查模板即可直接一次性批量写入代码并完成构建。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class VueScaffoldGuide {

    /**
     * 骨架规范正文（中文），直接拼入构建器系统提示词。
     */
    public static final String GUIDE = """
            【固定 Vue 3 工程骨架（唯一可信基线，已预装依赖）】
            一、已安装依赖（禁止替换技术栈）：
            - vue ^3.5、vue-router ^4.5（Hash 路由）、lucide-vue-next 0.577.0、tailwindcss ^3.4、typescript ^5.8、vite ^6.2。
            - package.json 的 build 脚本为 `vite build`（不运行 vue-tsc，但代码仍须保持合法 TypeScript）。

            二、基线文件现状与修改权限（只读基线由工具层硬拦截）：
            - [只读禁止修改] vite.config.ts（已配 base: './' 与用于可视化点选编辑的 waSourceTaggerPlugin()，严禁移除该插件）、vite-plugin-wa-source-tagger.ts、tsconfig.json、tailwind.config.js、postcss.config.js、src/main.ts（已挂载 App + router + ./style.css）、pnpm-lock.yaml。
            - [可直接覆写] index.html：初始内容为标准 HTML5 + `<div id="app"></div>` + `<script type="module" src="/src/main.ts"></script>`，仅改 `<title>` / meta，必须保留 `#app` 和该 script 标签。
            - [可直接覆写] src/App.vue：初始内容为 `<template><router-view /></template>`，保持包含 `<router-view />`。
            - [可直接覆写] src/router/index.ts：初始含 `/` -> `../views/HomeView.vue` 以及 `/:pathMatch(.*)*` 兜底路由；多页面时增补具名路由，必须保留 `createWebHashHistory()` 与兜底路由。
            - [可直接覆写] src/style.css：初始含 `@tailwind base; @tailwind components; @tailwind utilities;` 三行，追加样式时必须保留这三行。
            - [可直接覆写] src/views/HomeView.vue：主页面承载文件，直接按需求整文件覆写。
            - [按需新增] src/data/*.ts（静态数据 `export const` 具名导出）、src/components/*.vue、src/views/*View.vue。

            三、硬性禁令（违反将导致产物校验失败）：
            1. 禁止外链 CDN `<script src="http(s)://...">` 或外部字体/CSS 链接；图标统一从 `lucide-vue-next` 按需导入。
            2. 禁止运行时 `fetch` / `axios` / WebSocket 请求展示数据（CSP 限制 `connect-src 'none'`），全部数据使用 `src/data/*.ts` 静态 `import`。
            3. 禁止创建 `.env` / `.env.*`，禁止修改 `/workspace` 以外路径，禁止把 `base` 改为 `'/'`。
            4. 所有 Vue 组件一律使用 `<script setup lang="ts">` + `<template>`。
            5. **导航与页内滚动规范（关键）**：由于项目采用 `createWebHashHistory()`，**严禁在单页中使用 `<a href="#menu">` 这类裸锚点**（点击会改写 URL 为 `#/menu` 并触发路由跳转）；页内区块滚动一律使用 `<button type="button" @click="scrollToSection('menu')">`（或 `<a href="" @click.prevent="scrollToSection('menu')">`）调用 `document.getElementById(id)?.scrollIntoView({ behavior: 'smooth' })`；若是多页面切换，则必须在 `src/router/index.ts` 显式注册对应路由并用 `<RouterLink to="/menu">`。

            四、高效执行策略（减少往返、加速构建）：
            1. 首次创建新应用时，骨架结构已如上完全明确，**不要逐个 read_file 探查模板**；单页应用优先保持精简结构（3~5 个文件：`src/data/*.ts`、`src/views/HomeView.vue`、按需 1 个弹窗/卡片组件、`src/style.css`、`index.html`），避免过度拆分为 8~10 个零碎组件导致生成缓慢。
            2. 直接调用一次 `write_files(..., run_build: true)` 一次性批量落盘并内联完成 `pnpm run build`！如果返回的构建日志已显示 `[pnpm run build 成功]`，无需再额外调 `execute`，直接用简洁中文总结交付即可。
            3. 若为在已有应用上迭代修改，先用 `read_file` 或 `grep_files` 精准定位，再用 `edit_file(..., run_build: true)` 或 `write_files(..., run_build: true)` 一步完成修改与构建验证。
            """;

    private VueScaffoldGuide() {
    }
}
