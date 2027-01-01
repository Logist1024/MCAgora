# M0 验证记录｜0.6.1 → 0.7.0-SNAPSHOT

2027-01-01（香港时间，构建日志 UTC 2026-12-31）。[交接](handoff/M0.md) · [命令与工程入口](../../README.md) · [验证分层](../operations/README.md#acceptance)。以下是本轮独立结果，不引用旧 175 项作成绩。

## 工作树与工具

- Linux x86-64，根 `main`，HEAD `6e24bc8f38996f549d52c8143d130ed77fd21789`。起始没有已跟踪改动，已有未跟踪 `.memory/`、`McAgora-M0-M8.zip` 和 `开发提示词/`，保持原样。无额外 AGENTS 指引、无前序 STATUS/交接。先保存 201 个工作树文件的 SHA-256 清单（排除 `.git`），再对照 Git。没有新建仓库、切分支或提交。
- `command -v` 初查没有 java、javac、mvn、git（首次 `git status` 返回 127），缺默认 JDK 目录和用户 Maven 库。随后在仓库外找到工具，临时设置 `JAVA_HOME`/`PATH`，实跑 `java -version`、`javac -version`、`mvn -v`、`git --version`：Oracle JDK/Javac **25.0.5.1**，Maven **3.9.11**，Git **2.47.3**。`node -v` **v24.24.0**，`npm -v` **11.21.3**。未修改机器全局配置。
- 复制已有依赖到独立临时 Maven 本地库后离线执行；不是空缓存解析证明。Spigot API `26.1.2-R0.1-SNAPSHOT` 对应缓存 `26.1.2-R0.1-20260616.152059-13`，Gson 2.13.2 均 provided，SQLite JDBC 3.55.0.0 原包名 shade，JUnit Jupiter 5.13.4 test；compiler 3.14.0、Surefire 3.5.4、Shade 3.6.2。快照可能变化；干净机先核对 JDK 25，去掉 `-o` 和本地库参数，按[根 POM](../../pom.xml)联网解析，记录实际快照，离线缺件不能当测试失败或通过。
- `command -v` 未发现 chromium、chromium-browser、google-chrome、firefox；项目和用户目录未找到可用 Spigot 服务端 JAR、`server.properties` 或既有测试服入口。旧文档所指外部 Windows 环境非本轮环境。仅 Spigot API 不能起服。无客户端、测试玩家或授权的可恢复服务器副本。

## 实际命令与结果

在仓库根运行，下面用 `$M0_REPO` 表示本轮独立缓存副本路径（显式传给 Maven），不要求复用本机临时目录。旧版开始时没有 `target/`。每次保存一份 Surefire XML 到仓库外，避免后次覆盖；旧包核查后亦留在临时目录用于差异对照。第二组前只改版本元数据、页脚和注释，归档文档不参与构建。

```sh
# 0.6.1
mvn -B -ntp -o -Dmaven.repo.local="$M0_REPO" test
mvn -B -ntp -o -Dmaven.repo.local="$M0_REPO" package
# 0.7.0-SNAPSHOT
mvn -B -ntp -o -Dmaven.repo.local="$M0_REPO" clean test
mvn -B -ntp -o -Dmaven.repo.local="$M0_REPO" package
# 两个版本均运行
node --check src/main/resources/web/app.js
node --check tools/web-preview/mock-server.mjs
node --check tools/web-preview/real-ui-shot.mjs
```

| 版本 | 阶段 | XML 套件 | 用例 | 失败 / 错误 / 跳过 | 结果 |
|---|---|---:|---:|---|---|
| 0.6.1 | test | 39 | 175 | 0 / 0 / 0 | BUILD SUCCESS |
| 0.6.1 | package | 39 | 175 | 0 / 0 / 0 | BUILD SUCCESS |
| 0.7.0-SNAPSHOT | clean test | 39 | 175 | 0 / 0 / 0 | BUILD SUCCESS |
| 0.7.0-SNAPSHOT | package | 39 | 175 | 0 / 0 / 0 | BUILD SUCCESS |

Python `xml.etree.ElementTree` 分别汇总 `target/surefire-reports/TEST-*.xml` 的 tests/failures/errors/skipped，排序比较每个 testcase 的 classname、name，四次一致，**不是 700 个不同用例**。旧版首次与开发版 clean 均编译 81 个生产源、42 个测试源，复制 9 个资源。两个版本三个 Node 语法检查均返回 0。无 Vue 工程、类型检查或前端生产构建，M2 再引入。构建输出和 `dependency-reduced-pom.xml` 属本地忽略产物。

**警告未消失**：Maven 所带 Guice 使用 `sun.misc.Unsafe`；编译器指向 `Messages.java` 等弃用 API；测试 JVM 加载 SQLite JNI 提示 `--enable-native-access=ALL-UNNAMED`；Shade 合并时双方有同名 `META-INF/MANIFEST.MF`，仅保留一份。两版均有这些提示，无新增测试失败。本轮未调依赖或压制告警。

## 产物比对

| 本地 shaded 包 | 字节 | 本次 SHA-256（非跨机器固定值） |
|---|---:|---|
| `McAgora-0.6.1.jar` | 12,869,971 | `fbdc9a4d980390e17ae6ef8e2301939a56afd759fce83cd483e93f6b92e894c7` |
| `McAgora-0.7.0-SNAPSHOT.jar` | 12,869,993 | `9f22fdb3878d8bf984651d00457cc24379544cf5e505481bf4f7e104dc5fa1e8` |

用 `sha256sum` 和 Python `zipfile` 核完整性、集合及解压后字节。两包均 392 条目，无增删，153 个 `dev/mcagora/` class 完全一致。仅五项不同：插件描述、`web/app.js` 版本与注释、`web/app.css` 注释、内嵌主工程 `pom.xml` 与 `pom.properties`。两版各自 9 份资源与当时源文件逐字节相同，含入口、`org/sqlite/JDBC.class`，未合入 Bukkit、Gson、旧 `com.mcagora` 或预览工具。最终只用 `target/McAgora-0.7.0-SNAPSHOT.jar` 作本地核对，未发布。

## 证据边界与复跑

| 层次 | 本轮结论 | 下一次需要操作的对象 |
|---|---|---|
| JVM 单测、临时库、契约扫描 | 上表通过；[测试边界](../architecture/README.md#target) | 领邮审计异常等五项未进入原测试，先按[复现卡](handoff/M0.md#first)补失败回归 |
| HTTP、浏览器 | HTTP 测试用 TestApi；浏览器未测，无可用浏览器/真服 | 以后先标模拟或真服，再比双端、角色、在线状态和真实账物 |
| 真服启动 | 未测，无隔离 Spigot 服 | [干净服步骤](../operations/README.md#install)，核加载版本与对账，另验初始化失败 |
| 真人客户端 | 未测，无客户端 | 非 OP 进服，操作背包、领地与传送；记录界面和实际结果 |
| 多人 | 未测，无玩家组 | 两人争买和边界权限，不能用线程并发替代 |
| 性能 | 未测，无代表环境 | 记录人数、硬件、地图与队列耗时，不推断公共服容量 |
| 整服恢复 | 未测，无授权副本 | [另目录恢复与核账](../operations/README.md#recovery)，不覆盖原服 |
| 新人试走 | 未测，M4 旅程尚未实现 | [盲测记录法](../operations/README.md#acceptance)，不先教命令 |

从根执行 `python3 tools/check-docs.py --jar` 复核追踪表、相对链接与当前包；省略 `--jar` 可单独校验文档。本轮校验：124 行逐项对应，根 README、docs 和开发提示词共 43 份文档，474 处本地链接通过；`git diff --check` 通过。三份迁存计划与起始哈希一致，用户原有材料、历史工程、主线 Java 和测试未改。历史 0.6.x 人工记录不补本表任何空项。未授权发布或部署。
