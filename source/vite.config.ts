import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  base: './',
  plugins: [react()],
  build: {
    target: 'es2020',
    cssCodeSplit: true,
    chunkSizeWarningLimit: 1200,
    rollupOptions: {
      output: {
        manualChunks: {
          'vendor-react': ['react', 'react-dom'],
          'vendor-icons': ['lucide-react']
        }
      }
    }
  },
  server: {
    port: 5173,
    watch: {
      ignored: ['**/release/**', '**/test_sandbox/**', '**/.git/**']
    },
    proxy: {
      '/api': {
        target: process.env.GHOSTTUNES_API || 'http://127.0.0.1:3001', // a test server can be used for previews
        changeOrigin: true
      }
    }
  }
});
