# Phase 1 验收自检表（对照设计文档 §12.2 DoD）

| 项目 | 内容 |
|---|---|
| 阶段 | Phase 1：公会 + 货币基座 |
| 平台 | Minecraft Java Edition **26.1.2** + Spigot `4632-Spigot-566f972-690a402`（API `26.1.2-R0.1-SNAPSHOT`）+ JDK 25（`--release 25`），Phase 0 实证记录见设计文档 §9/§11.1 |
| 构建 | Maven 3.9.16 + maven-shade 3.6.2（sqlite-jdbc 3.55.0.0 内嵌，不可重定位——JNI 限制）；产物 `target/McAgora-0.1.0.jar`（12.5MB） |
| 测试 | **34/34 全绿**（`mvn test`，JUnit 5.13.4） |
| 状态 | **验收时点（0.1.0）**：自动化全通过；后续 12-19/20 已补人工实测，见下方说明与 `人工进服实测记录.md`。当前主线为 0.5.0 / 163 测试 |

---

> **⏳ 阶段时点记录**：本表是主线 P1（0.1.0 / 34 测试）的验收证据；之后 P2~P4 与 v0.5.0 区块领地已叠加，当前为 **0.5.0 / 163 测试**（含 D-047 审计修复）。后续人工实测（批次 1~2 等）、D-026~D-047 决策/修复与当前待办见 [项目进度总览](项目进度总览.md) 与 [人工进服实测记录](人工进服实测记录.md)；本表只保留 P1 当时口径并就地注明已被后续改变的点。

## 1. §12.2 DoD 逐条对照

| DoD 条目 | 结果 | 证据 |
|---|---|---|
| **1:1 兑换与精度正确（0.01）** | ✅ 自动化通过 | `MoneyTest`（HALF_UP 到分、超精度拒绝）、`CoinMathTest`（1:1 及自定义汇率、向下取整）、`LedgerOpsTest`（存/取/清零边界） |
| **存入不可提取** | ✅ 结构性保证 | 资金池无任何"取回"服务方法（唯一出口 = 解散退还现任会长，§3.7）；`GuildLifecycleTest.fundDonateGoesToPoolNotWithdrawable` 验证 |
| **预警触发** | ✅ 已实现，人工确认 | `FundWarnService`：固定阈值 360.00（config `fund.warn-threshold`；**P2 起有地块公会改为动态 3×日租金，无地块公会仍用 360 兜底，D-009**）；公告每日至多 1 次（`guild_notify` 表按 (公会,kind,日) 去重）；在线会长/干部强提醒；离线者登录提醒（每人每日 1 次）；预警线 + 会长 7 天未上线 → 移交预警公告。进服人工验证步骤见 §4 |
| **串行队列并发压测无账目错** | ✅ 自动化通过 | `LedgerConcurrencyTest`：8 线程 × 60 次混合（提现/存入/捐献）经真实单线程写队列 + SQLite 事务；守恒断言 + 数据库审计日志对账（withdraw/sum、donate/sum、deposit/count 全部一致）；100 次并发捐献仅 1 次成功（余额恰够 1 次），无负余额（DB CHECK 双保险） |
| **备份/恢复演练通过** | ✅ **演练已执行（2026-12-18，P2~P4 期间补做）** | 触发：config `backup.time` 改近未来 + `/gadmin reload` → 22:08:50 日志 `[backup] done: plugins\McAgora\backups\mcagora-20261218-220850.db`（checkpoint+拷贝）。恢复：停服态向现库插入标记审计行（7→8 行）→ 用备份覆盖 `mcagora.db`（含删除 -wal/-shm）→ 标记消失（回到 7 行）→ 起服验证插件正常加载、`gadmin list`/`reload` 正常、日志 0 ERROR/SEVERE → 备份时间还原 04:00 |

## 2. 功能清单与测试映射

