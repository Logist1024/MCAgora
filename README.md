# McAgora

给 Minecraft 小圈子服务器的一套**"社交 + 经济 + 领地"**玩法插件（Spigot 26.1.2）。公会组织、金币经济、租赁领地、商店市场、每日任务、特殊物品、网页控制台，全部在一个插件里；所有资金/物品写操作走单线程串行队列 + SQLite 事务；发布前审计修复见 D-047，已知边界见 [项目进度总览](docs/项目进度总览.md) §5。

| 项目 | 内容 |
|---|---|
| 服务端 | Spigot `26.1.2-R0.1-SNAPSHOT`（MC 26.1.2；协议 775 已由 Phase 0 status ping 实测，2026-12-19/20 真实 26.1.2 客户端已成功进服） |
| JDK | Java 25（编译 `--release 25`，运行需 JDK 25+） |
| 当前版本 | **0.6.1**（Phase 1~4 + 主世界按区块领地 + 网页控制台重构 + 发布收尾/缺陷修复；2026-12-26 核对） |
| 构建 | Maven 3.9.x，产物 `target/McAgora-0.6.1.jar`（shade 内嵌 sqlite-jdbc，不重定位） |
| 规格 | 设计基线 `docs/Minecraft服务器插件设计文档_v1.4.md`（玩法与原始规格；与后置裁决冲突时以 `docs/实现决策记录.md` 与当前代码为准） |

---

## 0. 当前进度速览（2026-12-24）

- **已完成**：Phase 0~4 + 主世界按区块领地改造（v0.5.0）；**D-047 审计修复**；**0.6.0 网页控制台重构**（7 视图、引导/可视化、公会社群管理、日常/邮箱、背包卖出/上架）；**0.6.1 发布收尾与关键缺陷修复**（配置护栏、余额缓存回填、`/land tp` 归属、解散通知、`/api/land` 上限、管理员本地化、出生点桶/爆炸/点燃/悬挂保护）；自动化测试 **175/175 通过**（2026-12-26）；12-19~20 已由真人客户端跑通货币、公会、商店/邮箱、任务/打怪、特殊物品和 v0.5.0 区块领地的单人流程。
- **待闭环**：真人客户端在线的背包类操作（商店购买/卖出、市场购买/上架、邮箱领取、领地传送）、双人/多人（领地保护、高级区块权限、市场成交、限量并发等）、D-032~D-036 的真人复核，以及发布前 `online-mode=true`、资源包、生产 HTTPS。**0.6.0/0.6.1 已在测试服启动（0 异常）并用真实浏览器登录走查 7 视图**（见实测记录 §10）。
- **明确延后/未实现**：商店 GUI 的“特殊物品”分类（`special.shop-category` 暂未被代码读取）、资源包贴图、公会成长/公会任务、Boss。
- 完整状态、已发现边界与下一步：**[docs/项目进度总览.md](docs/项目进度总览.md)**；全部文档索引：**[docs/README.md](docs/README.md)**。

---

## 1. 构建

```bash
# 环境变量（Windows / Git Bash 示例）
export JAVA_HOME="C:/Program Files/Microsoft/jdk-25.0.5.103-hotspot"
MVN="C:/Users/Logist/mcphase0/maven/apache-maven-3.9.16/bin/mvn"

"$MVN" -o "-Dmaven.repo.local=C:/Users/Logist/mcphase0/.m2" test    # 全部测试
"$MVN" -o "-Dmaven.repo.local=C:/Users/Logist/mcphase0/.m2" package # 产出插件 jar
```

