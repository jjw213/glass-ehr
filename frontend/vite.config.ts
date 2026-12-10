import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  server: {
    // dev: the browser talks to Vite (5173); 모든 /api 는 Spring 백엔드(backend/, 8080)로 보낸다.
    // 예전 Node 서버(4000)는 #82에서 지웠다. 화면별 경로를 옮긴 기록은 docs/PROGRESS.md(#11~#81)에 있다.
    proxy: {
      '/api': 'http://localhost:8080',
    },
    // 데모 데이터 테스트(org.test 등)가 frontend/ 밖의 backend 시드 SQL 을 ?raw 로 읽는다.
    fs: { allow: ['..'] },
  },
  test: {
    environment: 'jsdom',
    include: ['src/**/*.test.{ts,tsx}'],
    // 모바일 레이아웃 테스트(PeoplePage.test)가 global.css?raw 로 규칙을 읽는다. 기본값은 CSS를 빈 문자열로 바꾼다.
    css: { include: [/global\.css/] },
  },
});