| 功能（§3/§4.4） | 实现 | 自动化 | 备注 |
|---|---|---|---|
| 余额以"分"整数存储 | `players.balance_cents`（CHECK ≥0 双保险） | `SchemaMigrationTest` | 显示统一 `Money.format` |
| 金币物品（自定义物品、非金锭、PDC 防伪） | GOLD_NUGGET + CustomModelData(20260101) + PDC `mcagora:coin_face=100`（面额分，预留大面额） | 存取只认 PDC（命令层） | 贴图需资源包（运营侧，不阻塞） |
| `/balance deposit [all\|n]` | 主线程先扣物 → 队列加余额+审计；失败原额退还（宁丢勿刷） | `LedgerOpsTest` + 压测 | 背包金币按枚数×汇率入账 |
| `/balance withdraw <正整数>` | 主线程预检空间 → 队列扣余额+审计 → 回主线程发放；离线/放不下自动补偿退回余额 | `LedgerOpsTest` | 防刷钱优先 |
| 每玩家单在途资金操作 | busy 集合（防重复提交） | — | 人工可在服内连点验证 |
| 公会创建（仅管理员） | `/gadmin create <名> <标签> <会长>`，名/标签唯一不区分大小写（2~12 / 2~5） | `GuildLifecycleTest.createNameTagUniqueCaseInsensitive` | 名称长度按 Unicode 码点计（中文 OK） |
| 邀请制（5 分钟过期） | 会长/干部邀请；已有公会发送即拒 + 接受再校验；重复邀请拒绝 | `InviteCooldownTest` ×3 | 过期时间可配置 |
| 三级职位与上限 | LEADER/OFFICER(≤5)/MEMBER(≤30)；干部只能踢成员、会长可踢干部/成员 | `GuildLifecycleTest` ×2、`InviteCooldownTest.officerCanOnlyKickMembers` | 升降职仅会长 |
| 转让会长 / 会长退会限制 | 转让后原会长变成员；会长 leave 被拒 | `GuildLifecycleTest` ×2 | 管理员可强制转让 |
| 解散（二次确认）+ 退还 | 会长 `/guild dissolve` + `confirm`（60s）；资金池全额退**解散生效时刻现任会长**（含转让后）；管理员强制解散 | `GuildLifecycleTest.dissolveRefundsFundToIncumbentLeader` | 全量审计 |
| 踢人 24h 全服冷却（可关） | `kick_cooldowns` 表；被踢后任何公会 24h 内不可邀请 | `InviteCooldownTest` ×2 | `guild.kick-cooldown.enabled=false` 关闭 |
| 公会聊天 | `/g <消息>`（未匹配子命令即视为聊天） | 人工 | 只有同公会在线成员可见 |
| 公会面板 GUI | 顶部概览（名/标签/会长/人数/资金/创建/费率）+ 成员分页（36/页）+ 底部功能按钮（邀请/存入/抽成/退出/解散/翻页/关闭）+ 成员操作菜单（权限过滤）+ 解散二次确认屏 | 人工 | 所有写操作经服务层串行队列 |
| 抽成费率设置 | 会长 `/guild fee <officer\|member> <0~0.05>` 步进 0.001；会长免收；默认 干部 0.002 / 成员 0.005 | `GuildLifecycleTest.feeSetOnlyByLeader`、`MoneyTest.permilleRangeAndStep` | 入库 permille 整数；Phase 3 回调接口 `FundPoolApi` 已预留（Noop 实现 + `TradeFeeMath` 公式单测对齐 §3.8 示例） |
| 资金池存入/捐献 | `/guild deposit <金额>`（全员）；存入即属公会 | `GuildLifecycleTest` | 广播全公会 |
| 会长 30 天未上线自动移交 | 每 60s 检查；职位最高 + 最近在线；无干部 → 最近在线成员；last_seen 每 5 分钟/进出服刷新 | `AutoTransferTest` ×3 | 30 天/7 天可配置 |
| 预警联动公告 | 低于预警线 + 会长 7 天未上线 → 全公会公告（每日 1 次去重） | `FundWarnService`（人工验证） | 公告种类：FUND_WARN / LEADER_OFFLINE_WARN / LOGIN_WARN:* |
| 审计日志（§11.7） | 所有资金/权限/管理员操作与业务变更同事务写入 `audit_log` | `LedgerOpsTest.auditRowsWritten` + 服务端实测（GADMIN_RELOAD 留痕验证） | ≥90 天保留由运维归档满足 |
| 备份（§11.8） | 每日 checkpoint + 拷贝，保留 7 份 | 演练步骤见 §5 | backups/ 在插件数据目录 |
| 管理员命令（§3.10） | `/gadmin create/dissolve/transfer/info/list/reload`，权限 `guilds.admin` | 服务端冒烟实测 | reload：配置/文案即时生效，数据库内抽成不变 |
| Schema 版本迁移 | `schema_version` 表，v1 全表 | `SchemaMigrationTest` | Phase 2 起以增量迁移扩展 |

