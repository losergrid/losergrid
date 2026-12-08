import path from 'node:path'
import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'
import { configDefaults } from 'vitest/config'

// The API serves /management/**, /status, /q/** and /{org}/{app}/**; the portal lives under /portal.
const api = 'http://localhost:8080'

export default defineConfig({
    base: '/portal/',
    plugins: [react(), tailwindcss()],
    resolve: { alias: { '@': path.resolve(import.meta.dirname, 'src') } },
    build: { outDir: 'dist' },
    server: {
        proxy: {
            '^/(?!portal(/|$))': { target: api, changeOrigin: true },
        },
    },
    test: {
        environment: 'jsdom',
        globals: true,
        setupFiles: ['./src/test/setup.ts'],
        css: false,
        // Playwright specs (e2e/) run under `npm run e2e`, not Vitest.
        exclude: [...configDefaults.exclude, 'e2e/**'],
    },
})