- 离线构建需本地仓库含依赖（`C:/Users/Logist/mcphase0/.m2`；注意参数拼写是 `maven.repo.local`）。**PowerShell 下请给该参数加引号**（未加引号会被拆成多个参数，Maven 报 `No plugin found for prefix '.repo.local...'`）；且默认 `java` 可能是 JDK 11，务必先设置 `JAVA_HOME`（或 `$env:JAVA_HOME=...` 并同步 `$env:Path`）。
- 新增依赖时去掉 `-o` 联网拉取；被 shade 的库默认原样进入插件 jar（sqlite-jdbc 不可重定位——JNI）。
- 测试：**175/175 全绿**（JUnit 5，无 MockBukkit；领域逻辑纯 JVM 可测；2026-12-26 发布收尾后复跑；含 `WebFeatureApiTest`、`ConfigGuardTest`、`LandProtectionContractTest`）。

## 2. 部署

1. 把 `target/McAgora-0.6.1.jar` 放进服务器 `plugins/`（**先删旧版本 jar**，避免同名重复加载）。
2. 服务端 JVM 参数需含 `--enable-native-access=ALL-UNNAMED`（SQLite JNI 在 JDK 25 下需要）。
3. 启动后自动：迁移 SQLite schema（只增不改）、补写配置文件里缺失的新配置项（已有的配置不动，改写前留 `.bak`）、启动对账（租约释放/未投递物品）、网页服务（如启用）。**不再创建独立领地世界**——领地就在主世界 `world` 按区块租用（D-039）。
4. 数据文件：`plugins/McAgora/mcagora.db`（WAL）；每日 04:00 自动备份到 `plugins/McAgora/backups/`（保留 7 份）。**自动备份只包含 SQLite 主库**，不含配置、世界存档与插件 jar，请另行备份。

### 首次开服配置清单
- `/gadmin create <公会名> <标签> <会长>` 创建公会（玩家不能自建，§3.2）。
- 会长进服后 `/guild deposit` 充值资金池 → 站在主世界区块里 `/land rent`（或 `/land map` 查看周围区块）。
- 网页控制台见 §5。

### 从 0.5.0 / 0.6.0 升级到 0.6.1

- **无数据库 schema 变更**，直接替换 jar 即可；`web.*` 监听/TLS/会话/限流参数修改后仍需重启生效（见 §5）。
- 网页新增“需在线/读背包”的操作（商店卖出、市场上架、邮箱领取等）；前端为原生零构建资源，已随 jar 内置。

### 从 ≤0.4.x 升级到 0.5.0（重要）


1. 停服并备份 `mcagora.db`、`config.yml` 等数据。
2. 检查 `plugins/McAgora/config.yml` 的 `land.world.name` 必须是 `world`；`ConfigSync` 只补缺失键、**不会覆盖旧值**。旧值若仍是 `mcagora_land`，会找不到主世界、领地规则与保护全部失效；同时按需核对 `land.rent.*`、`land.limits.*`（旧默认 20/60、3/1 不会自动改）。
3. 确认旧库 `land_leases` 为 **0 行**；旧 62×62 网格的 `plot_id` 没有 v5 迁移，不兼容新 64 位区块 key，有旧租约须先导出/清空或人工迁移。
4. 删旧 jar、放新 jar 启动，确认日志加载主世界且无 `mcagora_land` 创建、启动 0 ERROR/SEVERE。

## 3. 配置文件一览（plugins/McAgora/）

| 文件 | 内容 | 热重载 |
|---|---|---|
| `config.yml` | 主要数值与开关：时区、汇率/初始余额、金币物品、公会参数、预警线、领地租金/上限/宽限、商店价差、市场（税/挂单/邮箱）、任务目标与奖励、签到/在线、打怪掉落、特殊物品、网页服务。未接线/保留项：`special.shop-category`（GUI 分类延后）、`special.catalog-file`、`debug` | `/gadmin reload`（**`web.*` 监听/端口/TLS/会话/限流参数需重启**；`web.modules` 灰度可 reload 生效） |
| `messages.yml` | 主要文案（& 颜色码 + 占位符）；部分 GUI/管理员输出仍为代码内中文；升级时缺失的新文案自动补写，已有的文案（含自己改过的）不覆盖 | `/gadmin reload` |
| `shop.yml` | 系统商店目录（分类→买价；卖价默认 60%，可覆盖或 `none` 不可卖） | `/gadmin reload` |
| `special-items.yml` | 特殊物品目录（类别/价格/限量/冷却/效果） | `/gadmin reload` |
| `item-names.yml` | 网页控制台用的物品中文名对照表（材质 → 中文名，取自官方语言文件，可自行增改）。游戏内的物品名由客户端按玩家语言显示，不读这张表 | `/gadmin reload` |
| `mcagora.db` | SQLite（WAL）：v1 公会货币 → v2 领地 → v3 市场/邮箱/任务 → v4 限量/token | 自动迁移 |

