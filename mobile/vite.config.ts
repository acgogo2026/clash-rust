import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  plugins: [react(), {
    name: 'development-csp',
    transformIndexHtml: (html, context) => context.server
      ? html.replace(/\s*<meta http-equiv="Content-Security-Policy"[^>]*>/, '')
      : html,
  }],
  base: './',
  build: { target: 'chrome100', outDir: 'dist' },
})
