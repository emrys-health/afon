import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react()],
  // the tests are outside this directory, as Maven has it, so what they import from node_modules is looked for from here
  resolve: {
    dedupe: ['vitest'],
  },
  test: {
    dir: '../../test/frontend',
  },
  build: {
    // where Spring serves static files from
    outDir: '../../../target/classes/static',
    emptyOutDir: true,
  },
  server: {
    // in development, the running portal answers these
    proxy: {
      '/api': 'http://127.0.0.1:8470',
      '/login': 'http://127.0.0.1:8470',
      '/theme': 'http://127.0.0.1:8470',
    },
  },
});
