# McAgora

给 Minecraft 小圈子服务器的一套**"社交 + 经济 + 领地"**玩法插件（Spigot 26.1.2）。公会组织、金币经济、租赁领地、商店市场、每日任务、特殊物品、网页控制台，全部在一个插件里；所有资金/物品写操作走单线程串行队列 + SQLite 事务，防复制防刷钱。

| 项目 | 内容 |
|---|---|
| 服务端 | Spigot `26.1.2-R0.1-SNAPSHOT`（MC 26.1.2，协议 775 待客户端终证） |
| JDK | Java 25（编译 `--release 25`，运行需 JDK 25+） |
| 当前版本 | **0.5.0**（Phase 1~4 + 主世界按区块领地 D-039~D-046） |
| 构建 | Maven 3.9.x，产物 `target/McAgora-0.5.0.jar`（shade 内嵌 sqlite-jdbc，不重定位） |
| 规格 | 设计文档 `docs/Minecraft服务器插件设计文档_v1.4.md`（唯一规格来源） |

---

## 1. 构建

```bash
# 环境变量（Windows / Git Bash 示例）
export JAVA_HOME="C:/Program Files/Microsoft/jdk-25.0.5.103-hotspot"
MVN="C:/Users/Logist/mcphase0/maven/apache-maven-3.9.16/bin/mvn"

"$MVN" -o -Dmaven.repo.local=C:/Users/Logist/mcphase0/.m2 test    # 全部测试
"$MVN" -o -Dmaven.repo.local=C:/Users/Logist/mcphase0/.m2 package # 产出插件 jar
```

- 离线构建需本地仓库含依赖（`C:/Users/Logist/mcphase0/.m2`；注意参数拼写是 `maven.repo.local`）。
- 新增依赖时去掉 `-o` 联网拉取；被 shade 的库默认原样进入插件 jar（sqlite-jdbc 不可重定位——JNI）。
- 测试：**153/153 全绿**（JUnit 5，无 MockBukkit；领域逻辑纯 JVM 可测）。

## 2. 部署

1. 把 `target/McAgora-0.5.0.jar` 放进服务器 `plugins/`（**先删旧版本 jar**，避免同名重复加载）。
2. 服务端 JVM 参数需含 `--enable-native-access=ALL-UNNAMED`（SQLite JNI 在 JDK 25 下需要）。
3. 启动后自动：迁移 SQLite schema（只增不改）、补写配置文件里缺失的新配置项（已有的配置不动，改写前留 `.bak`）、启动对账（租约释放/未投递物品）、网页服务（如启用）。**不再创建独立领地世界**——领地就在主世界 `world` 按区块租用（D-039）。
4. 数据文件：`plugins/McAgora/mcagora.db`（WAL）；每日 04:00 自动备份到 `plugins/McAgora/backups/`（保留 7 份）。

### 首次开服配置清单
- `/gadmin create <公会名> <标签> <会长>` 创建公会（玩家不能自建，§3.2）。
- 会长进服后 `/guild deposit` 充值资金池 → 站在主世界区块里 `/land rent`（或 `/land map` 查看周围区块）。
- 网页控制台见 §5。

## 3. 配置文件一览（plugins/McAgora/）

| 文件 | 内容 | 热重载 |
|---|---|---|
| `config.yml` | 全部数值与开关：时区、汇率/初始余额、金币物品、公会参数、预警线、领地租金/上限/宽限、商店价差、市场（税/挂单/邮箱）、任务目标与奖励、签到/在线、打怪掉落、特殊物品、网页服务 | `/gadmin reload` |
| `messages.yml` | 全部文案（& 颜色码 + 占位符）；升级时缺失的新文案自动补写进文件，已有的文案（含自己改过的）不覆盖 | `/gadmin reload` |
| `shop.yml` | 系统商店目录（分类→买价；卖价默认 60%，可覆盖或 `none` 不可卖） | `/gadmin reload` |
| `special-items.yml` | 特殊物品目录（类别/价格/限量/冷却/效果） | `/gadmin reload` |
| `item-names.yml` | 网页控制台用的物品中文名对照表（材质 → 中文名，取自官方语言文件，可自行增改）。游戏内的物品名由客户端按玩家语言显示，不读这张表 | `/gadmin reload` |
| `mcagora.db` | SQLite（WAL）：v1 公会货币 → v2 领地 → v3 市场/邮箱/任务 → v4 限量/token | 自动迁移 |

## 4. 命令与权限

### 玩家命令（默认全员可用）

| 命令 | 说明 |
|---|---|
| `/balance`（/bal） | 查余额；`/balance deposit [all\|数量]` 金币物品→余额；`/balance withdraw <数量>` 余额→金币物品 |
| `/guild`（/g） | 不带参数=面板；`info/panel/invite/accept/decline/kick/promote/demote/transfer/leave/deposit/fee/dissolve [confirm]`；`/g <消息>` 公会频道 |
| `/land` | 不带参数=我的领地；`map [cx cz]` 周围区块地图；`rent [天数] [premium]` 租当前所在区块；`info [cx cz]`；`renew [天数]`；`auto <on\|off>`；`unrent [cx cz]` 退租（剩余整天数×日租退回资金池）；`tp [cx cz]` |
| `/shop` | 商店 GUI；`/shop buy <物品\|special_id> [数量]`；`/shop sell <物品\|hand> [数量]`（带系统 PDC 的物品拒收） |
| `/market` | 市场 GUI；`/market sell <单价> [数量]`（手持上架）；`buy <编号>`；`cancel <编号>`；`mine` |
| `/mail` | 邮箱 GUI；`/mail claim <编号>`；`/mail claim all` |
| `/checkin` | 每日签到（连签第 7 天 100） |
| `/tasks` | 每日任务与在线奖励面板（任务完成时聊天栏有提示；界面上的数值跟随 `config.yml`） |
| `/web token` / `/web reset` | 生成/重置网页令牌（明文只显示一次） |

