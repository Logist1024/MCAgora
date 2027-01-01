// Browser-only visual approximation. Frames come from Showcase; no game operations or requests.
const $ = id => document.getElementById(id)
const nav = document.querySelector('nav'), viewer = document.querySelector('iframe')
const {icons,frames} = content
const materials = {crest:'下界之星',book:'书',shop:'箱子',home:'橡木门',wallet:'金锭',mail:'纸',quest:'书与笔',compass:'指南针',guild:'蓝旗',back:'箭',close:'红染料',confirm:'绿染料',plus:'绿宝石',minus:'红砖',disabled:'屏障',wait:'时钟',selected:'绿玻璃板',grass:'草方块',here:'磁石',bread:'面包',border:'灰玻璃板',sound:'音符盒',all:'书架',star:'紫水晶'}
$('badge').src=icons.crest
const pages = ['book','shop','home','desktop','mobile','town']
let s, tab, timer, pack=true
function reset(officer=false, poor=false) {
  clearTimeout(timer)
  s={officer,poor,page:'book',history:[],balance:poor?6:1250,picked:new Set(),qty:4,sound:true}
  if(tab==='home'||tab==='shop') goto(tab)
  render()
}
function goto(page) {
  if(page===s.page)return
  const old=s.history.indexOf(page)
  if(old<0)s.history.push(s.page)
  else s.history.length=old
  s.page=page
}
function select(key) {
  const game=pages.indexOf(key)<3
  for(const b of nav.children) b.setAttribute('aria-pressed',b.dataset.key===key)
  $('game').hidden=!game
  $('stage').hidden=game
  const last=tab
  tab=key
  if(game){reset();return}
  viewer.className=key==='desktop'?'wide':key==='mobile'?'phone':''
  if(key==='town'||!['desktop','mobile'].includes(last)) viewer.srcdoc=key==='town'?content.town:content.hub
}
;['冒险手册','商店确认','家园选地','桌面首页','手机首页','星针广场'].forEach((label,i)=>{
  const b=document.createElement('button')
  b.dataset.key=pages[i]
  b.innerHTML=`<b>0${i+1}</b>${label}`
  b.onclick=()=>select(pages[i])
  nav.append(b)
})
function quote(cells) {
  const q=cells[22], unit=Number(q.lore[0].split(' ')[1]), amount=s.qty*unit
  const before=s.receipt??s.balance, after=before-amount
  q.name=q.name.replace(/× .+/,`× ${s.qty}`)
  q.lore.splice(2,3,`实付 ${amount.toFixed(2)}`,`可用 ${before.toFixed(2)}`,after<0?`还差 ${(-after).toFixed(2)}`:`余 ${after.toFixed(2)}`)
  if(s.receipt!=null||s.busy){
    for(const k of [20,24,30,32]) delete cells[k]
    cells[40]=s.busy?{icon:'wait',name:'正在预演，请稍候'}:{icon:'selected',name:'预演完成 · 未发货',action:'back'}
  }else{
    if(s.qty===1)cells[20]={icon:'disabled',name:'最少 1 件'}
    if(s.qty===64)cells[24]={icon:'disabled',name:'最多 64 件'}
    if(after<0)cells[40]={icon:'quest',name:`还差 ${(-after).toFixed(2)} · 看委托`,action:'quest',lore:['可减少数量或查看委托']}
    else cells[40].lore=q.lore
  }
  return `${q.name} · ${q.lore[2]}\n${cells[40].name}\n${after < 0 ? '可减少数量，或去林场赚金币。' : '仅在此页模拟钱包变化。'}`
}
function map(cells) {
  const deltas=[-9,1,9,-1], picked=s.picked
  const owned=Object.keys(cells).filter(k=>cells[k].lore?.[0]==='自家已占用').map(Number)
  const seen=new Set(owned.length?owned:[...picked].slice(0,1))
  for(const i of seen)for(const d of deltas)if(picked.has(i+d))seen.add(i+d)
  for(const i of picked){
    const c=cells[i]
    c.name=c.name.replace('可领','已选')
    if(i!==22)c.icon='selected'
    const edges=deltas.map((d,n)=>picked.has(i+d)?'':'北东南西'[n]).join('')
    c.lore=[s.bounds?'边线：'+(edges||'内部'):'每块 16 × 16 格','再点撤选']
  }
  const count=picked.size, capacity=owned.length?8:4
  const lines=[`用已有额度 ${Math.min(count,capacity-owned.length)} 块`]
  let cost=0, low=4
  for(const [high,price] of [[9,150],[16,350],[25,700],[36,1200]]){
    const n=Math.min(owned.length+count,high)-Math.max(capacity,low)
    if(n>0){lines.push(`第 ${low+1}–${high} 块：${n} × ${price}`);cost+=n*price}
    low=high
  }
  lines.push(`可用 ${s.balance}`,cost>s.balance?`还差 ${cost-s.balance}`:`预计余 ${s.balance-cost}`,'一次付清，免日租')
  cells[8].name=`已选 ${count} 块`
  cells[8].lore[0]=`面积 ${count*256} 格`
  cells[35].name=`扩建 ${cost} 金币`
  cells[35].lore=lines
  if(s.bounds)cells[17].name='收起边线'
  if(count)cells[44]=seen.size!==owned.length+count ? {icon:'disabled',name:s.officer?'请连边扩建原家园':'选地须连边'} :
    cost>s.balance?{icon:'quest',name:'缺钱 · 去委托',action:'quest'}:{icon:'confirm',name:'预演 · 不认领',action:'preview'}
  return `${cells[8].name} · ${cells[8].lore[0]}\n${cells[8].lore[1]}\n${cells[35].name}\n${lines.join('\n')}\n${cells[44].name}`
}
function render(){
  let key=s.page
  if(key==='book')key=s.officer?(s.poor?'poor':'book'):s.paused?'skipped':s.started?'started':'book'
  const {title,cells}=structuredClone(frames[Number(s.officer)+key])
  $('title').textContent=title
  $('pack').textContent=pack?'有包图标 · 切换':'无包材质 · 切换'
  $('role').textContent=s.officer?'熟手干部 · 切换':'新人散人 · 切换'
  $('funds').textContent=`${s.balance} 金币 · 换${s.poor?'充足':'缺钱'}样例`
  if(s.page!=='home')cells[8].name='可用 '+s.balance.toFixed(2)
  if(s.history.length)cells[45]={icon:'back',name:'返回 · '+frames[+s.officer+s.history.at(-1)].title.split(' · ')[1],action:'back'}
  cells[49].name='短音效 · '+(s.sound?'开':'关')
  cells[50].name='潜行换手 · '+(s.shortcut?'开':'关')
  if(s.poor)cells[52].name='换充足余额'
  if(s.page==='book'&&s.officer&&s.hidden){delete cells[14];cells[16].name='恢复常规建议'}
  if(s.tracked){
    if(cells[33]?.action==='quest')cells[33].name='已追踪 · 林场'
    if(s.page==='quest')cells[40]={icon:'selected',name:'已追踪 · 取消',action:'track'}
    if(s.page==='book'&&s.officer&&!s.hidden)cells[14]={icon:'quest',name:'追踪 · 林场',action:'quest'}
  }
  const tips={book:'从第一排建议开始，也可以直接去商店、家园和林场。下排可打开全部功能、切换声音和身份。',shop:'选择面包或指南针，核对单价、数量和实付。试试切换缺钱样例。',all:'只有干部能看到入会申请。',quest:'点击下方勾选追踪，返回保留上页选择。'}
  const info=s.page==='home'?map(cells):['bread','compass'].includes(s.page)?quote(cells):tips[s.page]||'可从左下角原页返回。'
  if(s.notice)cells[47]={icon:'star',name:s.notice}
  $('info').textContent=(s.notice?s.notice+'\n':'')+info
  const slots=$('slots')
  slots.replaceChildren()
  if(s.closed){
    const reopen=document.createElement('button')
    reopen.style.gridColumn='span 9';reopen.style.aspectRatio='auto';reopen.style.padding='24px'
    reopen.textContent='继续查看手册';reopen.onclick=()=>{s.closed=false;render()};slots.append(reopen);return
  }
  function detail(c){$('hover').textContent=c.name;$('details').textContent=[...c.lore||[],pack?'':'原版材质：'+materials[c.icon]].join('\n')}
  const plot=s.bounds&&s.picked.size?[...s.picked].at(-1):0
  detail(cells[s.page==='home'?plot:s.page==='shop'?20:s.page==='book'?10:s.page==='all'?11:22])
  for(let i=0;i<54;i++){
    const c=cells[i]
    const b=document.createElement(c?.name.trim()?'button':'span')
    slots.append(b)
    if(!c)continue
    if(pack){const img=new Image();img.src=icons[c.icon];img.alt='';b.append(img)}
    else{
      b.textContent=materials[c.icon];b.classList.add('tile')
      if(i!==8&&c.name.startsWith('已选 '))b.textContent=i===22?'脚下':'已选'
    }
    if(!c.name.trim())continue
    if(c.name.startsWith('已选 ')&&i!==8)b.classList.add('selected')
    if(c.icon==='disabled')b.classList.add('blocked')
    b.setAttribute('aria-label',c.name);b.dataset.slot=i
    b.onmouseenter=b.onfocus=()=>detail(c)
    if(!c.action||s.busy)b.setAttribute('aria-disabled','true')
    b.onclick=event=>{
      if(!c.action||s.busy){detail(c);return}
      click(c.action,i)
      if(event.detail===0)(slots.querySelector(`[data-slot="${i}"]`)??slots.querySelector('button'))?.focus()
    }
  }
}
function click(action,i){
  s.notice=''
  switch(action){
    case 'back':s.page=s.history.pop();break
    case 'handbook':goto('book');break
    case 'close':s.closed=true;break
    case 'sound':s.sound=!s.sound;break
    case 'shortcut':s.shortcut=!s.shortcut;break
    case 'role':return reset(!s.officer,s.poor)
    case 'funds':s.poor=!s.poor;s.balance=s.poor?6:1250;s.receipt=null;break
    case 'hide':s.hidden=!s.hidden;break
    case 'skip':s.paused=true;break
    case 'continue':case 'start':if(s.started&&!s.paused)goto('quest');else{s.started=true;s.paused=false};break
    case 'track':s.tracked=!s.tracked;break
    case 'bread':case 'compass':s.qty=4;s.receipt=null;goto(action);break
    case 'plus':s.qty++;break
    case 'minus':s.qty--;break
    case 'one':s.qty=1;break
    case 'max':s.qty=64;break
    case 'buy':{
      const unit=Number(frames['0'+s.page].cells[22].lore[0].split(' ')[1])
      s.busy=true;timer=setTimeout(()=>{s.busy=false;s.receipt=s.balance;s.balance-=unit*s.qty;render()},1000);break
    }
    case 'clear':s.picked.clear();s.bounds=false;break
    case 'bounds':s.bounds=!s.bounds;break
    case 'preview':s.bounds=true;s.notice='边线已标 · 未认领';break
    default:if(action.startsWith('land:')){if(!s.picked.delete(i))s.picked.add(i)}else goto(action)
  }
  render()
}
$('pack').onclick=()=>{pack=!pack;render()}
$('reset').onclick=()=>reset()
for(const key of ['funds','role'])$(key).onclick=()=>{if(!s.busy)click(key)}
select('book')
