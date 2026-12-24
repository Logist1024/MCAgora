# Phase 0 版本验证 spike 记录

| 项目 | 内容 |
|---|---|
| 验证日期 | **2026-12-13**（原始 Phase 0 spike，Linux/aarch64 环境） |
| 主线基线复核 | **2026-12-17**（Windows/JDK 25 重建 `dev.mcagora` 基线；设计文档/README 中的“2026-12-17”指这次复核，见 `Phase1验收自检表.md` §3） |
| 后续补验 | 2026-12-19/20 真实 Minecraft 26.1.2 客户端已成功进服并完成人工实测（见 `人工进服实测记录.md`） |
| 执行环境 | Huawei Cloud EulerOS 3.0 / aarch64 / Linux 6.6 |
| 结论 | **四步全部通过，无需回退（§11.1 回退策略未触发）** |
| 关联文档 | 《Minecraft服务器插件设计文档_v1.4.md》§9 / §11.1 / §12.1 |

---

> **阅读提示**：本文记录的是 **2026-12-13 的原始 Phase 0 spike**（Linux 云端沙箱，`/workspace/...` 路径为当时环境）。2026-12-17 主线在测试服重建基线时再次做了构建/加载/SQLite 冒烟（证据见 Phase 1 验收自检表 §3），因此两份文档的日期差不是笔误；后续真实客户端进服已于 2026-12-19/20 完成。本文保留原始证据，不随当前版本改写。

## 一、验证结论总表（文档声称 vs 实测）

| 项 | 设计文档 v1.4 声称（v1.3 遗留待实证） | 实测结果 | 判定 |
|---|---|---|---|
| 目标 MC 版本 | Minecraft: Java Edition 26.1.2 | Mojang 官方 `version_manifest_v2.json` 含 `26.1.2`（release 类型） | ✅ 一致 |
| 发布日期 | 2026-04-09 | `releaseTime: 2026-04-09T10:12:23+00:00` | ✅ 一致 |
| 协议号 | 775 | **status ping 实测 775**（`version.protocol`） | ✅ 一致 |
| 数据版本 | 4790 | **世界 `level.dat` NBT 实测 DataVersion=4790** | ✅ 一致 |
| Java 要求 | 25（`--release 25`） | Mojang `javaVersion.majorVersion=25`；实测编译/运行均通过 | ✅ 一致 |
| Spigot 构建 | BuildTools 可构建 | 构建成功（2 分 27 秒） | ✅ |

---

## 二、四步执行记录（§12.1）

### 步骤 1：BuildTools 构建目标版本 26.1.2

- 工具链：JDK Temurin 25.0.5.1+2（aarch64，清华 TUNA Adoptium 镜像）；BuildTools.jar（GitHub Releases 经镜像代理获取）；Maven 3.9.6（华为云镜像，手动放置到 BuildTools 期望位置）。
- 关键网络适配（环境无法直连 GitHub，均以镜像/代理解决，不影响构建结果真实性）：
  1. `hub.spigotmc.org` 的 BuildTools artifact 已 301 重定向至 GitHub Releases，改经代理下载（sha256：`6b3bf3238be93f5fbb34312cf3451e749247689aa1936d705c4531b5533e5a5f`）；
  2. `archive.apache.org` 下载 Maven 仅 ~17KB/s，改用华为云 Apache 镜像（~348KB/s）；
  3. 本机 `~/.m2/settings.xml` 的华为云 Maven 镜像 `mirrorOf:*` 拦截了 Mojang 官方库，已改为 `*,!minecraft-libraries` 放行 `libraries.minecraft.net`。
- 版本映射（BuildTools 解析）：Jenkins build **4632**，`BuildData=1766f29a… / Bukkit=b5342f1a… / CraftBukkit=690a4023… / Spigot=566f9723…`，`toolsVersion=197`，`javaVersions=[69,70]`（class 69 = Java 25）。
- 构建结果：`Reactor Summary: Spigot-API 26.1.2-R0.1-SNAPSHOT SUCCESS；Spigot-Parent SUCCESS；Spigot 26.1.2-R0.1-SNAPSHOT SUCCESS`，产出 `spigot-26.1.2.jar`（86,208,938 字节）。

### 步骤 2：最小插件工程编译与加载（`--release 25`）

- 工程：`/workspace/spike-plugin`（Maven，`spigot-api 26.1.2-R0.1-SNAPSHOT` scope=provided，`org.xerial:sqlite-jdbc` shade 进 jar，`maven-compiler-plugin <release>25</release>`）。
- 编译：`mvn clean package` 成功；产物 class 文件 `major version: 69`（即 Java 25）。
- 加载：服务器日志无任何 ERROR/SEVERE/Exception：
  ```
  [MCAgoraSpike] Loading MCAgoraSpike v0.1.0
  [MCAgoraSpike] Enabling MCAgoraSpike v0.1.0
  [MCAgoraSpike] [SMOKE] 插件加载成功 onEnable 正常执行
  [MCAgoraSpike] [SMOKE] 服务器版本: 4632-Spigot-566f972-690a402 (MC: 26.1.2)
  [MCAgoraSpike] [SMOKE] 服务端实现 API: 26.1.2-R0.1-SNAPSHOT
  [MCAgoraSpike] [SMOKE] java.class.version=69.0 java.vm.version=25.0.5.1+2-LTS
  ```