## 3. 服务端冒烟实测记录（2026-12-17）

- 服务端：`C:\Users\Logist\mcphase0\server`（Spigot 26.1.2，JDK 25.0.5 + `--enable-native-access=ALL-UNNAMED`）
- 加载：`McAgora enabled on 4632-Spigot-566f972-690a402 (MC: 26.1.2)`，0 ERROR/SEVERE
- 控制台命令：`gadmin list`（空列表）、`gadmin create TestG TG TESTER`（未知玩家优雅拒绝）、`balance`（控制台拒绝）、`gadmin reload`（成功）全部按预期
- 数据库：7 张业务表 + `schema_version(v1)`（共 8 张）建齐；`audit_log` 记录了 console 的 GADMIN_RELOAD
- 修复记录（实测发现→已修）：
  1. shade 重定位 sqlite-jdbc 导致 JNI UnsatisfiedLinkError → **取消重定位**（native 库按原始类名绑定符号）；
  2. `Database.open` 抛 LinkageError 未被 catch → onEnable 显式捕获 `Exception | LinkageError`；
  3. 消息前缀颜色码未翻译 → 修复。

## 4. 人工进服实测清单（配合 26.1.2 客户端，两个账号为佳）

1. **客户端进服**（Phase 0 §12.1 步骤 3）：官方启动器装 26.1.2 → 直连 `127.0.0.1:25565`（无正版可临时 `online-mode=false`，测完改回）→ 无断连/无协议错误即终证协议 775。**回填 §9 协议号项**。
2. **金币物品与兑换**：OP 执行 `/give <你> gold_nugget 64` 不会是金币（无 PDC）→ `/balance deposit` 应提示无金币；用两个号互测：管理员给测试号发真金币（可临时写个小测试或先靠打怪掉落——P1 尚无掉落来源，建议：管理员账号 `/balance withdraw` 前**先给自己充值**，可用 `/balance` 前置数据初始化脚本或数据库直接 UPDATE 测试）；验证 deposit all/数量、withdraw 空间不足提示、背包满时部分退回。
3. **公会全流程**：`gadmin create 星辰 STAR <会长>` → 会长 `/guild invite`（GUI 或聊天输入）→ 接受 → 干部升职/降职/踢人（干部踢干部应拒绝）→ 转让 → 原 `/guild leave` → 会长 `/guild dissolve` 二次确认 → 资金退还正确人。
4. **资金池与预警**：`/guild deposit` 存入 → 广播；把 `fund.warn-threshold` 改大于当前资金池 + `gadmin reload` → 60 秒内公会频道公告 + 会长/干部强提醒；离线干部登录收到提醒；同日重复不刷屏（去重）。
5. **GUI**：`/guild` 打开面板 → 顶部信息、成员分页、底部按钮、聊天输入流程（邀请/存入/抽成）、解散确认屏。
6. **抽成设置**：`/guild fee officer 0.003` 成功；`/guild fee member 0.0015` 拒绝（步进）；非会长拒绝。

