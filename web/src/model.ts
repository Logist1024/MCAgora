export interface Goal {
  label: string
  target: number
  progress: number
  rewardCents: number
  completed: boolean
  note?: string
  icon?: string
}
export interface Snapshot {
  name: string
  online: boolean
  availableCents: number
  frozenCents: number
  mailCount?: number
  inviteCount?: number
  asOf: number
  timezone: string
  goals: Goal[]
  home?: { name: string; chunks: number; capacity: number }
  guild?: string
  activity: { icon: string; label: string; time: string; amount?: number }[]
}
export interface Source {
  scenarios?: Record<string, string>
  load(key: string): Promise<Snapshot>
}
export function money(cents: number) {
  const whole = Math.trunc(cents / 100).toLocaleString('zh-CN')
  return cents % 100 === 0 ? whole : `${whole}.${String(Math.abs(cents % 100)).padStart(2, '0')}`
}
