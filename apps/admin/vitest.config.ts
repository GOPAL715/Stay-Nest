import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

/**
 * Vitest config — StayNest admin/host portal.
 *
 * Kept separate from `vite.config.ts` on purpose so the production build
 * configuration stays exactly as it was.
 */
export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    globals: false,
    setupFiles: ['./src/test/setup.ts'],
    css: false,
    restoreMocks: true,
    coverage: {
      provider: 'v8',
      reporter: ['text-summary', 'html'],
      exclude: [
        'src/main.tsx',
        'src/test/**',
        'src/vite-env.d.ts',
        '**/*.config.{ts,js}',
      ],
    },
  },
});
