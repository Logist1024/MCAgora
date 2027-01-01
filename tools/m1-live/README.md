# M1 本机隔离 Spigot 验收

这是开发工具，不进根插件 JAR。只在独立、可信、单用户测试机使用。需要 JDK 25（含 `javac`、`jar`）、Maven 3.9.x、Git、Python 3.11+、Node 24、Linux x86-64 及可运行无头 Chromium 的动态库、中文字体。**不是**生产服管理程序，不指定任何既有世界/玩家/数据库。仅允许使用者已阅读并接受 [Minecraft EULA](https://www.minecraft.net/eula) 后传入 `--eula-accepted`。脚本会在新建的测试服目录写入其 EULA 选项，不改其他服务器。

## 复跑

从仓库根开始。下例用独立工作目录，不依赖本机上次留下的缓存。外部依赖仅工具需要；脚本不捆绑、分发游戏或服务端。可以自行准备已核对的 BuildTools 产物，跳过构建服务端部分。若 Spigot 官方修订变化，先核对[版本索引](https://hub.spigotmc.org/versions/26.1.2.json)与代码中精确版本断言，不能把别的构建悄悄算在本次证据中。

```bash
set -eu
umask 077
mvn -B -ntp clean test
mvn -B -ntp package
LAB=$(mktemp -d "$HOME/mcagora-accept.XXXXXXXX")
mkdir "$LAB/build" "$LAB/client" "$LAB/tmp"
export TMPDIR="$LAB/tmp"
(
  cd "$LAB/build"
  curl -fsSL https://hub.spigotmc.org/jenkins/job/BuildTools/lastSuccessfulBuild/artifact/target/BuildTools.jar -o BuildTools.jar
  java -jar BuildTools.jar --rev 26.1.2 --nogui
  echo '95f871fd6d055ba10b5a058768ddad43b0be0286480c8eba435c835c95d5f19c  spigot-26.1.2.jar' | sha256sum -c -
)
npm install --prefix "$LAB/client" --ignore-scripts --no-audit --no-fund \
  minecraft-protocol@1.68.0 minecraft-data@3.120.0 prismarine-nbt@2.10.0 \
  playwright-core@1.66.1 @sparticuz/chromium@158.0.1
export NODE_PATH="$LAB/client/node_modules"
# 仅在本人已接受协议、且确认为本机独立测试目录后运行：
for suite in smoke failures player assets delivery recovery rollback interrupted-sale; do
  python3 tools/m1-live/lab.py --server "$LAB/build/spigot-26.1.2.jar" \
    --output "$LAB/$suite" --case "$suite" --eula-accepted
done
```

精简 Debian 上如缺 `libnspr4.so`、`libnss3.so`、`libnssutil3.so`，可在 `client` 子目录执行 `apt-get download libnspr4 libnss3 fonts-wqy-zenhei`，分别 `dpkg-deb -x` 到同一 `runtime` 目录，只为本轮进程设置 `LD_LIBRARY_PATH` 指向其中 `usr/lib/x86_64-linux-gnu`，`FONTCONFIG_FILE` 指向仅含此测试字体目录及临时缓存路径的 Fontconfig XML。未提供字体配置时浏览器可能空白或提前退出。Playwright 的无头二进制只加载自建站，页面请求限制为本机同源，不浏览外网，不要在同一进程中打开其他内容。不要启用 HTTP/浏览器细节跟踪或上传用户数据目录。

## 范围与安全边界

- [lab.py](lab.py) 要求不存在的仓库外输出目录；仅对自己创建的子进程发控制台指令、`stop` 或受控中断。游戏、网页仅绑定 `127.0.0.1` 动态端口，禁 RCON、Query、管理服务。临时离线模式仅限这台隔离测试机，不转发端口。不要把测试配置、离线身份或数据复制去真实服。测试世界为新建平坦世界；`-Dmcagora.profile=test` 只隔离插件文件，不替代独立服目录。
- `smoke`、`failures`、`player`、`assets` 的服务端只装 McAgora；`failures` 预置迁移冲突、占用回环端口，修复后重启。`assets` 只在临时配置提高签到金额、设置最后一件及确定性击杀收益，控制台放入指定物品并创建公会，普通测试玩家不授 OP。
- [client.cjs](client.cjs) 是协议 775 的自动化玩家，通过正常游戏命令、槽位和窗口点击包与真实服务端交互；每个测试玩家在自己的临时 Chromium 上下文登录，使用自己的游戏内网页入口，凭据不打印。`player` 直接点击桌面购买、触控模拟出售；其他场景也会在该页面调用实际 API，非静态 mock 或人工游玩。
- `delivery`、`recovery`、`rollback`、`interrupted-sale` 额外编译[独立探针](M1Probe.java)，只接受本地控制台、test 环境、回环和专用标志文件。用于控制队列顺序、撤销权限、调用内部钱包与核对接口、注入离线检查时间；**不替代**数据库、物品、交易服务或背包。临时 SQLite 触发器在业务写入点故意失败。恢复场景 `save-all flush` 后只中断本次拉起的 JVM，重启时先核真实数量及记录，再执行限定场景的核销。禁止在其他服安装探针。
- 每组检查点随通过写入 `results.json`，**必须同时核对进程退出码及最后一个检查点**，不能将中途留下的文件当作成功。失败时检查输出目录下本组日志；本地报告不含明文凭据，但原始服务端目录包含运行数据，不应共享。正常退出逐一核游戏和 HTTP 端口、SQLite 完整性及外键；清理前核实没有相关进程，保留脱敏摘要，只清理本次新建的独立目录。重试用新的输出路径。

[本次实测与边界](../../docs/development/M1-LIVE.md) · [阶段交接](../../docs/development/handoff/M1.md)
