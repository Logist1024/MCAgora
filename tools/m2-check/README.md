# 复跑 M2 基本验收

只使用本机回环、空的测试目录和临时身份。**不要对已有服运行，不要转发端口**。请先阅读 [M1 隔离说明](../m1-live/README.md) 与 [M2 交接](../../docs/development/handoff/M2.md)。本工具不会安装任何服务器插件探针；临时权限组只在新测试目录生效。不要上传整个运行目录或分享日志、用户数据、会话及证书。

## 不进服

按照 [M2 构建顺序](../../docs/development/handoff/M2.md#checks)先完成前端构建、根打包和离线页导出。`npm --prefix web test` 需要给 `CHROMIUM_PATH` 指定系统可执行文件，并能加载中文字体。测试使用 1366 桌面与 320、360、375、390、412、430 宽触控视口，检查长标题、底栏、抽屉、键盘回焦、五种状态和离线地图。随后执行：

```sh
python3 -B tools/m2-check/pack/check.py
FONT_CACHE=$(mktemp -d "$HOME/mcagora-font.XXXXXXXX")
python3 -B tools/m2-check/layout/check.py --cache "$FONT_CACHE" --download
python3 -B tools/m2-check/layout/check.py --cache "$FONT_CACHE"
node tools/m2-town/build.mjs --check
```

详见[字形度量](../../docs/development/m2/layout.md)与[下载和解码](../../docs/development/m2/pack.md)。只在 `--download` 时取得原版归档和指定字形数据，保存在仓库外。临时 HTTPS 服务只在测试上下文内存在，使用独立 CA，**不是**面向玩家的真实下载地址。

## 真服自动化

环境：JDK 25、Python 3.11+、OpenSSL 3、Node 24、Linux x86-64 与 [M1 依赖](../m1-live/README.md)。从根目录执行。`SERVER` 指向以官方 BuildTools `--rev 26.1.2` 构建的服务端，强校验 SHA-256。外层测试目录权限保持 0700；构建时仅在该目录内的 BuildTools 子进程设 `umask 022`，否则内嵌 API ZIP 权限可能导致摘要不符。不要改脚本放宽校验。**只有在本人已接受 [Minecraft EULA](https://www.minecraft.net/eula)，且明确同意在新建的隔离目录内写入 `eula=true` 时，才可运行最后一条命令。**

```sh
set -eu
umask 077
LAB=$(mktemp -d "$HOME/mcagora-m2.XXXXXXXX")
mkdir "$LAB/client" "$LAB/tmp"
export TMPDIR="$LAB/tmp"
npm install --prefix "$LAB/client" --ignore-scripts --no-audit --no-fund \
  minecraft-protocol@1.68.0 minecraft-data@3.120.0 prismarine-nbt@2.10.0 \
  playwright-core@1.66.1 @sparticuz/chromium@158.0.1
export NODE_PATH="$LAB/client/node_modules"
python3 -B tools/m2-check/live.py --server "$SERVER" --output "$LAB/run" --eula-accepted
```

[调度器](live.py)复用 [M1 Lab](../m1-live/lab.py) 的空目录、`test` 环境、回环绑定、版本/库校验与退出检查；[协议驱动](live.cjs)复用 [M1 客户端](../m1-live/client.cjs) 的本地连接、网页登录和浏览器隔离。浏览器只允许内嵌站的同源请求。成功场景实际下载 ZIP 并比对后，由协议驱动报告加载成功；拒绝和失败是主动发送的客户端状态，不是图形客户端实测。第二次启动移除下发地址，第三次再撤掉隔离权限。运行后会在私有目录留下测试存档、日志、结果和网页截图。**必须同时检查进程退出 0、`results.json` 最后一项 `complete`、三次停服及数据库和 NBT 断言**；失败复跑用新目录。只保留复核后的脱敏证据，不将临时玩家、游戏服务端或下载的原版素材入仓。
