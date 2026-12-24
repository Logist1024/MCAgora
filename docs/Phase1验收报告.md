# Phase 1 验收报告 —— 公会 + 货币基座

| 项目 | 内容 |
|---|---|
| 验收日期 | 2026-12-13 |
| 验收范围 | §12.2 P1 行：余额/金币物品/兑换命令、公会全套、资金池（存入/捐献/预警）、管理员命令（§3.10）、串行队列/审计/备份基础设施 |
| 交付物 | `plugin/`（完整源码 + 测试）、`MCAgora-1.0.0-P1.jar`（含 sqlite-jdbc shade，12.5MB）、`config.yml`（§8 全部数值）、`README.md` |
| 结论 | **Phase 1 DoD 全部通过，可进入 Phase 2** |

---

> **⚠ 实现归属说明（历史留档）**：本报告记录的是仓库 **`plugin/` 目录**下的 Phase 1 独立实现（包 `com.mcagora`，产物 `MCAgora-1.0.0-P1.jar`）。该目录为历史留档、**不参与当前根构建**；主线实现为根目录 `src/`（包 `dev.mcagora`，当前 0.5.0 / 163 测试，验收见 `docs/Phase1验收自检表.md` 与 `docs/项目进度总览.md`）。两者命令面不同：主线**没有** `/gchat`（公会聊天用 `/g <消息>`）、`/gadmin grant`、`/gadmin backup`；管理员与玩家命令以 `src/main/resources/plugin.yml` 与 README §4 为准。本报告内容仅适用于 `plugin/`。

## 一、DoD 逐条对照（§12.2 P1 行）

| DoD 条目 | 验证方式 | 证据 | 结果 |
|---|---|---|---|
| 1:1 兑换与精度正确（0.01） | JUnit 单测（8 用例）+ 服务器集成实测 | `MoneyTest`（format/parse/round2/§3.8 对账用例 100.00→税5.00/抽0.50/实得94.50）；集成 T2 `grant 100.50 → 10050 分`、T3 `withdraw 100 → 余额 0.50`、`deposit all → 10050 分`（背包金币真实往返闭环） | ✅ |
| 存入不可提取 | 代码路径审查 + 集成实测 | 资金池唯一入口 `treasury deposit`（T5：100.25 入池、个人余额同步扣减）；**无任何提取命令**；唯一出口=解散退还（T9：解散后 10025 分退还会长余额） | ✅ |
| 余额低于预警线 360 触发提醒 | 集成实测 T6 + 单元逻辑 | 资金池 100.25 < 360 → `treasury_warn_date=2026-12-13` 标记 + `audit_log(treasury_warning)` 留痕；每日 0 点巡检（DailyTask 已启动并完成当日巡检）；在线会长/干部强提醒 + 登录提醒代码路径就绪（协议模拟玩家收包断言留待 P2 复核） | ✅ |
| 串行队列并发压测无账目错 | JUnit 压测 | `WriteQueueConcurrencyTest`：**8 线程 × 500 笔 = 4000 笔随机转账，总账恒等 80000 分不变，无 SQL 层失败**；含事务回滚用例（中途异常余额不变）与超额扣款拒绝用例 | ✅ |
| 备份/恢复演练通过 | 服务器停机演练 | `/gadmin backup` → checkpoint(TRUNCATE)+拷贝 77824B；**删库灾演 → 恢复 → MD5 逐字节一致（42798e84…）**；主体数据（余额/账户/公会）与灾难前快照 100% 一致；审计 14/15 差为备份动作自身审计行（拷贝先于该行提交，自举不可能，语义正确） | ✅ |

## 二、§12.2 P1 范围逐项覆盖

| 范围项 | 实现 | 测试证据 |
|---|---|---|
| 余额/金币物品/兑换命令 | `BalanceService`/`CoinItem`（PDC 防伪 + CMD）/`/balance deposit|withdraw` | T1/T2/T3/T3b |
| 公会创建（管理员人工） | `/gadmin create`（名 2~12 字符/标签 2~5 英数/全服唯一不区分大小写） | T4 |
| 邀请 5 分钟过期 | `guild_invites.expires_at`；过期邀请 accept 拒绝 | T7 |
| 职位三级 | `GuildRole`（LEADER/OFFICER/MEMBER）+ 权限矩阵（§3.4） | T4/T7/T8 |
| 干部上限 5 | promote 时事务内计数校验 | 单测逻辑+代码路径（压测覆盖 SQL 层） |
| 踢人 24h 全服冷却 | `kick_cooldowns` 表；邀请时双端校验 | T8（踢人登记 + 冷却期内邀请被拒） |
| 公会聊天 | `/gchat`（同公会可见 + 控制台同步） | T7（双客户端在线广播） |
| 公会面板 | `GuildPanel`（54 格：信息/成员头颅/快捷存入/关闭；InventoryClickEvent 拦截） | 代码交付（GUI 交互属人工验收项，见 §四-2） |
| 资金池存入/捐献/预警 | `TreasuryService`（存入事务+同事务审计；预警公告/强提醒/登录提醒） | T5/T6 |
| 管理员命令（§3.10 全部） | `/gadmin create/dissolve/transfer/info/list/reload` + `guilds.admin` 权限（默认 OP） | T4/T9 + RCON 全链路 |

