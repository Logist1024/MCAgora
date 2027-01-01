// Only for the isolated loopback server started by lab.py. No credentials are printed or persisted.
const mc = require('minecraft-protocol');
const nbt = require('prismarine-nbt');
const data = require('minecraft-data')('26.1.2');
const { createInterface } = require('node:readline');
const { setTimeout: delay } = require('node:timers/promises');
const host = '127.0.0.1';
const port = Number(process.argv[2]);
const origin = `http://${host}:${Number(process.argv[3])}`;
const players = new Map();
let browser;
const log = v => process.stdout.write(JSON.stringify(v) + '\n');
const text = x => typeof x === 'string' ? x : Array.isArray(x) ? x.map(text).join('') :
  x && typeof x === 'object' ? (x.text || x.translate || '') + text(x.extra) : '';
async function until(fn, label, timeout = 10000) {
  const end = Date.now() + timeout;
  do { const r = fn(); if (r) return r; await delay(70); } while (Date.now() < end);
  throw new Error('timeout: ' + label);
}
function connect(name) {
  if (!/^M1Test[A-C]$/.test(name)) throw Error('invalid test name');
  const p = players.get(name) || {};
  const c = mc.createClient({host, port, username:name, version:'26.1', auth:'offline',
    clientSettings:{viewDistance:3,locale:'zh_cn',enableServerListing:false}});
  Object.assign(p,{c,ready:false,ended:false,lines:[],items:[],window:null,entities:{}});
  players.set(name,p);
  c.on('error', e=>{p.error=e.name});
  c.on('end',()=>{ p.ended=true; p.ready=false; clearInterval(p.tick); });
  c.on('kick_disconnect',()=>{p.error='server disconnected client'});
  c.on('position', packet=>{
    const {x,y,z,yaw,pitch,teleportId}=packet;
    c.write('teleport_confirm',{teleportId});
    c.write('position_look',{x,y,z,yaw,pitch,flags:{onGround:true}});
    if(!p.ready){c.write('player_loaded',{});p.tick=setInterval(()=>{if(!p.ended)c.write('tick_end',{})},50)}
    p.ready=true;
  });
  c.on('chunk_batch_finished',()=>c.write('chunk_batch_received',{chunksPerTick:5}));
  c.on('spawn_entity', packet=>{p.entities[data.entities[packet.type]?.name]=packet.entityId});
  c.on('system_chat', packet=>{
    const msg=text(nbt.simplify(packet.content)).replace(/§./g,'');
    if(p.loginPending && msg.includes('网页登录令牌')) {
      p.loginPending=false;
      p.loginInput=msg.match(/[a-f0-9]{48}/)?.[0];
      return;
    }
    if(!msg.includes('令牌'))p.lines.push(msg.replace(/[a-f0-9]{48,}/gi,'[redacted]'));
  });
  c.on('open_window', w=>{p.window={id:w.windowId,title:text(nbt.simplify(w.windowTitle)),items:[]}});
  c.on('close_window',()=>{p.window=null});
  c.on('window_items', w=>{
    if(w.windowId===0)p.items=w.items;
    if(p.window?.id===w.windowId)Object.assign(p.window,{items:w.items,stateId:w.stateId});
  });
  c.on('set_slot', w=>{
    if(w.windowId===0)p.items[w.slot]=w.item;
    if(p.window?.id===w.windowId){p.window.items[w.slot]=w.item;p.window.stateId=w.stateId;}
  });
  c.on('set_player_inventory', w=>{p.items[w.slotId < 9 ? 36 + w.slotId : w.slotId]=w.contents});
  return p;
}
const command=(p,command)=>p.c.write('chat_command',{command});
const item=i=>i?.itemCount ? {type:data.items[i.itemId]?.name,qty:i.itemCount,meta:(i.components||[]).map(x=>x.type)} : null;
async function login(p,mobile) {
  if(!browser) {
    const { chromium }=require('playwright-core');
    const binary=(await import(require('node:url').pathToFileURL(require.resolve('@sparticuz/chromium')).href)).default;
    browser=await chromium.launch({executablePath:await binary.executablePath(),args:['--disable-gpu','--no-zygote','--disable-software-rasterizer'],headless:true});
  }
  const page=p.page=await browser.newPage({viewport:mobile?{width:390,height:844}:{width:1366,height:850},isMobile:mobile,hasTouch:mobile,locale:'zh-CN'});
  await page.route('**/*',route=>new URL(route.request().url()).origin===origin ? route.continue() : route.abort());
  await page.goto(origin);
  p.loginPending=true;
  command(p,'web token');
  await until(()=>p.loginInput,'test player login prompt');
  await page.locator('#token').fill(p.loginInput);
  p.loginInput=null;
  await page.locator('#btn-login').click();
  await page.locator('#modalRoot [data-m="ok"]').click({timeout:7000});
  await page.locator('#viewRoot .stat-value').first().waitFor({timeout:6000});
  return {name:await page.locator('#who').innerText(),overview:await page.locator('.stat-card').first().innerText(),width:await page.evaluate(()=>innerWidth)};
}
async function call(p,path,body) {
  if(!path.startsWith('/api/')||path.includes('login'))throw Error('invalid test route');
  return p.page.evaluate(({path,body})=>body?api(path,{method:'POST',body}):api(path),{path,body});
}
async function handle({name,op,args}) {
  let p=players.get(name);
  switch(op){
    case 'join':
      p=connect(name);
      await until(()=>{if(p.ended)throw Error(p.error||'disconnected');return p.ready},'position',25000);
      return {protocol:data.version.version,ready:p.ready};
    case 'leave':
      p.c.end();await until(()=>p.ended,'client logout');return true;
    case 'command':
      p.lines=[];command(p,args[0]);
      if(!args[1])return true;
      return until(()=>p.lines.find(x=>x.includes(args[1])),args[1]).catch(e=>{throw Error(e.message+'; received: '+p.lines.slice(-3).join(' / '))});
    case 'chat':p.c.chat(args[0]);return true;
    case 'messages':return p.lines;
    case 'slot':p.c.write('held_item_slot',{slotId:args[0]});return true;
    case 'items':return p.items.map(item);
    case 'window':return p.window && {title:p.window.title,items:p.window.items.map(item)};
    case 'click':{
      const w=p.window;
      if(!w?.items[args[0]]?.itemCount)throw Error('missing inventory button');
      p.c.write('window_click',{windowId:w.id,stateId:w.stateId,slot:args[0],mouseButton:0,mode:0,changedSlots:[],cursorItem:null});
      return true;
    }
    case 'attack':{
      const target=await until(()=>p.entities[args[0]],'monster spawn');
      p.c.write('attack',{entityId:target});return true;
    }
    case 'login':return login(p,Boolean(args[0]));
    case 'api':return call(p,...args);
    case 'race':return Promise.all(args.map(([who,path,body])=>call(players.get('M1Test'+who),path,body)));
    case 'delayed':{
      const [path,body,timeout]=args;
      if(path!=='/api/shop/sell')throw Error('unexpected timing test');
      const started=p.page.waitForRequest(req=>req.url()===origin+path,{timeout:5000});
      p.request=timeout?p.page.evaluate(async ({path,body,timeout})=>{
        try {
          const res=await fetch(path,{method:'POST',headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},
            signal:AbortSignal.timeout(timeout),body:JSON.stringify(body)});
          return res.json();
        } catch(e){return {aborted:e.name==='TimeoutError'}}
      },{path,body,timeout}):call(p,path,body);
      p.request.catch(()=>{});
      await started;
      return true;
    }
    case 'response':return p.request;
    case 'displayedBalance':return p.page.locator('#balance').innerText();
    case 'mobileSale':{
      const pg=p.page;
      await pg.locator('#nav-shop').tap({timeout:7000});
      await pg.locator('[data-action="shop-sell-slot"][data-slot="0"]').tap({timeout:7000});
      const response=pg.waitForResponse(r=>r.url()===origin+'/api/shop/sell',{timeout:7000});
      const refresh=pg.waitForResponse(r=>r.url()===origin+'/api/overview',{timeout:7000});
      await pg.locator('#modalRoot [data-m="ok"]').tap({timeout:7000});
      await refresh;
      await pg.locator('#shopItems .wikitable').waitFor({timeout:5000});
      return (await response).json();
    }
    case 'shopUI':{
      const pg=p.page;
      const click=selector=>pg.locator(selector).first().click({timeout:7000});
      await click('#nav-shop');
      await click('[data-action="shop-buy"][data-mat="BREAD"][data-qty="1"]');
      const result=pg.waitForResponse(r=>r.url()===origin+'/api/shop/buy',{timeout:10000});
      const refresh=pg.waitForResponse(r=>r.url()===origin+'/api/overview',{timeout:10000});
      await click('#modalRoot [data-m="ok"]');
      await refresh;
      await pg.locator('#shopItems .wikitable').waitFor({timeout:5000});
      return (await result).json();
    }
    case 'exit':
      for(const q of players.values()){if(!q.ended)q.c.end();}
      if(browser)await browser.close();return true;
    default:throw Error('unknown command');
  }
}
// Reuse the same loopback-only protocol and web login path in later acceptance suites.
module.exports={connect,login,command,until,text,handle};
if(require.main===module)(async()=>{
  for await(const line of createInterface({input:process.stdin})){
    const job=JSON.parse(line);
    try { log({result:await handle(job)}); }catch(e){log({error:e.name+': '+e.message.split('\n')[0].replace(/[a-f0-9]{32,}/gi,'[redacted]')});}
    if(job.op==='exit')break;
  }
  process.exit(0);
})();