- `plugin.yml`（含 `api-version: '26.1.2'`）解析无警告。

### 步骤 3：客户端进服验证（替代证据 + 局限声明）

**验证局限（重要）**：本环境为无显示的云端沙箱，**没有真实原版客户端**，无法执行"人肉进服点开界面"的端到端验收。按 §12.1 预案改用「服务端启动日志 + 协议握手日志」佐证，并在协议层完成了与真实客户端等价的登录流程模拟：

1. 服务端启动日志（两次冷启动均正常）：
   ```
   [Server thread/INFO]: Starting minecraft server version 26.1.2
   [Server thread/INFO]: This server is running Spigot version 4632-Spigot-566f972-690a402 (MC: 26.1.2) (Implementing API version 26.1.2-R0.1-SNAPSHOT)
   [Server thread/INFO]: Done (17.276s)! For help, type "help"
   ```
2. 协议 status ping（握手→status→JSON 响应）：
   ```
   version.name: Spigot 26.1.2
   version.protocol (实测): 775
   players.max: 20
   motd: MCAgora Phase0 Spike
   ```
3. **完整 login 流程模拟**（临时 `online-mode=false`，与真实客户端同构的包序列）：
   - 握手（协议 775，next state=login）→ Login Start（26.1.2 新格式 `String name + UUID profileId`，字段格式经反编译源码 `ServerboundHelloPacket.java` 核实）→ **Set Compression(threshold=256)** → **Login Success(0x02)，客户端进入 PLAY 状态**；
   - 服务器日志佐证：`UUID of player SpikeProbe is 33e4ea75-7cc0-303a-a97b-55c20e5eae48`、`SpikeProbe (/127.0.0.1:55170) lost connection: Disconnected`。
   - 排错过程说明：初次模拟失败系探测脚本自身握手包长度字段少计 1 字节（packet id）所致，修正后通过；期间"静默连接保持 12s+"的对照实验证明服务端网络层完全正常，与服务器无关。
4. 结论：26.1.2 的握手/登录/PLAY 状态机与协议 775 客户端兼容性在协议层得到实证；**"真实 GUI 客户端进服"留待 Phase 1 交付验收时由持有客户端的操作者复核一次**（后续已于 2026-12-19/20 由真实 26.1.2 客户端补验，见 `人工进服实测记录.md`）。

### 步骤 4：插件内 SQLite + WAL 冒烟

插件 `onEnable` 自动执行（也可 `/spikeinfo` 重触发），全部结果写入服务器日志：

```
[SMOKE] ===== SQLite 冒烟测试开始 =====
[SMOKE] 1/6 驱动加载 OK: 3.51
[SMOKE] 2/6 WAL 开启 OK: journal_mode=wal
[SMOKE] 3/6 建表 OK: spike_smoke(name, balance_cents)
[SMOKE] 4/6 写入 OK: 2 行事务提交
[SMOKE] 5/6 读取 OK: alice=10000分, bob=12345分 (以分存储, 精度0.01)
[SMOKE] 6/6 事务回滚 OK: INSERT 后 ROLLBACK, 数据未落库 (rows_of_rolled_back=0)
[SMOKE] ===== SQLite 冒烟测试全部通过 (WAL/建表/读写/回滚) =====
```

覆盖 §12.1 步骤 4 要求的「建表 / 读写 / 事务回滚」各一次，且验证了 WAL 生效与「以分（long）存储」的 Phase 1 精度基线。`sqlite-jdbc` 在 aarch64 上原生库加载正常。

---

## 三、验证产物索引

| 产物 | 路径 |
|---|---|
| Spigot 服务端 | `/workspace/buildtools/spigot-26.1.2.jar`（已复制到 `/workspace/server/spigot-26.1.2.jar`） |
| spike 插件源码 | `/workspace/spike-plugin/`（pom.xml + SpikePlugin.java + plugin.yml） |
| spike 插件产物 | `/workspace/spike-plugin/target/MCAgoraSpike.jar` |
| 验证用服务端目录 | `/workspace/server/`（eula=true、生成世界、插件数据库 `plugins/MCAgoraSpike/spike.db`） |
| JDK 25 | `/workspace/tools/jdk-25.0.5.1+2/` |

> 上述 spike 产物为一次性验证用途；Phase 1 随后在正式工程目录中重建了完整插件（历史 `plugin/` 独立实现；当前主线为根目录 `src/` 的 `dev.mcagora`，见 README 与进度总览）。

## 四、结论

**Phase 0 通过**：目标组合「Minecraft 26.1.2 + Spigot（BuildTools 构建 4632-Spigot-566f972-690a402）+ JDK 25（`--release 25`）」全部实证成立，协议号 775 / 数据版本 4790 与设计文档 v1.3 声称一致。§11.1 的 1.21.x + JDK 21 回退策略**未触发**。设计文档 §9「待实证」项已回填为已核实，§12.3 检查清单对应项已勾选。
