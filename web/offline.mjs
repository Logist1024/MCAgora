import {execFileSync} from 'node:child_process'
import {readFileSync,writeFileSync} from 'node:fs'

const read = path => readFileSync(path,'utf8')
const png = path => 'data:image/png;base64,' + readFileSync(path+'.png').toString('base64')
const frames = {}
const rows = execFileSync('java',['-Dstdout.encoding=UTF-8','-cp','../target/classes','review/Export.java'],{encoding:'utf8'})
const mapping = JSON.parse(read('../assets/m2/fallback.json'))
for(const line of rows.trimEnd().split(/\r?\n/)) {
  const [key,title,slot,icon,material,name,action,...lore] = line.split('\t')
  if(mapping[icon] !== material) throw Error('Unexpected fallback '+material)
  frames[key] ??= {title,cells:{}}
  frames[key].cells[slot] = {icon,name,action,lore:lore.filter(Boolean)}
}
const icons = Object.fromEntries(Object.keys(mapping).map(key=>[key,png('../assets/m2/icons/'+key)]))
const app = read('dist/sample/hub.js')
if (!app.includes('松露小筑') || app.includes('/api/summary')) throw Error('Expected isolated sample')
const hub = read('dist/sample/index.html')
  .replace(/<script .*?<\/script>/,()=>`<script type="module">${app.replaceAll('</script','<\\/script')}</script>`)
  .replace(/<link rel="stylesheet".*?>/,()=>`<style>${read('dist/sample/hub.css')}</style>`)
const town = read('../docs/ui/town/index.html')
  .replace(/<a .*?<\/a>/g,'').replace('src="plaza.png"','')
  .replace("$('full').href = view + '.png'",'images[view]')
  .replace('</script>',()=>`const images=${JSON.stringify({plaza:png('../docs/ui/town/plaza'),spawn:png('../docs/ui/town/spawn')})};update()</script>`)
const embedded = JSON.stringify({hub,town,frames,icons}).replaceAll('<','\\u003c')
const page = read('review/index.html').replace('/*DATA*/',()=>`const content=${embedded};`)
  .replace('/*GAME*/',()=>read('review/game.js'))
writeFileSync('../docs/ui/index.html',page)
console.log('Offline gallery:',Object.keys(frames).length,'Java frames,',Buffer.byteLength(page),'bytes')
