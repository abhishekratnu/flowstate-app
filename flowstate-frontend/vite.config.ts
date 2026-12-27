import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

// in development the pages come from Vite and everything else from the running app
const app = 'http://127.0.0.1:8080'

export default defineConfig({
  plugins: [react()],
  server: { proxy: { '/api': app, '/hooks': app, '/oauth': app, '/login': app, '/logout': app, '/default-ui.css': app } },
  build: { chunkSizeWarningLimit: 1000 }, // one file: it is served from the same machine
  test: { environment: 'jsdom', setupFiles: './src/test-setup.ts' },
})