## 4. 命令与权限

### 玩家命令（默认全员可用）

| 命令 | 说明 |
|---|---|
| `/balance`（/bal） | 查余额；`/balance deposit [all\|数量]` 金币物品→余额；`/balance withdraw <数量>` 余额→金币物品 |
| `/guild`（/g） | 不带参数=面板；`info/panel/invite/accept/decline/kick/promote/demote/transfer/leave/deposit/fee/dissolve [confirm]/chat`；`/g <消息>` 或 `/guild chat <消息>` 公会频道 |
| `/land` | 不带参数=我的领地；`map [cx cz]` 周围区块地图（需已入会）；`rent [天数] [premium]` 租当前所在区块；`info [cx cz]`；`renew [天数]`；`auto <on\|off>`；`unrent [cx cz]` 退租（剩余整天数×日租退回资金池）；`tp [cx cz]`。**`rent/renew/auto/unrent` 仅会长/干部**；`tp [cx cz]` 不校验归属，高级区块仍受进入保护拦截 |
| `/shop` | 商店 GUI；`/shop buy <物品\|special_id> [数量]`；`/shop sell <物品\|hand> [数量]`（带系统 PDC 的物品拒收；`sell hand` 按手持材质清点主背包全部同材质物品；非法/非正数量报错中止） |
| `/market` | 市场 GUI；`/market sell <单价> [数量]`（手持上架，**缺省=整组**；非法/非正数量报错中止）；`buy <编号>`；`cancel <编号>`；`mine` |
| `/mail` | 邮箱 GUI；`/mail claim <编号>`；`/mail claim all` |
| `/checkin` | 每日签到（连签第 7 天 100） |
| `/tasks` | 每日任务与在线奖励面板（任务完成时聊天栏有提示；界面上的数值跟随 `config.yml`） |
| `/web` / `/web token` / `/web reset` | 无参数显示可点击的网页链接与 `/web token` 建议；生成/重置网页令牌（明文只显示一次，可点击复制） |

### 管理员命令（权限 `guilds.admin`，OP 默认）

| 命令 | 说明 |
|---|---|
| `/gadmin create <名> <标签> <会长>` | 创建公会 |
| `/gadmin dissolve <公会名>` | 强制解散（资金池退现任会长；领地租约直接收回，容器物品保留；名字和标签随之释放，可被新公会重新使用；解散收回领地**不会**另发释放通知，已知缺口） |
| `/gadmin transfer <公会名> <玩家>` | 强制转让会长 |
| `/gadmin info <公会名>` / `list` | 详情/列表 |
| `/gadmin reload` | 重载 `config.yml`、`messages.yml`、`shop.yml`、`special-items.yml`、`item-names.yml`（库内抽成/租约等数据不变；`web.*` 监听参数需重启） |
| `/gadmin landinfo <cx> <cz>` / `landrelease <cx> <cz>` / `landlist <公会名>` | 区块领地管理（坐标为区块坐标；释放只删租约、容器物品保留，写审计并通知该公会在线成员） |
| `/gadmin giveitem <玩家> <物品id> [数量]` | 特殊物品发放（限量品同样扣额度） |

