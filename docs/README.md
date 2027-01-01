# McAgora 文档导航

[仓库入口](../README.md) · [唯一阶段进度](development/STATUS.md) · [最新交接](development/handoff/M2.md) · [追加决策](development/DECISIONS.md)

| 我想知道 | 先看 | 接着查 |
|---|---|---|
| 新玩家究竟要做什么 | [玩家旅程、城镇与成长](design/README.md) | [钱包、交易、土地、公会与遗物](design/systems.md) |
| 某条决定谁做、怎么验 | [Q1～Q124 追踪表](design/TRACE.md) | [里程碑与交接](development/README.md) |
| 入口如何表现、失败怎么办 | [六样板离线页](ui/index.html) · [交互与原版回退](ui/README.md) | [M2 证据与试用](development/handoff/M2.md)、[网页](ui/README.md#web) |
| 现有插件走哪条代码路径 | [模块取舍](architecture/README.md#modules) | [调用链](architecture/README.md#flows)、[目标依赖](architecture/README.md#target) |
| 这次究竟跑了什么 | [M2 基本验收](development/m2/README.md) · [M1 真服验收](development/M1-LIVE.md) · [M1 首轮回归](development/handoff/M1.md#checks) · [M0 构建基线](development/BASELINE.md) | [隔离运维及真服验证矩阵](operations/README.md) |
| 为什么历史资料看起来相反 | [旧工程、验收与计划索引](history/README.md) | [旧版入口快照](history/README-0.6.1.md) |

**判断顺序**：要做什么看最新明确裁决、[访谈基线](../开发提示词/BASELINE.md)和目标规格；已经做了什么查主线源码、配置及对应环境的本轮证据。追踪表是需求与验收的对应关系，阶段状态只在 STATUS 维护。发现冲突先标明版本与证据，在决策记录追加取舍，不覆盖历史结果。`docs/` 顶层旧中文文档均为历史，文中“当前”只指各自时点。
