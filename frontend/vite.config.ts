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
    // Preserve the browser's Host so the backend can recognize same-origin requests over LAN.
    proxy: {
      '/version': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: false,
        bypass(req) {
          const path = req.url?.split('?')[0]
          if (req.method === 'GET' && req.headers.accept?.includes('text/html')
            && /^\/version\/(config|merchant)\/?$/.test(path ?? '')) return '/index.html'
        }
      },
      '/api': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: false
      }
    }
  }
})
