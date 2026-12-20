# Phase 2 验收自检表（对照设计文档 §12.2 DoD / 任务书 Phase 2 门禁）

| 项目 | 内容 |
|---|---|
| 阶段 | Phase 2：领地（租赁/地图/保护/自动续费/宽限/释放） |
| 版本 | McAgora **0.2.0**（pom + plugin.yml 同步） |
| 测试 | **61/61 全绿**（`mvn -o test`：P1 34 个 + P2 新增 27 个） |
| 冒烟 | 测试服 Spigot 26.1.2 实测两轮，日志 **0 ERROR/SEVERE**；领地世界启动即创建；控制台命令回显正确（含真实 v1 库升级到 v2） |
| 提交 | 分支 `phase2-4`，P2 门禁通过后提交 |

---

> **⚠ 已被取代（历史留档）**：本表记录的是 Phase 2（0.2.0）的**独立领地世界 `mcagora_land` + 62×62 固定网格 + 释放清空容器**设计。该设计已于 **v0.5.0 被 D-039~D-046「主世界按区块租地」取代**：地块单位改为 1 区块（16×16）、主世界任意未出租区块可租、出生点 16/128 双圈、普通 5.00 / 高级 15.00 金币/天、每公会上限 0=不限、**释放/到期/解散只删租约、容器物品保留（不再清空）**、新增 `/land unrent` 退租退款、网页为无限区块地图。当前实现以代码、README 与 `docs/实现决策记录.md`（D-039~D-046）为准；本表仅作 Phase 2 验收过程留档，文中"释放清空容器""62×62 网格""领地世界"等表述均已失效。

## 1. §12.2 DoD / 任务书门禁逐条对照

| 条目 | 结果 | 证据 |
|---|---|---|
| **预付 ≤30 天** | ✅ 自动化通过 | `LandRentTest.prepaidDaysBounded`（0/31 拒绝，30 天付至 2027-01-08）；手动续租总预付窗口 ≤30 天（D-005） |
| **扣费/宽限/释放时间线与 §5.5 逐条一致** | ✅ 自动化通过 | `LandSettlementTest` 8 个用例逐行对照：D−2/D−1 提醒；D1 扣费成功滚动续 1 天；失败进宽限（grace_until=D0+3）；D1~D3 每日重试成功即恢复；D4 宽限满释放；手动模式同时间线（D-004 裁决） |
| **释放清空容器** | ✅ 自动化 + 冒烟 | 两阶段提交（决策 D-006）：结算事务置 RELEASING → 主线程清容器（`LandContainerClearer`：InventoryHolder 方块+带背包实体）→ 队列事务删行回自由池；`releaseRequestEmittedExactlyOnce` 验证请求只发一次 |
| **解散收回领地并退还资金** | ✅ 自动化通过 | `dissolveRevokesAllPlots`（会长/管理员双路径服务层实测）+ 三层兜底：命令层直调 releaseByGuild、日结检测解散、启动对账（决策 D-007）；资金退还现任会长为 P1 既有逻辑未改动 |
| **拦截清单 §11.5 生效** | ✅ 代码实现，人工实测待做 | `LandListener`：破坏/放置/交互/容器/门/桶/画；高级领地进入拦截（移动/传送/末影珍珠取消/投射物落点/载具回退/骑乘取消/拴绳尽力拦截）；爆炸与火势拦截；OP 绕过可配置。**事件类拦截需真人双账号进服实测（见 §4 清单）** |
| **宽限期优先续租** | ✅ 自动化通过 | GRACE 状态租约行保留 → 他公会抢租报 `land.plot-taken`（`fullTimelineFailGraceRetryFailRelease`） |
| **停机补跑幂等** | ✅ 自动化通过 | `downtimeCatchUpIsSequentialAndIdempotent`（停机 9 天一次补扣 5 天租金、提醒按各自日期落标记、重跑零变化）、`downtimeCatchUpWithGraceReleaseInOneCall` |
| **提醒按日去重** | ✅ 自动化通过 | guild_notify (guild,kind,day) insert-or-ignore 与状态变更同事务；`remindersAtDminus2AndDminus1Only` 同日重跑零重复 |
| **自动续费/手动续费** | ✅ 自动化通过 | 默认开启（`land.auto-renew-default`）；`/land auto` 会长/干部可切换（`setAuto` + 审计 LAND_AUTO_SET）；手动模式届满进宽限、期内 `/land renew` 恢复（D-004） |
| **两公会抢租只成功一个** | ✅ 自动化通过 | `twoGuildsRacingSamePlotExactlyOneWins`：串行队列 + plot_id 主键兜底，败方资金未动 |
| **资金池永不为负** | ✅ 结构性保证 | `GuildService.tryPayFund`：`UPDATE … WHERE fund_cents >= ?` 0 行即失败 + CHECK 双保险（D-008）；`insufficientFundRejectedAtomically` 验证无部分状态 |
| **动态预警线 3×日租金** | ✅ 自动化通过 | `dynamicWarnLineThreeDaysRent`；`FundWarnService.evaluate/onJoin` 已切换动态公式（决策 D-009，见 §3 语义变化说明） |
| **权限与上限** | ✅ 自动化通过 | 普通成员拒绝、干部/会长可租（§3.4 代付）；普通 ≤3、高级 ≤1（`plotLimitsNormalThreePremiumOne`） |
| **网格 3844 块互不重叠** | ✅ 自动化通过 | `GridMathTest`：plot_id 全量唯一、每地块四角+中心往返一致、范围 −992~991、越界返回 −1（决策 D-002 记录坐标） |
| **带 v1 数据升级到新 schema** | ✅ 自动化 + 冒烟 | `SchemaV2MigrationTest`（手工 v1 库 + 旧数据 → migrate → v2 可用、旧数据完好、幂等）；测试服真实 P1 库升级实测无错 |
| **地图 GUI 任意空地块可达 + 公会标签** | ✅ 设计落地，人工实测待做 | 9×5 滑窗分页（决策 D-011）：底行平移按钮 + `/land map <cx> <cz>` 跳窗；被占地块显示公会标签（GRAY_CONCRETE + [tag]）；空地点击进租地确认屏、自家地块进管理屏 |
| **管理员命令扩展并写审计** | ✅ 冒烟实测 | `/gadmin landinfo/landrelease/landlist`；强制释放审计 `GADMIN_LAND_RELEASE`；租/续/开关/释放全部审计（LAND_RENT/LAND_RENEW_MANUAL/LAND_RENEW_AUTO(_FAIL)/LAND_GRACE_ENTER/LAND_AUTO_SET/LAND_RELEASE(_DONE)） |

