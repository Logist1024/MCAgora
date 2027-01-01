# 工程地图：入口、事务与资产归属

[文档导航](../README.md) · [阶段状态](../development/STATUS.md) · [模块取舍](#modules) · [沿六条路径查代码](#flows) · [目标依赖与边界](#target)

**阅读口径**：第一表保留 M0 的初始取舍，非当前功能清单。下方配置和调用链已更新至 M1；可复跑证据、模拟范围及真服缺口见 [M1 交接](../development/handoff/M1.md)。目标仍按 [Q 基线](../../开发提示词/BASELINE.md) 取舍。

<a id="modules"></a>
## 从哪里改、哪些不能照搬

[根 POM](../../pom.xml) 没有子模块，构建一个 Java 25 插件；Spigot API、Gson 由环境提供，SQLite JDBC 原包名打入 JAR。[插件描述](../../src/main/resources/plugin.yml) 指向 [McAgoraPlugin](../../src/main/java/dev/mcagora/McAgoraPlugin.java)，注册 10 个根命令（`checkin` 和 `tasks` 共用执行器），管理员节点为 `guilds.admin`。下表记录 M0 时入口类之外的 17 个直属包，合计 80 个 Java 文件。**复用**指保留局部实现和测试约束；**修复、替换**是计划，不是 M0 已变更。

| 包及源码入口 | 复用依据 | 处置与验收重点 |
|---|---|---|
| [db](../../src/main/java/dev/mcagora/db/WriteQueue.java) | WAL、单写队列、事务模板、增量迁移 | M1 修复初始化失败传播；失败不能开放依赖入口，停服后无遗留写入 |
| [audit](../../src/main/java/dev/mcagora/audit/AuditLog.java) | 使用调用方连接记录动作、分值、对象与详情 | M1 补跨步骤操作编号和结果查询；M4/M7 接地点、范围、保留期与权限，不能以现有账目代替区域回滚 |
| [backup](../../src/main/java/dev/mcagora/backup/BackupService.java) | 在队列内尝试 checkpoint 后复制主库、轮转 | 修复完成判定、失败告警与重试；M8 从独立副本恢复并核账，不把单库备份当全服快照 |
| [cache](../../src/main/java/dev/mcagora/cache/DataCache.java) | UUID 账户、公会、邀请及冷却快照适合展示 | M1 修复提前发布，回滚不变、重载一致；会员归属现在遍历公会，扩容前实测 |
| [config](../../src/main/java/dev/mcagora/config/PluginConfig.java) | 缺键补齐、部分数值护栏、消息模板 | M1 清理失效选项，区分重启和重载，错误指出字段与回退值，见下表 |
| [util](../../src/main/java/dev/mcagora/util/Money.java) | 金额按分、费率舍入、日期键、UUID 和结果类型 | M1 统一输入精度、乘法上限、时区和错误映射；旧费率上限不是新经济规则 |
| [economy](../../src/main/java/dev/mcagora/economy/Ledger.java) | 有余额条件的扣减、同连接记账 | M1 替换普通实体金币双轨为可用/冻结钱包；连同掉落、指令、文案一起切换 |
| [guild](../../src/main/java/dev/mcagora/guild/GuildService.java) | 成员唯一、邀请时效、职位检查、资金池 | M1 先修回滚和连续移交；M5 替换管理员必建、全服踢人冷却、离线直接转权和退款给会长 |
| [land](../../src/main/java/dev/mcagora/land/ChunkMath.java) | 16×16、负坐标向下取整、有范围检查的 `long` 键 | M1 核实退款成本；M3 明确世界身份，M4/M5 分开个人额度与公会维护。现键只编码区块坐标，不跨世界唯一 |
| [shop](../../src/main/java/dev/mcagora/shop/ShopSellOps.java) | 目录、买卖价区分、排除插件标记物 | M1 替换跨槽扣物，M4 基础商店，M5 接额度和动态需求；普通物与同材质命名物混放不得误售 |
| [market](../../src/main/java/dev/mcagora/market/MarketService.java) | 成交同库结算、单件模板加数量、邮箱/托管分流 | M1 修复挂单快照、投递和领取中间状态；M5 再扩成交方式，争买只结算一次 |
| [special](../../src/main/java/dev/mcagora/special/SpecialItemService.java) | 购买与管理员发放共用限量条件更新 | 保留六人争三件测试，补最后一件竞争；M6 扩分类与来源，累计售出数不能代替单件编号 |
| [task](../../src/main/java/dev/mcagora/task/ScheduledTasks.java) | 日期补算、交易对手去重、定时入口 | M1 处理失败与关闭；M4/M6 替换挂机发钱、连续签到依赖和固定三任务，进度与消耗分开 |
| [listener](../../src/main/java/dev/mcagora/listener/PlayerListener.java) | 进退服、聊天回主线程、采集与击杀事件 | M1 改掉落、失败不吞进度；M4 补引导恢复，重复登录不能重复发奖 |
| [command](../../src/main/java/dev/mcagora/command/Prompts.java) | 命令别名、按玩家暂存输入 | M1 抽离买卖编排；M2/M4 补取消和超时返回。现在 `peek` 不判过期，聊天先取消再 `take` 判期，须验超时首句 |
| [gui](../../src/main/java/dev/mcagora/gui/MenuListener.java) | 按顶部 `MenuHolder` 路由、取消移物及拖拽 | M2 复用防误移，替换分散页面状态；M4 非命令全程能返回、刷新、重试 |
| [web](../../src/main/java/dev/mcagora/web/WebServer.java) | 内嵌静态服务、会话、限流和模块开关 | M1 共用资产用例；M2 打样、M7 以 Vue 3 + TS + Vite 构建替换原生页面，保留游戏可独立使用 |

**归档边界（Q8/Q119）**：`plugin/` 的 `com.mcagora` 是独立 Phase 1，`spike/phase0-smoke/` 是早期验证；保留原测试、来源与验收结论，二者不进入根构建。旧独立世界、62×62 编号和清容器工作单不是当前实现。不要把根 [区块测试](../../src/test/java/dev/mcagora/ChunkMathTest.java) 或 [迁移测试](../../src/test/java/dev/mcagora/SchemaV2MigrationTest.java) 当旧工程删除。`tools/web-preview/` 仅开发模拟，不是生产适配器；当前打入的是 [原生网页](../../src/main/resources/web/index.html)，不是模拟服务。

### 配置核对：M1

[运行目录](../../src/main/java/dev/mcagora/config/RuntimeFiles.java) → [默认值](../../src/main/resources/config.yml) → [校验](../../src/main/java/dev/mcagora/config/PluginConfig.java) → [装配](../../src/main/java/dev/mcagora/McAgoraPlugin.java)。选择环境后补缺，不用真实库跑开发工具。`/gadmin reload` 读取配置、消息、商店、特殊目录和译名；时区、世界、库名及网页服务参数（模块开关除外）变更拒绝热切换，失败继续用旧运行配置。普通实体币、未生效的新手初始金额、旧特殊目录路径等配置已退出默认模板。详见[隔离检查单](../operations/README.md#isolation)。

<a id="flows"></a>
## M1：沿一次操作追到落点

**启动与关闭**：[Startup](../../src/main/java/dev/mcagora/Startup.java) 检查迁移结果 → 预热账户、公会、租约、挂单 → 隔离交易和投递中间态 → 租约对账及日结 → `activate` 注册游戏入口、可选网页、监听、泵送和定时器。可选网页失败不开放令牌命令，不冒充网页已启动。关闭停任务、HTTP 和线程池，进度及在线时间入队，排空已受理任务，再关 [SQLite](../../src/main/java/dev/mcagora/db/Database.java)。无法执行的主线程回调不能靠关闭时盲补，遗留 `APPLYING` 下次启动转核对。

**事务边界**：[WriteQueue](../../src/main/java/dev/mcagora/db/WriteQueue.java) 的 `submit` 只串行，`submitTx` 才按 `Result.ok` 提交或回滚，双参数版在提交后、队列线程内发布单笔补丁。提交后补丁异常只告警，不能重新结算；无法确认回滚时停止使用写连接。库内回滚不撤销背包、世界或已发送的反馈。版本与新增表见 [Schema](../../src/main/java/dev/mcagora/db/Schema.java) 和[凭证说明](../development/handoff/M1.md#schema)。

### 1. 账户：可用、冻结和历史

[进服](../../src/main/java/dev/mcagora/listener/PlayerListener.java) → [Ledger.touch](../../src/main/java/dev/mcagora/economy/Ledger.java) 从库构造快照。[余额命令](../../src/main/java/dev/mcagora/command/BalanceCommand.java) → [PlayerHub](../../src/main/java/dev/mcagora/application/PlayerHub.java) 和 [Wallet](../../src/main/java/dev/mcagora/economy/Wallet.java) 查本人余额、收支、费用和凭证。普通实体币不再存取或掉落，[战斗](../../src/main/java/dev/mcagora/listener/CombatDropListener.java) 按怪物编号直接入账。旧任务及公会仍走同一可用余额，收支查询合并对应审计行，不重复计算交易奖励。

### 2. 物品：扣物、结算、投递和领取

1. [命令](../../src/main/java/dev/mcagora/command/ShopCommand.java)、[菜单](../../src/main/java/dev/mcagora/gui/ShopGui.java)和[网页](../../src/main/java/dev/mcagora/web/PluginWebApi.java) → [TradeActions](../../src/main/java/dev/mcagora/shop/TradeActions.java)。普通购买在 [TradeService](../../src/main/java/dev/mcagora/shop/TradeService.java) 一次事务扣款、登记待投递、写凭证和审计；特殊品另由 [SpecialItemService](../../src/main/java/dev/mcagora/special/SpecialItemService.java) 同事务扣限量。模板始终由主线程编码。
2. [上架](../../src/main/java/dev/mcagora/command/MarketCommand.java)和出售先落 [trade_ops](../../src/main/java/dev/mcagora/shop/TradeStore.java)，再由 [ShopSellOps](../../src/main/java/dev/mcagora/shop/ShopSellOps.java) 在主线程复核并只扣选中槽。成功后卖出入账或 `listInTx`；扣物已确认且结算回滚，原模板及扣除量进邮箱或托管；扣物不明不退。挂单成交、取消和过期以挂单号单次结算，[MarketService](../../src/main/java/dev/mcagora/market/MarketService.java) 保存待投递编号，成交分别记录卖家实收、税、公会费和任务奖励。
3. [DeliveryService](../../src/main/java/dev/mcagora/market/DeliveryService.java) → [DeliveryJournal](../../src/main/java/dev/mcagora/market/DeliveryJournal.java) 在同一事务写凭证、删除原行并审计；[DeliveryFlow](../../src/main/java/dev/mcagora/market/DeliveryFlow.java) 主线程按[单件模板](../../src/main/java/dev/mcagora/market/ItemCodec.java)逐件投递，再以独立事务登记结果和余量。`pump` 每批最多 32 条，单领和全领共用 `claim`；重启未确认结果只转 `REVIEW`，不自动重发。

### 3. 领地：租约不是个人所有权

[区块面板](../../src/main/java/dev/mcagora/gui/LandMapPanel.java)、命令、网页 → [LandService](../../src/main/java/dev/mcagora/land/LandService.java) 校验区块、身份、占用和公款。初租、手动续租由 [LeaseCosts](../../src/main/java/dev/mcagora/land/LeaseCosts.java) 逐段记录实付，退租仅退明日起完整覆盖的预付日；缺证拒退保留租约。自动续费按当日结算。旧宽限期后释放、[事件保护](../../src/main/java/dev/mcagora/land/LandListener.java)及单世界区块键仍非个人家园或新解散保护方案。

### 4. 公会：资金和领地分两步变化

[GuildService](../../src/main/java/dev/mcagora/guild/GuildService.java) 按事务复查成员和会长，提交后才更新账户、公会、邀请和冷却。全员长期离线不转让。旧即时解散退款给会长和另起 `releaseByGuildDetailed` 释放租约仍在；这不是 Q67/Q94/Q95 的公示清算与保护，无真实公产处置授权。

### 5. 网页：入口和业务凭证分开

[WebServer](../../src/main/java/dev/mcagora/web/WebServer.java) → [PluginWebApi.dispatch](../../src/main/java/dev/mcagora/web/PluginWebApi.java) 校验方法及模块，按会话 UUID 传递意图。公会、领地和挂单购买/取消仍用 `preview → execute`；商店、上架和领取使用操作号，背包写入不再以 HTTP 等待时长决定是否结算。`WEB_EXEC` 是追加的入口审计，不代替业务凭证。`/api/summary` 使用本人摘要，后续样板可复用 [MenuState](../../src/main/java/dev/mcagora/application/MenuState.java)。

### 6. 调度：触发不等于完成

[ScheduledTasks](../../src/main/java/dev/mcagora/task/ScheduledTasks.java) 名义每 30 秒提交[进度](../../src/main/java/dev/mcagora/listener/TaskProgressListener.java)并泵送，确认失败按原日期退回内存，未知不盲重试。每分钟预警、检查失联、租约补日、挂单过期、托管回填、在线计时和备份检查；每 5 分钟刷新在线时间。[备份](../../src/main/java/dev/mcagora/backup/BackupService.java) 默认 04:00 后触发，WAL 合并失败拒绝复制，下轮可重试；仅数据库，非整服快照。

<a id="target"></a>
## 目标依赖与交付边界（不是现有架构承诺）

箭头表示左侧使用右侧能力。保留单服单插件，图中是职责而非新 Maven 模块；游戏不依赖网页、公会或客户端 Mod 才能完成首日路径。

```text
游戏菜单 / 世界交互 / 命令 ─┐
网页玩家端 / 独立管理入口 ─┼→ 共用用例（身份、权限、预览、执行、进度、错误）
周期任务 / 启动恢复 ───────┘       ├→ 领域规则 → 存储接口 → SQLite 写队列、审计、可重建快照
                                  └→ 平台接口 → 主线程：在线、背包、位置、世界、通知
手册与建议 → 玩家摘要 + 可执行操作 → 委托 / 购物 / 选地 / 回家
采集与委托 → 事件判定或交付核验 → 钱包、物品交付、成长记录
个人家园 → 世界身份、区块保护、个人额度、权限、传送 → 钱包（仅扩张购买等收费操作）
公会经营 → 成员权限、项目、独立资金池、驻地保护；交易 → 钱包冻结、库存、托管与交付
资源轮换 → 受管世界、撤离与落点、遗物归属及费用时钟；地表地图 → 已有地形与授权快照
开发期资产工具 → 原创源件、许可与构建记录 → 推荐资源包 / 原版降级、随包网页静态资源
```

**接入约束（Q23/Q26/Q105/Q111–114）**：入口只收集意图并展示结果。服务端执行时复核角色、费用、数量和状态；平台在主线程核实在线、原槽与元数据，领域和存储不持有 `Player` 或操作背包。库内同一业务写入保留操作编号、去重依据和审计，提交后才发布该笔快照。跨背包过程分别记录预期量、已确认量和剩余量；结果不明时隔离待核查，不能因超时重新扣款或重发。对账以持久记录与实际交付为准，页面和缓存都不是权威账本。具体状态名、表结构由 M1 记录，不在 M0 定死。

**回归分层（Q107）**：M0 的数量基线见[旧记录](../development/BASELINE.md)，M1 见[交接](../development/handoff/M1.md)。[TestEnv](../../src/test/java/dev/mcagora/support/TestEnv.java#L73-L109) 用临时 SQLite、真实队列和默认规则，不经插件完整启动；保留 [账本并发](../../src/test/java/dev/mcagora/LedgerConcurrencyTest.java)、[市场成交](../../src/test/java/dev/mcagora/MarketTest.java)、[限量库存](../../src/test/java/dev/mcagora/SpecialItemStockTest.java)、[租约时间线](../../src/test/java/dev/mcagora/LandSettlementTest.java)。[WebE2eTest](../../src/test/java/dev/mcagora/WebE2eTest.java#L22-L44) 是本机 HTTP 加 `TestApi`，不是生产适配器；[保护契约](../../src/test/java/dev/mcagora/LandProtectionContractTest.java)、[物品数量契约](../../src/test/java/dev/mcagora/DeliveryAmountContractTest.java) 含源码扫描，不能证明背包、多人事件或重启恢复。替换旧玩法时保留原测试意图与历史依据，用新断言证明不变量；实测状态另见[阶段记录](../development/STATUS.md)。
