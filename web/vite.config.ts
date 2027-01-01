import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath } from 'node:url'
import { readFileSync } from 'node:fs'

// Select the adapter at build time. Neither a query string nor a runtime flag can enable fixtures.
export default defineConfig(({mode}) => {
  const sample = mode === 'sample'
  return {
    plugins: [vue(), {
      name: 'vue-license',
      transformIndexHtml(html) {
        const license = readFileSync(new URL('./node_modules/vue/LICENSE', import.meta.url), 'utf8')
        return html.replace('</head>', `<!-- Vue 3\n${license}-->\n  </head>`)
      }
    }], base: './',
    server: { fs: {allow: ['.', '../assets/m2']} },
    resolve: { alias: { '@source': fileURLToPath(new URL(`./src/${sample ? 'sample' : 'live'}.ts`, import.meta.url)) } },
    build: {
      outDir: sample ? 'dist/sample' : 'dist/live',
      assetsInlineLimit: 1024 * 1024,
      modulePreload: false,
      rollupOptions: {output: {entryFileNames: 'hub.js', assetFileNames: 'hub.[ext]'}},
    }
  }
})
