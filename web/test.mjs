import {chromium} from 'playwright-core'
import assert from 'node:assert/strict'
import {mkdir,readFile} from 'node:fs/promises'
import {pathToFileURL} from 'node:url'
import {resolve} from 'node:path'

const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH})
console.log('Chromium',browser.version())
const errors=[]
const output='../docs/ui/screens'
await mkdir(output,{recursive:true})
async function open(width,height) {
  const page=await browser.newPage({viewport:{width,height},hasTouch:width<700,isMobile:width<700})
  page.setDefaultTimeout(4500)
  page.on('pageerror',e=>errors.push(e.message))
  page.on('console',m=>{if(m.text().includes('Content Security Policy'))errors.push(m.text())})
  return page
}
function text(page,selector,re){return page.locator(selector).innerText().then(value=>assert.match(value,re))}
async function widthOK(p){assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'overflow')}
try {
  const p=await open(1366,900)
  p.on('request',r=>{if(r.url().startsWith('http'))errors.push('Offline request: '+r.url())})
  await p.goto(pathToFileURL(resolve('../docs/ui/index.html')).href)
  const slot=i=>p.locator(`[data-slot="${i}"]`)
  const click=async(...slots)=>{for(const i of slots)await slot(i).click()}
  const tab=key=>p.click(`[data-key="${key}"]`)
  const shot=(page,name)=>page.screenshot({path:`${output}/${name}.png`})
  await text(p,'#title',/冒险手册/)
  await shot(p,'book')
  await click(12,10,10,40,45)
  assert.match(await slot(33).getAttribute('aria-label'),/已追踪/)
  await click(51,12); await text(p,'#title',/干部/)
  await click(45,16); assert.equal(await slot(14).count(),0)
  await click(48,15,45,46,51,49,50,53);await p.click('#slots button')
  assert.match(await slot(49).getAttribute('aria-label'),/关/)
  await tab('shop');await click(20,52);await text(p,'#info',/还差 10.00/)
  await p.click('#pack');await text(p,'#details',/原版材质/)
  await p.mouse.move(0,0);await shot(p,'shortfall')
  await click(24,40,45);await text(p,'#info',/还差 14.00/)
  await click(30,40);await text(p,'#info',/稍候/)
  await slot(40).evaluate(el=>el.click())
  await p.waitForFunction(()=>document.querySelector('#info').textContent.includes('预演完成'))
  await text(p,'#funds',/^2 金币/)
  await click(45,24,32);await text(p,'#info',/指南针 × 64/)
  await tab('home');await p.click('#pack');await p.click('#role')
  await click(22,24);await text(p,'#info',/连边/)
  await click(23,17);await slot(22).hover();await text(p,'#details',/边线/)
  await text(p,'#info',/扩建 500 金币/);await shot(p,'land')
  await click(44);await text(p,'#info',/未认领/);await click(24);await text(p,'#info',/扩建 150 金币/)
  await slot(2).hover();await text(p,'#details',/主城保护区/)
  await tab('desktop')
  const inner=p.frameLocator('iframe')
  await inner.locator('.focus').click();await inner.locator('dialog[open]').waitFor()
  await inner.locator('dialog button').click();await tab('mobile');await inner.locator('nav button').nth(2).click()
  await inner.locator('.balance').waitFor();await tab('town')
  await inner.locator('[data-view="spawn"]').click();await inner.locator('#spots button').nth(3).click()
  assert.equal(await inner.locator('#title').innerText(),'冒险大厅')
  await inner.locator('#scene').evaluate(img=>img.decode())
  await p.close()
  const phone=await open(320,568)
  await phone.goto(pathToFileURL(resolve('../docs/ui/index.html')).href)
  for(const sel of ['[data-key="home"]','#pack','[data-slot="22"]','[data-slot="17"]','[data-slot="23"]'])await phone.tap(sel)
  await text(phone,'#details',/边线：北东南/)
  assert(await phone.locator('#slots .tile').evaluateAll(nodes=>nodes.every(n=>n.scrollHeight<=n.clientHeight+1 && n.scrollWidth<=n.clientWidth+1)))
  await phone.tap('[data-slot="23"]');await text(phone,'#details',/边线：北东南西/)
  await phone.close()
  console.log('Offline: all six tabs, role, return, fallback, quantity, waiting, plots, landmarks OK')

  // No HTTP server, network or real accounts. Exercise both built adapters under their own origins.
  const viewports=[[1366,1000],[390,844],[320,568],[360,640],[375,667],[412,915],[430,932]]
  for(const live of [false,true])for(const [width,height] of live?[viewports[0]]:viewports) {
    const page=await open(width,height)
    const files=live?'../src/main/resources/web/hub':'dist/sample'
    const origin='http://127.0.0.1:49197'
    let status=401
    await page.route('**/*',async route=>{
      const req=route.request(), url=new URL(req.url())
      assert.equal(req.method(),'GET')
      assert.equal(url.origin,origin)
      if(url.pathname.startsWith('/api/')) {
        assert(live)
        if(status!==200) return route.fulfill({status,json:{ok:false}})
        if(url.pathname==='/api/daily')return route.fulfill({json:{ok:true,tasks:[{label:'钓鱼',progress:1,target:5,rewardCents:2500,completed:false}]}})
        assert.equal(url.pathname,'/api/summary')
        return route.fulfill({json:{ok:true,name:'测试旅人',online:false,asOf:0,timezone:'Asia/Shanghai',availableCents:1987,frozenCents:300}})
      }
      assert(['/hub/index.html','/hub/hub.css','/hub/hub.js'].includes(url.pathname))
      const file=url.pathname.split('/').at(-1)
      return route.fulfill({body:await readFile(`${files}/${file}`),contentType:({'index.html':'text/html; charset=utf-8','hub.css':'text/css','hub.js':'application/javascript'})[file],
        headers:{'Content-Security-Policy':"default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; base-uri 'none'; form-action 'self'"}})
    })
    await page.goto(`${origin}/hub/index.html`)
    if(live){
      await text(page,'.state p',/登录/);status=403;await page.click('.state button')
      await page.getByText(/核对权限/).waitFor();status=200;await page.click('.state button')
      await text(page,'.amount',/19.87/);await text(page,'.focus',/钓鱼/)
      assert.equal(await page.locator('.mail,select').count(),0)
      await page.click('.focus');assert.equal(await page.getAttribute('dialog a','href'),'/#daily')
      await page.keyboard.press('Escape');status=401;await page.click('.meta button')
      await text(page,'.state p',/登录/);assert.equal(await page.locator('.amount').count(),0)
    }else{
      await page.locator('.focus').waitFor();await widthOK(page)
      if(width===1366||width===390)await shot(page,width===1366?'desktop':'mobile')
      const focus=page.locator('.focus')
      if(width===1366){await focus.focus();await page.keyboard.press('Enter')}else await focus.tap()
      await text(page,'dialog[open]',/不用上交/)
      if(width===1366){await page.keyboard.press('Escape');assert(await focus.evaluate(b=>document.activeElement===b))}
      else{await page.locator('dialog button').tap();for(const n of [1,2,3,0])await page.locator('nav button').nth(n).tap()}
      for(const key of ['new','empty','loading','error']){
        await page.selectOption('select',key);await widthOK(page)
        if(key==='new'){await text(page,'.hero',/未入会/);await text(page,'.focus',/旧木桥/)}
        if(key==='new'&&width<700){
          assert(await page.evaluate(()=>document.querySelector('.more').getBoundingClientRect().bottom<=document.querySelector('nav').getBoundingClientRect().top),'next step covered by navigation')
          assert(await page.evaluate(()=>[...document.querySelectorAll('button,select')].every(el=>!el.offsetWidth||Math.min(el.offsetWidth,el.offsetHeight)>=44)),'small touch target')
        }
        if(key==='empty'){await page.click('.mail');await text(page,'dialog[open]',/没有待领/);await page.click('dialog button')}
        if(key==='loading'){await text(page,'h1',/正在读取/);assert.equal(await page.locator('.amount').count(),0)}
        if(key==='error'){await page.click('.state button');await text(page,'.hero',/青禾/)}
      }
    }
    assert(await page.evaluate(()=>[...document.images].every(i=>i.naturalWidth>0)))
    await page.close()
    console.log(live?'Production resources + intercepted API':'Preview states',width,'OK')
  }
  assert.deepEqual(errors,[])
}finally{await browser.close()}
