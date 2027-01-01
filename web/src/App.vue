<script setup lang="ts">
import { computed, nextTick, ref, shallowRef } from 'vue'
import {source} from '@source'
import {money, type Snapshot, type Goal} from './model'
import Icon from './Icon.vue'

const scenarios = source.scenarios
const scenario = ref('settled')
const data = shallowRef<Snapshot>()
const error = ref('')
const next = computed(() => data.value?.goals.find(t => !t.completed))
const done = computed(() => data.value?.goals.filter(t => t.completed).length)
const pane = ref('首页')
const tabs = [['book','首页'], ['quest','目标'], ['wallet','资产'], ['mail','动态']]
const dialog = ref<HTMLDialogElement>()
const detail = ref<{icon: string; title: string; text: string; goal?: Goal; route?: string}>()
let request = 0

async function load() {
  const id = ++request
  dialog.value?.close()
  detail.value = undefined
  data.value = undefined
  error.value = ''
  scrollPositions.clear()
  pane.value = '首页'
  try {
    const result = await source.load(scenario.value)
    if (request === id) data.value = result
  } catch (e) {
    if (request === id) error.value = e instanceof Error && /[\u4e00-\u9fff]/.test(e.message)
      ? e.message : '连接中断，请检查网络并重试。'
  }
}
const scrollPositions = new Map<string,number>()
load()
// Revalidate on tab return, including back-forward cache restoration after logging out elsewhere.
if (!scenarios) {
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) {
      request++
      dialog.value?.close()
      detail.value = data.value = undefined
    } else load()
  })
  window.addEventListener('pageshow', e => { if (e.persisted) load() })
}
function retry() {
  if (scenarios) scenario.value = 'settled'
  load()
}
function clock(d: Snapshot) {
  return new Intl.DateTimeFormat('zh-CN', {hour:'2-digit', minute:'2-digit', hour12:false, timeZone:d.timezone}).format(d.asOf)
}
async function show(icon: string, title: string, text: string, route?: string, goal?: Goal) {
  detail.value = {icon,title,text,route,goal}
  await nextTick()
  dialog.value?.showModal()
}
function openGoal(goal: Goal) {
  show(goal.icon ?? 'quest', goal.label, goal.note ?? (goal.completed ? '此项目标已完成。' : '在游戏内继续，完成后刷新查看进度。'), 'daily', goal)
}
function mail() {
  const s = data.value!
  show('mail', '我的邮箱', !s.mailCount ? '没有待领邮件。背包满时，留意退回的物品。' :
    `还有 ${s.mailCount} 封待领邮件。${s.online ? '领取前请留出背包空位。' : '请先在游戏内上线，再领取邮件。'}`, 'mail')
}
async function go(name: string) {
  scrollPositions.set(pane.value, window.scrollY)
  pane.value = name
  await nextTick()
  window.scrollTo(0, scrollPositions.get(name) ?? 0)
}
</script>
<template>
  <header><div class="wrap mast">
    <Icon name="crest"/><strong>McAgora</strong><span class="brand">冒险者中心</span>
    <label v-if="scenarios">样板
      <select v-model="scenario" aria-label="切换样板状态" @change="load">
        <option v-for="(text,key) in scenarios" :key="key" :value="key">{{text}}</option>
      </select>
    </label>
    <a v-else href="/">返回控制台</a>
  </div></header>

  <main v-if="data" class="wrap" :data-pane="pane">
    <section class="hero">
      <div class="eyebrow"><i :class="{offline: !data.online}"></i>游戏{{data.online ? '在线' : '离线'}}
        <span v-if="scenarios">{{data.guild || '未入会 · 独行冒险者'}}</span></div>
      <h1>欢迎回来，{{data.name}}</h1>
      <p v-if="scenarios">阿戈拉镇 <b>/</b> 北境林地</p>
      <p v-else>冒险手册 <b>/</b> 今日已完成 {{done}} 项</p>
    </section>
    <div class="meta">
      <span>{{scenarios ? '隔离预览 · 不会写入游戏' : '本人摘要'}} </span>
      <span>{{clock(data)}} 同步</span><button v-if="!scenarios" @click="load">刷新</button>
    </div>
    <div class="board">
      <section class="card goals">
        <div class="heading"><Icon name="quest"/><h2>{{pane === '首页' ? '今日目标' : '全部目标'}}</h2><span>{{done}} / {{data.goals.length}} 已完成</span></div>
        <button v-if="next" class="focus" @click="openGoal(next)">
          <span class="lead">下一步</span><strong>{{next.label}}</strong>
          <span class="more">查看详情 <b>›</b></span>
          <span class="meter"><progress :value="next.progress" :max="next.target"></progress>{{next.progress}} / {{next.target}}</span>
          <span class="reward">奖励 +{{money(next.rewardCents)}} 金币</span>
        </button>
        <p v-else class="empty">{{data.goals.length ? '今天的目标都已完成。' : '今日暂无目标。'}}</p>
        <template v-for="(goal,index) in data.goals" :key="index">
          <button v-if="goal !== next" class="row task" @click="openGoal(goal)">
            <Icon :name="goal.icon ?? 'quest'"/><span>{{goal.label}}</span>
            <small :class="{done:goal.completed}">{{goal.completed ? '已完成' : `${goal.progress} / ${goal.target}`}}</small><b>›</b>
          </button>
        </template>
        <a v-if="!scenarios" href="/#daily">前往日常 ›</a>
      </section>
      <div class="assets">
        <button class="card balance" @click="show('wallet','个人钱包', `可用 ${money(data.availableCents)} 金币，冻结 ${money(data.frozenCents)} 金币。冻结部分不能用于购买。${scenarios ? '' : '在游戏内输入 /balance history 查看最近收支。'}`, 'overview')">
          <span class="heading"><Icon name="wallet"/>个人钱包<b>›</b></span>
          <span class="amount">{{money(data.availableCents)}} <small>金币可用</small></span>
          <span class="muted">已冻结 {{money(data.frozenCents)}} 金币</span>
        </button>
        <button v-if="scenarios" class="card cabin" @click="show('home','我的家园',data.home ? `${data.home.name}已占 ${data.home.chunks} 个区块，面积 ${data.home.chunks*256} 格。还有 ${data.home.capacity-data.home.chunks} 块可用额度。` : '还没有家园。个人基础额度为 4 个区块，选地不需要加入公会。')">
          <span class="heading"><Icon name="home"/>我的家园<b>›</b></span>
          <strong>{{data.home?.name ?? '尚未安家'}}</strong>
          <span class="muted">{{data.home ? `已用 ${data.home.chunks} / ${data.home.capacity} 区块` : '可用 4 个免费区块'}}</span>
        </button>
        <a v-else href="/" class="card cabin"><span class="heading"><Icon name="all"/>全部功能<b>›</b></span>返回网页控制台</a>
      </div>
      <section class="card feed">
        <div class="heading"><Icon name="book"/><h2>冒险动态</h2>
          <button v-if="data.mailCount != null" class="mail" @click="mail"><Icon name="mail"/>{{data.mailCount ? `待领 ${data.mailCount} 封` : '没有待领邮件'}} ›</button>
        </div>
        <div v-for="(item,index) in data.activity" :key="index" class="row event">
          <time>{{item.time}}</time><Icon :name="item.icon"/><span>{{item.label}}</span><small v-if="item.amount" class="reward">+{{money(item.amount)}} 金币</small>
        </div>
      </section>
    </div>
    <nav aria-label="冒险者中心"><button v-for="[icon,name] in tabs" :key="name" :aria-current="pane === name ? 'page' : undefined" @click="go(name)"><Icon :name="icon"/>{{name}}</button></nav>
  </main>
  <section v-else class="wrap card state" aria-live="polite">
    <Icon :name="error ? 'disabled':'wait'"/>
    <h1>{{error ? '读取失败' : '正在读取冒险记录…'}}</h1>
    <p v-if="error">{{error}}</p>
    <button v-if="error || scenarios" @click="retry">{{error ? '重试' : '返回已安家样板'}}</button>
  </section>
  <dialog ref="dialog" aria-labelledby="detail-title" @click.self="dialog?.close()">
    <article v-if="detail">
      <Icon :name="detail.icon"/><h2 id="detail-title">{{detail.title}}</h2>
      <p>{{detail.text}}</p>
      <p v-if="detail.goal">进度 {{detail.goal.progress}} / {{detail.goal.target}}　<span class="reward">奖励 {{money(detail.goal.rewardCents)}} 金币</span></p>
      <a v-if="!scenarios && detail.route" :href="`/#${detail.route}`">进入控制台对应页面 ›</a>
      <button autofocus @click="dialog?.close()">返回</button>
    </article>
  </dialog>
</template>
