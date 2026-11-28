import { readFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { Agent } from 'node:https'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// https://vite.dev/config/
export default defineConfig(({ command }) => {
  const config = { plugins: [react()] }
  if (command === 'serve') {
    const certDir = join(homedir(), '.certs')
    const cert = readFileSync(join(certDir, 'localhost.pem'))
    const backend = {
      target: 'https://127.0.0.1:8080',
      changeOrigin: true,
      agent: new Agent({
        ca: cert,
        allowPartialTrustChain: true,
      }),
    }
    config.server = {
      port: 5173,
      allowedHosts: [
        'unaired-bartender-radiantly.ngrok-free.dev'
      ],      
      
      hmr: false,
      
      https: {
        key: readFileSync(join(certDir, 'localhost-key.pem')),
        cert,
      },
      proxy: { '/api': backend, '/logout': backend },
    }
  }
  return config
})
