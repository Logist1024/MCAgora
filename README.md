# McAgora · 0.7.0-SNAPSHOT

面向朋友服的 Spigot 26.1.2 单插件，目标是让不入会、不会命令的玩家也能独立赚钱和安家。**这是 0.x 开发快照，不是正式包。** M1 引入单钱包、交易与投递凭证，沿用已有公会租地、交易、日常与内嵌网页；尚无新版阿戈拉镇或个人家园。

- 看样板：下载 [M2 六类离线评审页](docs/ui/index.html) 后直接用浏览器打开，不用登录或开服。另见[逐项对照与复现](docs/development/handoff/M2.md)和[原创资源包](assets/m2/README.md)。
- 接手：[唯一阶段进度](docs/development/STATUS.md) → [M2 交接](docs/development/handoff/M2.md) · [M1 交接与恢复](docs/development/handoff/M1.md) → [分批清单](docs/development/README.md)。
- 做设计：[进服到安家](docs/design/README.md) · [跨系统规则](docs/design/systems.md) · [六类样板要求](docs/ui/README.md#samples) · [Q1～Q124 追踪表](docs/design/TRACE.md)。
- 查现状：[模块和调用链](docs/architecture/README.md) · [M1 真服验收](docs/development/M1-LIVE.md) · [配置、恢复与上线条件](docs/operations/README.md) · [全部文档](docs/README.md)。

## 本地构建

从根目录执行，使用 JDK 25、Maven 3.9.x。首次构建需可解析 Spigot 快照与 Maven 依赖；已有完整缓存可加 `-o`。网页静态资源已随源码保留，运行不需 Node。若改动 [Vue 首页](web/src/App.vue)或素材，先在 `web/` 执行 `npm ci && npm run check && npm run build`。旧[模拟工具](tools/web-preview/README.md)不是测试服，也不用于 M2。

```sh
java -version
mvn -v
mvn -B -ntp test
mvn -B -ntp package
jar tf target/McAgora-0.7.0-SNAPSHOT.jar
```

检查 `target/McAgora-0.7.0-SNAPSHOT.jar`，不要用 `original-` 前缀的未合并包。SQLite JDBC 原包名内嵌，Spigot API 与 Gson 由运行环境提供。仅在独立新服、新世界用 `-Dmcagora.profile=test` 联调。schema v5 会改库，不要接入真实资产。`/balance history` 查收支，`/shop sell hand 1` 只卖主手一件，`/mail receipt` 查投递结果；待核对不重发。

## 找对工程

| 要找什么 | 入口 |
|---|---|
| 唯一主线 | [根 POM](pom.xml) · [启动装配](src/main/java/dev/mcagora/McAgoraPlugin.java) · [默认资源](src/main/resources/) · [根测试](src/test/java/dev/mcagora/) |
| 当前命令 | [插件描述](src/main/resources/plugin.yml)：`/balance`、`/guild`、`/land`、`/shop`、`/market`、`/mail`、`/checkin`、`/tasks`、`/web`；管理 `/gadmin` 需 `guilds.admin`。仅隔离环境有权者可用 `/m2menu`；`/menu`、`/mcagora` 是目标，不是现有命令。 |
| 新目标与执行约定 | [设计基线](开发提示词/BASELINE.md) · [工作流](开发提示词/WORKFLOW.md) · [阶段任务书](开发提示词/README.md)；阶段号不等于版本号，不自动进入下一阶段。 |
| 旧工程与旧验收 | [历史索引](docs/history/README.md)。`plugin/`、`spike/` 不参与根构建，不在其中开发。历史 README 的部署及升级指令不适用于本快照。 |