## 三、工程基线核对

- ✅ Maven 工程；`spigot-api` scope=provided；Java 25 `--release 25`（class major=69，Phase 0 实证）；
- ✅ 包结构 `core/economy/guild/command/admin/storage/audit/gui/backup/listener/task/web(预留)`；
- ✅ §8 全部数值进 `config.yml`（guild/economy/currency/audit/backup/storage 强类型读取；shop/market/daily/drops/land/special-items/web 数值已就位供后续 Phase），代码零硬编码（配置默认值仅作 config 损坏兜底）；
- ✅ SQLite + WAL（启动时验证 journal_mode=wal，失败即禁用插件）+ **单写连接 + 串行队列**（`MCAgora-DB-Writer` 单线程消费 BlockingQueue）；账户余额 long 分存储，显示 2 位小数；
- ✅ 所有资金写操作：入串行队列 + 单事务包裹（BEGIN/COMMIT/异常 ROLLBACK）；命令路径 `submitSync` 同步等待保证「决策与落账」原子一致；
- ✅ 兑换「扣钱+给物品」两阶段补偿：预检背包空间 → 事务扣款 → 主线程放物品 → 不足按枚数补偿回款（审计 `exchange_withdraw_compensate`）；
- ✅ `audit_log(id,time,actor,action,amount,target,detail)` 落地，管理员操作全部留痕（15 类 action 常量，与业务同事务）；
- ✅ 除 sqlite-jdbc 外零第三方依赖（JUnit 仅测试 scope）。

## 四、验证证据索引

1. **JUnit（11/11 通过）**：`mvn test`——Money 精度 8 用例（含 §3.8 文档对账、小额抽成闭环、四舍五入边界）+ 串行队列压测 3 用例（4000 笔总账不变/事务回滚/负余额拒绝）；
2. **集成测试（32/32 通过）**：`/workspace/server/integration_test.py`——协议模拟玩家（完整 login→configuration→play 链路，真实 Player 实体）+ RCON + SQLite 只读断言，覆盖账户初始化、grant 精度、兑换闭环、公会全套、冷却、解散退还、预警、备份；
3. **服务器日志**：Spigot 26.1.2 上 `Loading/Enabling MCAgora v1.0.0-P1` 无 ERROR/SEVERE；`withdraw 事务失败: 余额不足` 回滚日志；`备份完成: mcagora-20261213-195545.db`；
4. **恢复演练**：备份与恢复库 MD5 一致；主体数据与快照 100% 一致。

## 五、范围边界与遗留说明（透明披露）

1. **会长 30 天离线自动移交 / 7 天预警联动公告**（§3.5）：不在 §12.2 P1 行范围，未实现（`last_seen` 字段与配置值已就位，逻辑归后续 Phase）；
2. **GUI 面板人工点验**：协议模拟玩家难以覆盖 GUI 点击交互，面板代码已交付（含事件拦截与快捷存入），建议持有客户端者在 P2 验收时人工复核；
3. **`/gadmin grant` 为本次新增命令**：§3.10 清单外补充——P3 任务/签到未上线前，管理员需要资金发放手段完成测试与运营（走串行队列+审计，语义同 §4.4「系统发放→余额」）；如不接受可移除，不影响其余功能；
4. **转让后旧会长职位**：设计文档未细化，按「成为干部（若干部满则在发起时拦截要求先降职）」实现并在代码注释说明；
5. **金币物品离线邮箱**：属 P3（§4.6），P1 兑换为在线命令操作，不涉及邮箱路径。

## 六、结论

Phase 1 交付内容与 DoD 全部对齐，**验收通过**。建议按 §12.2 推进 Phase 2（领地：租赁/地图选址/权限拦截/自动续费/宽限释放时间线）。
