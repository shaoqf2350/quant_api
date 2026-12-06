import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

export default defineConfig({
  plugins: [vue()],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  server: {
    port: 5180,
    proxy: {
      // 后端 R26 起只监听 HTTPS 8443；secure:false 表示接受本机私有 CA（qpf-ca.crt）签发的证书。
      // 生产/CI 请改为显式 ca 配置，不要长期关闭校验。
      '/api': { target: 'https://127.0.0.1:8443', changeOrigin: true, secure: false }
    }
  }
})
