import { fileURLToPath, URL } from 'node:url';
import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';
import tailwindcss from '@tailwindcss/vite';

const BACKEND_TARGET = 'http://127.0.0.1:8080';

export default defineConfig({
  plugins: [vue(), tailwindcss()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (id.includes('node_modules/docx-preview') || id.includes('node_modules/jszip')) {
            return 'preview-docx';
          }
          if (id.includes('node_modules/xlsx')) {
            return 'preview-excel';
          }
          if (id.includes('node_modules/pptx-preview') || id.includes('node_modules/echarts') || id.includes('node_modules/zrender')) {
            return 'preview-pptx';
          }
          if (id.includes('node_modules/highlight.js')) {
            return 'syntax-highlight';
          }
          return undefined;
        },
      },
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: BACKEND_TARGET,
        changeOrigin: true,
        ws: true,
        timeout: 0,
        proxyTimeout: 0,
        configure(proxy) {
          proxy.on('proxyReq', (proxyReq, req) => {
            if (req.url?.includes('/events')) {
              proxyReq.setHeader('Accept-Encoding', 'identity');
            }
          });
          proxy.on('proxyRes', (proxyRes, req) => {
            const contentType = proxyRes.headers['content-type'];
            const isSse =
              req.url?.includes('/events') ||
              (typeof contentType === 'string' && contentType.includes('text/event-stream'));
            if (isSse) {
              proxyRes.headers['cache-control'] = 'no-cache, no-transform';
              proxyRes.headers['x-accel-buffering'] = 'no';
            }
          });
        },
      },
      '/sites': {
        target: BACKEND_TARGET,
        changeOrigin: true,
        ws: true,
      },
      '/sites-preview': {
        target: BACKEND_TARGET,
        changeOrigin: true,
        ws: true,
      },
    },
  },
});
