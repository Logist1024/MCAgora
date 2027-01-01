import type { Source } from './model'

export const source: Source = {
  scenarios: { settled: '已安家', new: '未入会', empty: '空邮箱', error: '读取失败', loading: '加载中' },
  async load(key) {
    if (key === 'loading') return new Promise<never>(() => {})
    if (key === 'error') throw new Error('记录暂时无法同步。请检查连接，再试一次。')
    const fresh = key === 'new'
    const mailCount = key === 'empty' ? 0 : 2
    return {
      name: fresh ? '木棉' : '青禾', online: key !== 'empty', availableCents: fresh ? 600 : 125000,
      frozenCents: fresh ? 0 : 8000, asOf: Date.parse('2027-01-01T17:42:00+08:00'), timezone: 'Asia/Shanghai',
      mailCount, inviteCount: fresh ? 1 : 0, guild: fresh ? undefined : '松风旅团 · 干部',
      home: fresh ? undefined : {name: '松露小筑', chunks: 7, capacity: 8},
      goals: [
        {label: fresh ? '为镇北林场收集修缮旧木桥需要的云杉原木' : '为林场采集云杉原木',
          icon: 'grass', progress: fresh ? 0 : 12, target: 20, rewardCents: 6000, completed: false,
          note: '从广场向北走，沿石路到达松林。亲手采集云杉原木即可计入进度，不用上交木材。'},
        {label: '给面包坊送去小麦', icon: 'bread', progress: 0, target: 16, rewardCents: 4500, completed: false,
          note: '带上 16 份普通小麦，去商业街的面包坊。交付会消耗这些小麦，确认前可以取消。'},
        {label: '走访阿戈拉镇广场', icon: 'compass', progress: 1, target: 1, rewardCents: 3000, completed: true,
          note: '已找到广场的公告栏。可在这里查看新的城镇委托。'}
      ],
      activity: [
        ...(mailCount ? [{icon: 'mail', label: '镇邮局送来了两封新邮件', time: '17:32'}] : []),
        {icon: 'quest', label: '完成了「走访阿戈拉镇广场」', time: '16:48', amount: 3000},
        fresh ? {icon: 'guild', label: '收到松风旅团的邀请', time: '16:20'} :
          {icon: 'home', label: '松露小筑扩建至 7 个区块', time: '15:26'}
      ]
    }
  }
}