## 2. 功能清单

| 功能 | 实现 | 说明 |
|---|---|---|
| 领地世界 | `LandWorld.ensure`：启动按配置创建（普通地形、种子可配、无建筑结构），边界 2000×2000；重复启动幂等 | 网格 62×62=3844，plot_id=cz*62+cx，X/Z ∈ [−992, 991] |
| 租赁 | `/land rent <cx> <cz> <1~30> [premium]`；GUI 租地确认屏 | 长会或干部动用资金池，事务内校验：权限/占用/上限/天数/资金 |
| 续租 | `/land renew <cx> <cz> <days>`；GUI 续租按钮 | 预付期内顺延（总窗口≤30）；宽限内恢复（从当天重新预付） |
| 自动续费 | 默认开；`/land auto <cx> <cz> <on\|off>` | §5.5 时间线由日结引擎驱动（不依赖定时器准点） |
| `/land` 列表 / `/land info` | 租约快照（内存缓存）直读 | 状态含 宽限期（截止日）/释放中 |
| `/land tp` | 地块中心地表；高级领地仅会长/干部 | 高频保护判定不涉及 |
| `/land map` | 9×5 滑窗 + 平移/跳窗 + 租地/管理钻取 | 图例：空置/自家/自家高级/宽限/他公会 |
| 保护 | `LandListener`（§11.5 清单） | 只读内存缓存，无 SQLite；提示 2 秒节流 |
| 释放 | 两阶段 + 启动对账 + 幂等 | 建筑保留、容器清空、地块回自由池 |
| 提醒 | 到期 D−2/D−1（自动模式=可支撑天数）、进宽限、释放、登录补提醒（每人每日 1 次） | 通知标记与状态变更同事务 |
| 资金池支出 | `GuildService.tryPayFund`（P2 新增唯一支出通道） | 租金支付；资金池永不为负 |
| 文案/配置 | `land.*` 文案 51 条全部入 messages.yml；数值入 config.yml `land:` 节 | `/gadmin reload` 生效；旧文件缺键自动回退 jar 内置默认（升级平滑） |