## 5. 备份/恢复演练步骤（DoD 要求执行一次）

> **✅ 已于 2026-12-18 按下述步骤完成演练**（触发方式 A；恢复验证含"标记行消失"+ 起服正常；详见 §1 DoD 表格）。以下步骤保留供日后重复演练。

**触发备份（任选其一）**
- A. 把 `plugins/McAgora/config.yml` 的 `backup.time` 改成近未来 2 分钟后 → `/gadmin reload` → 到点后查看日志 `[backup] done: ...backups\mcagora-YYYYMMDD-HHmmss.db`
- B. 等待每日 04:00 自动执行。

**恢复演练**
1. 停服（或先 `/balance deposit` 制造一笔已知数据，如存入 12.34）。
2. 确认 `plugins/McAgora/backups/` 有备份文件；记录当前 `mcagora.db` 大小。
3. 停止服务端；用备份文件覆盖 `plugins/McAgora/mcagora.db`（同目录残留的 `mcagora.db-wal/-shm` 一并删除）。
4. 起服 → 验证：之前那笔 12.34 不存在（数据回滚到备份时点）、公会/余额列表正常、日志无错误。
5. 再做一次正向演练：删掉 mcagora.db 只留备份 → 起服 → 数据完整可用。
6. 检查 `backups/` 数量 ≤7（自动清理）。

## 6. 已知限制与 Phase 2+ 扩展点

> **Phase 2~4 已交付（2026-12-18）**：下列扩展点已全部落地——资金池支出通道（`GuildService.tryPayFund`，P2 租金）、抽成闭环（`RealFundPool` 替换 Noop，P3）、动态预警线（3×日租金总额，P2）、打怪掉落/任务/签到/在线奖励（P3）、离线邮箱（P3）、网页控制台（P4）。以下保留原始记录供追溯：

- **存取崩溃窗口**：deposit 先扣物后入账、withdraw 先扣款后给物，进程在两步之间崩溃时存在极小的物/账不一致窗口（设计取舍：宁丢勿刷，§11.3 精神）；Phase 3 起"发货统一模式"（pending_deliveries 同事务落账）已把市场/商店购买纳入对账，兑换命令的窗口性质不变。
- **~~资金池支出入口~~**：✅ P2 已接入（`tryPayFund`，资金池永不为负）。
- **~~抽成闭环~~**：✅ P3 已接入（`RealFundPool`）。
- **~~预警线~~**：✅ P2 已切换动态（3×日租金总额；无地块公会沿用固定 360 兜底）。
- **~~金币掉落/系统发放~~**：✅ P3 已实现（任务/签到/在线奖励/打怪掉落）。
- **~~离线邮箱~~**：✅ P3 已实现（36 格 + 市场托管）。
- **公会解散后名字/标签永久占用、资金池不清零**：✅ 2026-12-20 已修（D-032）——解散即释放名字和标签（已解散的那一行改用占位名"原名#编号"，原名和标签可被新公会使用）、资金池在行上清零；`GuildLifecycleTest` 新增 3 例。真人复核（解散后用原名建新公会）排在双人集中场，**截至 2026-12-24 仍未做**。
- **资源包**：金币贴图（CustomModelData 20260101）与特殊物品贴图（20261001~09）需运营侧资源包，未配置时显示为金粒/原版贴图但功能不受影响。
- **P1 人工实测项（后续状态，2026-12-24 核对）**：§4 清单保留作回归步骤；其中真实 26.1.2 客户端进服、货币兑换、公会面板/GUI、抽成设置边界、资金池存入/预警等已在 12-19~20 批次 1~2 验证（见 `人工进服实测记录.md` §3）。仍需双人场景补验的 P1 项：解散后用原名/标签建新公会（D-032）、完整邀请/升降职/踢人/转让多人流程。P2~P4 各自检表另有人工清单。
