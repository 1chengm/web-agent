import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { waSourceTaggerPlugin } from './vite-plugin-wa-source-tagger'

export default defineConfig({
  base: './',
  plugins: [waSourceTaggerPlugin(), vue()],
})
