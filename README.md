# MCAgora —— Minecraft 服务器公会/经济/领地玩法插件

朋友小圈子服务器的「社交 + 经济 + 领地」多人玩法插件。当前为 **Phase 1（公会 + 货币基座）**，需求与数值唯一来源见 [设计文档 v1.4](docs/Minecraft服务器插件设计文档_v1.4.md)。

## 技术栈（Phase 0 已实证）

| 项 | 值 |
|---|---|
| Minecraft | Java Edition 26.1.2（协议号 775、数据版本 4790，实测核对一致） |
| 服务端 | Spigot（BuildTools 构建 `4632-Spigot-566f972-690a402`） |
| Java | 25（Temurin 25.0.5.1+2 LTS，编译目标 `--release 25`，class 69） |
| 存储 | SQLite（WAL 模式）+ 单写连接 + 串行队列（单工作线程，事务包裹） |
| 依赖 | 仅 `spigot-api`（provided）与 `sqlite-jdbc`（shade 内嵌）——无 ORM/框架 |

## 构建

```bash
# 前置：JDK 25 + Maven 3.9+，spigot-api 需先用 BuildTools 安装到本地仓库（--rev 26.1.2）
cd plugin
mvn clean package        # 产出 target/MCAgora-1.0.0-P1.jar（含 sqlite-jdbc shade）
mvn test                 # 精度单测 + 串行队列并发压测（8 线程 × 500 笔转账）
```

## 部署

1. 服务器目录放入 `spigot-26.1.2.jar`，`eula.txt` 设 `eula=true`；
2. 将 `target/MCAgora-1.0.0-P1.jar` 复制到 `plugins/`；
3. 启动服务器：`java -Xms512M -Xmx2G -jar spigot-26.1.2.jar nogui`；
4. 首次启动自动生成 `plugins/MCAgora/config.yml`（§8 全部默认数值）与 `data/mcagora.db`（WAL）；
5. 调整数值后用 `/gadmin reload` 重载（存储路径变更需重启）。

数据与备份：
- 数据库：`plugins/MCAgora/data/mcagora.db`
- 备份：`plugins/MCAgora/backups/mcagora-<时间戳>.db`（每日 `backup.hour` 时刻自动；保留 `backup.keep` 份）
- 恢复：**停服** → 用备份文件替换 `data/mcagora.db` → 启服（不提供游戏内恢复命令，防误操作）

## 命令一览（Phase 1）

### 玩家命令

| 命令 | 说明 |
|---|---|
| `/balance` | 查询余额与背包金币（显示 2 位小数，内部以分存储） |
| `/balance deposit <all\|数量>` | 金币物品 → 余额（1 枚 = 1.00，可配置） |
| `/balance withdraw <数量>` | 余额 → 金币物品（正整数枚） |
| `/guild` 或 `/guild panel` | 打开公会面板（信息/成员/快捷存入） |
| `/guild info` | 公会详情（成员/资金池/费率） |
| `/guild invite <玩家>` | 邀请（会长/干部；5 分钟有效；被邀请者在线） |
| `/guild accept [公会名]` | 接受邀请入会（多人邀请时需指定） |
| `/guild invites` | 查看自己的有效邀请 |
| `/guild leave` | 退会（会长需先转让或解散） |
| `/guild kick <成员>` | 踢人（会长可踢干部与成员；干部只能踢成员；被踢 24h 全服冷却） |
| `/guild promote / demote <成员>` | 升降职（会长专用；干部上限 5） |
| `/guild leader <成员>` + `confirm` | 转让会长（30 秒二次确认；转让后原会长为干部） |
| `/guild disband` + `confirm` | 解散公会（30 秒二次确认；资金池退还会长） |
| `/guild deposit <金额\|all>` | 向资金池存入/捐献（**全员可存、存入不可提取**） |
| `/guild setrate <officer\|member> <费率>` | 设置交易抽成（会长专用，0~0.05 步进 0.001） |
| `/gchat <消息>`（/gc） | 公会专属聊天频道 |

### 管理员命令（权限 `guilds.admin`，默认 OP）

| 命令 | 说明 |
|---|---|
| `/gadmin create <公会名> <标签> <会长玩家>` | 创建公会并指定会长（§3.2 纯人工创建） |
| `/gadmin dissolve <公会名>` | 强制解散（资金池退还会长） |
| `/gadmin transfer <公会名> <玩家>` | 强制转让会长 |
| `/gadmin info <公会名>` | 公会详情 |
| `/gadmin list` | 列出全部公会 |
| `/gadmin reload` | 重载配置 |
| `/gadmin backup` | 立即备份（checkpoint + 拷贝，§11.8） |
| `/gadmin grant <玩家> <金额>` | 发放余额（系统发放路径，走串行队列并审计；P3 任务/签到上线前的基础手段） |

## 核心机制（§11 技术约定）

- **串行队列 + 事务**：所有资金/物品写操作入 `BlockingQueue`，单工作线程在单条 SQLite 连接上以 BEGIN/COMMIT 包裹执行，任一环节失败整体回滚；审计日志与业务**同事务**写入；
- **并发压测**：8 线程 × 500 笔随机转账，总账恒等不变（JUnit，DoD 验证）；
- **资金池铁律**：唯一入口「存入/捐献」（不可提取），唯一出口「解散时退还现任会长」；
- **预警**：资金池 < 360 金币（3 天满配领地租金，可配置）→ 公会频道公告（每日至多 1 次）+ 在线会长/干部强提醒 + 离线者登录提醒；
- **精度**：最小单位 0.01 金币，内部 long 分存储；税费四舍五入到分用整数运算（§3.8 公式与单测对账）；
- **备份**：每日凌晨（可配）在写队列上独占执行 checkpoint（WAL 合并）→ 拷贝 → 保留 7 份；恢复演练见验收报告。

## 仓库结构

```
MCAgora/
├── docs/                                  # 设计文档 v1.4 + Phase0/Phase1 验收记录
├── plugin/                                # Phase 1 插件工程（Maven）
│   ├── src/main/java/com/mcagora/
│   │   ├── core/        # 主类装配、ConfigManager（§8 全数值）
│   │   ├── storage/     # SQLite + WAL + WriteQueue 串行队列 + Schema
│   │   ├── economy/     # Money 精度工具、金币物品、BalanceService
│   │   ├── guild/       # GuildService 全套 + TreasuryService 资金池
│   │   ├── command/     # /balance /guild /gchat
│   │   ├── gui/         # 公会面板（箱子 GUI）
│   │   ├── admin/       # /gadmin
│   │   ├── audit/       # 审计日志（同事务）
│   │   ├── backup/      # 备份管理（checkpoint+7 份）
│   │   ├── listener/    # 玩家进出服
│   │   ├── task/        # 每日 0 点预警巡检 + 备份时刻
│   │   └── web/         # Phase 4 预留（内嵌 HTTP，严禁旁路写）
│   ├── src/main/resources/                # plugin.yml + config.yml（§8 全部数值）
│   └── src/test/java/                     # Money 精度 + 并发压测
└── README.md
```

## Phase 路线（§12.2）

- [x] Phase 0：版本验证 spike（26.1.2/协议 775/JDK 25 全实证，回退未触发）
- [x] **Phase 1（本次）：公会 + 货币基座**
- [ ] Phase 2：领地（租赁/选址/拦截/自动续费/宽限释放）
- [ ] Phase 3：市场 + 任务（系统商店/拍卖行/税费公式/签到）
- [ ] Phase 4：特殊物品 + 网页控制台（内嵌 HTTP）
