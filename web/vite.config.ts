import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    strictPort: true,
    // 브라우저는 5173에만 요청하고, 개발 서버가 8080으로 넘겨 준다(CORS 불필요).
    // changeOrigin: false로 Host 헤더를 그대로 둬야 Spring이 Origin과 비교해 같은 출처로 본다.
    proxy: {
      '/api': { target: 'http://localhost:8080', changeOrigin: false },
      // 3단계 WebSocket에서 사용
      '/ws': { target: 'ws://localhost:8080', ws: true, changeOrigin: false },
    },
  },
})
