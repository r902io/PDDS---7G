
import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig, loadEnv, type ProxyOptions } from 'vite';

/**
 * Proxy de /api hacia el backend Spring Boot.
 *
 * Se mantiene SSE sin timeouts ni almacenamiento en búfer.
 */
function proxyBackend(destino: string): Record<string, ProxyOptions> {
  return {
    '/api': {
      target: destino,
      changeOrigin: true,
      timeout: 0,
      proxyTimeout: 0,
      configure: (proxy) => {
        proxy.on('proxyReq', (req, origen) => {
          if (origen.url?.startsWith('/api/simulacion/eventos')) {
            req.setHeader('Accept', 'text/event-stream');
            req.setHeader('Accept-Encoding', 'identity');
          }
        });

        proxy.on('proxyRes', (res) => {
          const tipo = String(res.headers['content-type'] ?? '');

          if (tipo.includes('text/event-stream')) {
            res.headers['cache-control'] = 'no-cache, no-transform';
            res.headers['x-accel-buffering'] = 'no';
            delete res.headers['content-length'];
          }
        });
      },
    },
  };
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const destino = (env.VITE_BACKEND_URL || 'http://localhost:8080').replace(/\/$/, '');

  return {
    base: './',

    plugins: [react(), tailwindcss()],

    server: {
      // Escuchar conexiones locales y del túnel
      host: '0.0.0.0',
      port: 3000,
      strictPort: true,

      // Autorizar exclusivamente el dominio público de Tailscale
      allowedHosts: [
        'rodrigo.tail185f88.ts.net',
      ],

      // Mantener el proxy del backend
      proxy: proxyBackend(destino),
    },

    preview: {
      proxy: proxyBackend(destino),
      allowedHosts: [
        'rodrigo.tail185f88.ts.net',
      ],
    },

    build: {
      outDir: 'dist',
      emptyOutDir: true,
    },
  };
});