权限节点：`mcagora.balance` / `mcagora.guild` / `mcagora.land` / `mcagora.shop` / `mcagora.market` / `mcagora.mail` / `mcagora.daily` / `mcagora.web`（均 default: true）、`guilds.admin`（op）。

## 5. 网页控制台（0.6.x）

- 游戏内 `/web token` 拿令牌（明文只显示一次，7 天有效）→ 浏览器打开 `http://127.0.0.1:8080/` 登录。
- **导航**：总览 / 公会 / 领地 / 商店与市场 / 日常 / 邮箱，右上「帮助」抽屉（玩法/术语/命令速查）；首次登录有上手三步引导。
- **总览**：余额、公会资金、领地数（含最近到期倒计时）、今日任务环形进度；今日状态（邮箱/签到/在线奖励/成员数）；上手清单；领地租约与我的挂单。
- **公会**：成员列表（职位/在线/入会时间）；存入（快捷金额）；会长改抽成、成员行内升/降职、踢人、转让、邀请、解散；干部可邀请/踢普通成员；成员可退会。全部走服务端 `preview → execute` 二次确认。
- **领地**：以玩家为中心的**无限区块画布地图**（拖拽/缩放/出生点双圈/头像标记），点区块可租地/续租/自动续费/退租/传送；附我的领地列表与到期倒计时。
- **商店与市场**：系统商店（分类筛选/搜索/买 1/买 16）、特殊物品、玩家市场（购买）、我的上架（取消）；**我的背包·卖出/上架**（在线可用，从背包选物卖给商店或挂到市场）。
- **日常**：每日任务进度条、签到按钮、在线奖励进度。**邮箱**：待领物品列表、单件/一键领取（需在线）。
- **两步确认范围**：公会、领地、市场操作走服务端 `preview → execute`（60 秒一次性确认令牌）；**商店/特殊物品购买、日常签到、邮箱领取、市场上架、商店卖出**为直接口（浏览器二次确认 + 在线/背包校验），不走服务端确认令牌。
- **需要在线（读写背包）**：商店购买、市场购买、市场上架、商店卖出、邮箱领取、领地传送。
- 配置重载：修改 `web.bind/port/tls/trust-proxy/allow-plain-http/限流/会话/max-body-bytes` 后**必须重启服务器**；`web.modules.*` 灰度可通过 `/gadmin reload` 即时生效（详见部署说明 §1）。
- 安全：token 只存 SHA-256 哈希；HttpOnly+SameSite 会话 + CSRF；登录限流（同 IP 10 分钟 5 次锁 15 分钟）；默认只监听 127.0.0.1——对公网开放需内嵌 TLS 或 Nginx 反代，**详见 [docs/网页控制台部署说明.md](docs/网页控制台部署说明.md)**。
- 审计：成功执行的公会/领地/市场写操作、商店买卖、市场上架、签到、邮箱领取写 `WEB_EXEC`；登录/登出/失败/令牌生成与重置另有 `WEB_*` 留痕。真实 `PluginWebApi` 已于 2026-12-26 在测试服 + 真实浏览器走查（见实测记录 §10）；在线背包类操作仍需真人客户端补验。
- 前端约束：原生 HTML/CSS/JS、零构建；CSP `script-src/style-src 'self'`（无内联），全部 `data-action` 事件委托。本地 mock 预览工具见 `tools/web-preview/mock-server.mjs`（仅开发，不打包）。
- 模块灰度：`web.modules.*` 可设 off/readonly/readwrite。

## 6. 玩法速览（默认值；可配项见 `config.yml`，部分说明文字/数值仍硬编码，见进度总览 §5）

