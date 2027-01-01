import type { Source, Snapshot, Goal } from './model'

async function read<T>(path: string): Promise<T> {
  const res = await fetch(path, { mode: 'same-origin', credentials: 'same-origin', cache: 'no-store',
    redirect: 'error', signal: AbortSignal.timeout(12000) })
  if (res.status === 401) throw new Error('请先登录网页控制台，再从总览进入冒险者中心。')
  if (res.status === 403) throw new Error('当前账号无法查看总览，请联系服主核对权限。')
  const body = await res.json()
  if (!res.ok || body.ok !== true) throw new Error('暂时读不到冒险记录，请稍后重试。')
  return body
}

type Summary = Omit<Snapshot, 'home' | 'goals' | 'activity' | 'guild'>
export const source: Source = {
  async load() {
    const account = await read<Summary>('/api/summary')
    const { tasks } = await read<{ tasks: Goal[] }>('/api/daily')
    // Do not show rounded amounts, or derive a personal home from a guild lease.
    if (![account.availableCents, account.frozenCents].every(Number.isSafeInteger)) {
      throw new Error('网页无法精确显示此金额，请在游戏内核对钱包。')
    }
    const time = '本次同步'
    const activity = [{icon: 'quest', label: `今日已完成 ${tasks.filter(t => t.completed).length} 项目标`, time}]
    if (account.mailCount != null) activity.push({icon: 'mail', label: `待领邮件 ${account.mailCount} 封`, time})
    if (account.inviteCount != null) activity.push({icon: 'guild', label: `待处理公会邀请 ${account.inviteCount} 份`, time})
    return { ...account, goals: tasks, activity }
  }
}
