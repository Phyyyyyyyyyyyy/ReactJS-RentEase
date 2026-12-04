import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// The RentEase API (Java: cd backend-java && mvnw spring-boot:run, or run.bat).
const backend = process.env.RENTEASE_API || 'http://127.0.0.1:8000';

export default defineConfig({
  plugins: [react(), tailwindcss()],
  build: {
    // The largest chunk is three.js for the 3D logo (~560 kB, ~140 kB gzipped). It is a lazy
    // import() fetched only by the sign-in and register pages, so it doesn't slow the app down.
    chunkSizeWarningLimit: 600,
  },
  server: {
    port: 5173,
    strictPort: true,
    // Forward API calls and uploaded files to the API server, so the browser
    // sees one origin and the session + CSRF cookies just work.
    proxy: {
      '/api': backend,
      '/media': backend,
    },
  },
});
