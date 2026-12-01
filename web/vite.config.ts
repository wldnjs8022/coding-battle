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
  build: {
    // Monaco 편집기 청크(CodeEditor-*.js)는 4MB쯤 된다. 문제 화면에 들어갈 때만 따로 받는 청크라서
    // 경고 기준(기본 500kB)을 그 위로 올렸다. 앱 코드 청크(index-*.js)는 500kB 아래다.
    chunkSizeWarningLimit: 4500,
  },
})