- **公会**：一人一会、邀请 5 分钟过期、干部 ≤5、踢人 24h 全服冷却、会长 30 天不在线自动移交；资金池存入即属公会，玩家不可提取；用于付租金/退租退款，解散时余额退现任会长。
- **交易税**：市场成交按全额 5% 基础税（`market.base-tax`，D-047 起生效）+ 卖家公会抽成（干部 0.2%/成员 0.5%，会长免收，公会抽成上限 5%），合计最高 10%；税入回收、抽成入池。
- **领地**：主世界按区块（16×16）租地、数量不限（可配）；普通 5.00/天、高级 15.00/天（高级仅会长/干部可进/交互）；仅会长/干部可租/续/自动续费/退租；出生点 16 格禁破坏/放置（OP 可绕过；不含桶/爆炸/点燃，见总览 §5）、128 格禁租；预付 ≤30 天、自动续费默认开、宽限 3 天、到期/退租/管理员释放**只删租约、容器物品保留**。
- **市场**：挂单免费、10 单/人、48h 过期/取消经**统一投递**（在线且背包有空→背包，否则邮箱/托管）、托管未清空不可上架。
- **日常**：任务 采集/击杀/交易各一（30/40/30，全完成 +50）；签到 20（连 7 天 100）；在线 30 分钟 10（日上限 80）；普通怪掉 1~3 金币、精英怪 10~20（近身 ≤16 格判定）。
- **特殊物品**：功能/消耗/收藏三类（500~2000 / 50~300 / 1000~5000），部分全服限量（并发防超卖；多件购买/发放按数量扣款与发货，D-047 修复）。

## 7. 开发与文档

- 架构：领域服务（无 Bukkit）+ 写队列事务 + 内存缓存快照；Bukkit 层只做薄适配；HTTP 线程不碰 Bukkit。
- 当前进度与待办：**[docs/项目进度总览.md](docs/项目进度总览.md)**（2026-12-24 核对；先看这个）。
- 文档索引与阅读顺序：**[docs/README.md](docs/README.md)**（区分当前有效、阶段时点记录、历史留档、已被取代）。
- 决策记录：[docs/实现决策记录.md](docs/实现决策记录.md)（D-001~D-049；D-047 审计修复；D-048 为 0.6.0 网页控制台重构；D-049 为 0.6.1 发布收尾与缺陷修复）。
- 验收自检表：`docs/Phase1验收自检表.md`（含备份恢复演练记录）~ `docs/Phase4验收自检表.md`（各含人工进服实测清单；除 P1 外均为阶段时点记录）。
- 人工实测：[docs/人工进服实测记录.md](docs/人工进服实测记录.md)（2026-12-19 ~ 12-20 的结果、修复、未测项与续测手册；**剩余待测从 §0 与进度总览 §4 接着做**；10:00 快照属 v0.4.0，v0.5.0 结果见 §9）。
- 部署说明：[docs/网页控制台部署说明.md](docs/网页控制台部署说明.md)。
- 历史留档（不参与根构建）：`plugin/`（Phase 1 独立实现，`com.mcagora`，1.0.0-P1）、`spike/phase0-smoke/`（Phase 0 冒烟 spike）、`docs/Phase0验证记录.md`、`docs/Phase1验收报告.md`、`docs/Phase2验收自检表.md`（旧领地设计，已被取代）、`docs/主世界区块领地改造-任务提示词.md`（一次性工作单）。主线实现为根目录 `src/`（`dev.mcagora`）。
- 测试：`mvn test`（175 个，含区块数学/64 位 key、出生点双圈、退租退款、税费对账、并发守恒、token/限流/CSRF、HTTP 端到端、无旁路写扫描、GUI 基座扫描、文案参数对位扫描、领地通知渲染、富文本拆分、玩家可见文本扫描、怪物判定、公会解散释放名字/标签、任务完成提示、配置补写、网页物品中文名，以及 D-047 特殊物品多件/费率/税费/`WEB_EXEC` 策略；0.6.0 `WebFeatureApiTest`（新路由/升降职退会/新接口审计/背包在线契约）；0.6.1 `ConfigGuardTest`（配置护栏）、`LandProtectionContractTest`（出生点保护/tp 归属/解散派发）。未覆盖到的运行时路径见进度总览 §4/§5）。
