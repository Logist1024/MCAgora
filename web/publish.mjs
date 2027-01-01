import { readFile, mkdir, copyFile } from 'node:fs/promises'

const out = '../src/main/resources/web/hub'
const code = await readFile('dist/live/hub.js', 'utf8')
if (!code.includes('/api/summary') || !code.includes('/api/daily') || /松露小筑|青禾|\/api\/login/.test(code)) {
  throw Error('Production adapter check failed')
}
await mkdir(out, {recursive:true})
for (const file of ['index.html', 'hub.css', 'hub.js']) await copyFile(`dist/live/${file}`, `${out}/${file}`)
