import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'

// In development the dashboard runs on Vite (http://localhost:5173) and calls the tracker on :8080.
// Same origin in production: the built files are served by the Spring Boot app itself.
export default defineConfig({
  plugins: [vue()],
  server: {
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true,
  },
  test: {
    include: ['src/**/*.test.ts'],
  },
})
