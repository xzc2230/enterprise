import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  server: {
    port: 5173,
    proxy: {
      '/version': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: true,
        bypass(req) {
          const path = req.url?.split('?')[0]
          if (req.method === 'GET' && req.headers.accept?.includes('text/html')
            && /^\/version\/(config|merchant)\/?$/.test(path ?? '')) return '/index.html'
        }
      },
      '/api': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: true
      }
    }
  }
})