### 管理员命令（权限 `guilds.admin`，OP 默认）

| 命令 | 说明 |
|---|---|
| `/gadmin create <名> <标签> <会长>` | 创建公会 |
| `/gadmin dissolve <公会名>` | 强制解散（资金池退现任会长；领地租约直接收回，容器物品保留；名字和标签随之释放，可被新公会重新使用） |
| `/gadmin transfer <公会名> <玩家>` | 强制转让会长 |
| `/gadmin info <公会名>` / `list` | 详情/列表 |
| `/gadmin reload` | 重载全部配置与文案（库内抽成不变） |
| `/gadmin landinfo <cx> <cz>` / `landrelease <cx> <cz>` / `landlist <公会名>` | 区块领地管理（坐标为区块坐标；释放只删租约、容器物品保留，写审计并通知该公会在线成员） |
| `/gadmin giveitem <玩家> <物品id> [数量]` | 特殊物品发放（限量品同样扣额度） |

权限节点：`mcagora.balance` / `mcagora.guild` / `mcagora.land` / `mcagora.shop` / `mcagora.market` / `mcagora.mail` / `mcagora.daily` / `mcagora.web`（均 default: true）、`guilds.admin`（op）。

## 5. 网页控制台

- 游戏内 `/web token` 拿令牌（明文只显示一次，7 天有效）→ 浏览器打开 `http://127.0.0.1:8080/` 登录。
- 功能：只读总览（余额/公会资金/领地租约/我的挂单）→ 公会管理（存款/抽成/踢人/转让/解散/邀请，两步确认）→ 领地（以玩家为中心的**无限区块地图**：拖拽平移/滚轮缩放、出生点双圈、头像标记，可租地/续租/自动续费/退租/传送）→ 商店与市场（购买/取消）。
- 安全：token 只存 SHA-256 哈希；HttpOnly+SameSite 会话 + CSRF；登录限流（同 IP 10 分钟 5 次锁 15 分钟）；默认只监听 127.0.0.1——对公网开放需内嵌 TLS 或 Nginx 反代，**详见 [docs/网页控制台部署说明.md](docs/网页控制台部署说明.md)**。
- 模块灰度：`web.modules.*` 可设 off/readonly/readwrite。

## 6. 玩法速览（数值默认值，全部可配置）

- **公会**：一人一会、邀请 5 分钟过期、干部 ≤5、踢人 24h 全服冷却、会长 30 天不在线自动移交；资金池存入即属公会不可提取（唯一出口=解散退还会长）。
- **交易税**：市场成交按全额 5% 基础税 + 卖家公会抽成（干部 0.2%/成员 0.5%，会长免收，上限 5%），税入回收、抽成入池。
- **领地**：主世界按区块（16×16）租地、数量不限；普通 5.00/天、高级 15.00/天（高级仅会长/干部可进/交互）；出生点 16 格禁破坏/放置（OP 可绕过）、128 格禁租；预付 ≤30 天、自动续费默认开、宽限 3 天、到期/退租/管理员释放**只删租约、容器物品保留**。
- **市场**：挂单免费、10 单/人、48h 过期/取消经**统一投递**（在线且背包有空→背包，否则邮箱/托管）、托管未清空不可上架。
- **日常**：任务 采集/击杀/交易各一（30/40/30，全完成 +50）；签到 20（连 7 天 100）；在线 30 分钟 10（日上限 80）；普通怪掉 1~3 金币、精英怪 10~20（近身 ≤16 格判定）。
- **特殊物品**：功能/消耗/收藏三类（500~2000 / 50~300 / 1000~5000），部分全服限量（并发防超卖）。

## 7. 开发与文档

- 架构：领域服务（无 Bukkit）+ 写队列事务 + 内存缓存快照；Bukkit 层只做薄适配；HTTP 线程不碰 Bukkit。
- 决策记录：`docs/实现决策记录.md`（D-001~D-046）。
- 验收自检表：`docs/Phase1验收自检表.md`（含备份恢复演练记录）~ `docs/Phase4验收自检表.md`（各含人工进服实测清单）。
- 人工实测：`docs/人工进服实测记录.md`（2026-12-19 ~ 12-20 真人进服实测的结果、由此修复的问题、未测项目与续测操作指南；**下次续测从 §0「下次续测从这里开始」接着做**，进度与库/服快照见 §3、§6）。
- 部署说明：`docs/网页控制台部署说明.md`。
- 历史留档（不参与根构建）：`plugin/`（Phase 1 独立实现，`com.mcagora`，1.0.0-P1）、`spike/phase0-smoke/`（Phase 0 冒烟 spike）、`docs/Phase0验证记录.md`、`docs/Phase1验收报告.md`、`docs/主世界区块领地改造-任务提示词.md`（一次性工作单）。主线实现为根目录 `src/`（`dev.mcagora`）。
- 测试：`mvn test`（153 个，含区块数学/64 位 key、出生点双圈、退租退款、§5.5 逐日时间线、税费对账、并发守恒、token/限流/CSRF、HTTP 端到端、无旁路写扫描、GUI 基座扫描、文案参数对位扫描、领地通知渲染、富文本拆分、玩家可见文本扫描、怪物判定、公会解散释放名字/标签、强制释放通知、任务完成提示、界面数值文案、配置补写、网页物品中文名）。
