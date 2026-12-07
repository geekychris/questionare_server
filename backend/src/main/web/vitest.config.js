import { defineConfig } from 'vitest/config';
import { fileURLToPath } from 'node:url';

const resources = fileURLToPath(new URL('../resources', import.meta.url));

export default defineConfig({
  resolve: {
    // The browser loads these by absolute URL; in tests they map onto the source files.
    alias: [
      { find: /^\/r\/assets\//, replacement: `${resources}/respondent/` },
      { find: /^\/builder\/assets\//, replacement: `${resources}/builder/` },
    ],
  },
  test: {
    environment: 'jsdom',
    include: ['tests/**/*.test.js'],
  },
});