## 3. 对既有测试的语义调整（P1 约束：不删不改弱，仅在语义变化时调整并说明）

1. `SchemaMigrationTest.freshMigrateCreatesAllTables`：版本断言 1 → 2。原因：P2 按约束"每个阶段新增版本"，fresh 库迁移后版本为 v2，断言对象是"当前最新版本"。v1 DDL 本身逐字节未动（`migrationRegistryOnlyGrows` 锁定 v1 共 10 条语句）。
2. 无其他 P1 测试改动；34 个 P1 测试全部原样通过。

## 4. 人工进服实测清单（需真人客户端 + 双账号）

1. **进服创建公会**：`gadmin create 星辰 STAR <会长>`、邀请干部/成员入会、`/guild deposit` 充值资金池。
2. **租地命令流**：`/land map` → 找空地点击 → 切高级/选天数 → 确认（资金池扣减、广播）；`/land`、`/land info <cx> <cz>` 回显正确。
3. **普通领地保护**：成员可建造；另一公会玩家破坏/放置/开箱/开门/用桶被拦且有提示；外人可通行（不拦移动）。
4. **高级领地保护**：本会普通成员被拦进入/交互；会长/干部正常；外人末影珍珠落点取消并提示；乘船进入被弹回；骑乘取消；牵引动物（拴绳）移动被拦（尽力而为，允许个别绕过场景）。
5. **OP 绕过**：OP 在被保护地块可正常交互（`land.op-bypass: false` 时恢复拦截）。
6. **地图手感**：滑窗平移至边缘、跳窗命令、点击各颜色地块的钻取/回退。
7. **到期提醒人工可见**：把地块租 2 天，改系统时间不可行时观察 D−2/D−1 提醒（可通过临时把 `land.limits.prepaid-days-max` 与租 1~2 天配合观察 D0 次日 0 点后自动续费广播）。
8. **释放清箱实测**：在地块放箱子+物品 → 让租约进入释放（管理员 `/gadmin landrelease`）→ 容器物品消失、建筑保留、`/land info` 显示空置。
9. **解散收回**：会长 `/guild dissolve confirm` → 名下地块全释放 → 资金退还会长。
10. **金币贴图**：依赖运营侧资源包，未配置时为金粒贴图（不阻塞，P1 已知限制延续）。

## 5. 已知限制与 Phase 3+ 扩展点

- **事件保护为尽力拦截**（§5.6/§11.5 原文口径）：活塞推拉跨边界、雪箱船等极端手法可能有绕过路径；已按清单实现主流事件并列入人工实测。
- **释放清容器范围**：方块容器（InventoryHolder）+ 带背包实体；地上的掉落物/展示框内物品不在清空范围（§5.5 只约定"容器及其内容"）。
- **宽限期满瞬间的容器清理**发生在释放标记之后数 tick 内（主线程），极端情况下玩家在宽限期最后一天的 0 点前后与释放标记之间仍可交互自身地块（≤数秒窗口，宁丢勿刷方向安全）。
- **坐标输入未做 GUI 化**（`/land rent` 支持纯命令输入）；地图 GUI 为主要入口。
- **管理员强制释放不通知公会成员**：✅ 2026-12-20 已修（D-033）——`/gadmin landrelease` 现在与到期触发的释放一样，给该公会在线成员发"地块已释放"通知；`LandReleaseTest` 新增 2 例。
- **日志措辞** ✅ 已修（2026-12-19）：`LandWorld` 按世界目录是否存在区分日志——首次启动打"已创建"、重启打"已加载"（冒烟日志实测 `[land] 领地世界已加载: mcagora_land`）。原文：重复启动时世界加载也打"领地世界已创建"（实际是加载已存在世界，种子一致已验证）。
- Phase 3 扩展点：`FundPoolApi` 真实实现（替换 Noop）、通用 GUI 基座已抽取（`MenuHolder`/`MenuListener`，Phase 3 迁移 P1 面板并新增商店/市场/邮箱/任务 GUI）。
