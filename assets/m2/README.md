# 星针与双山门｜M2 美术源和资源包

[评审图集](atlas.png) · [横幅](horizon.png) · [26.1.2 资源包](mcagora-26.1.2.zip) · [完整回退映射](fallback.json) · [界面规格](../../docs/ui/README.md#art)

![阿戈拉镇黄昏，网页像素插画，非游戏实拍](horizon.png)

![24 枚图标，从左到右、从上到下对应回退映射中的顺序](atlas.png)

## 来源与规范

- 本工程 M2 原创，依[仓库 MIT 许可](../../LICENSE)使用和再分发，包内附同份声明。双山门构成 M 形，金色屋脊下是翡翠路标。横幅描绘余晖、湖桥与星针冒险大厅，沿用青铜斜顶、钟楼和菱形徽记；这是独立设计稿，不是结构精确投影。没有提取或拼接游戏纹理、第三方字形、Emoji 或录音。
- [绘制原语](pixels.py) → [图标、物品、状态、边框、纹章和图集](icons.py) / [镇景](horizon.py) → [导出与检查](build.py)。24×24 透明原图位于 `icons/`，资源包中用最近邻放大至 48×48；网页按整数倍显示优先，`image-rendering: pixelated`，插画原尺寸 480×160，焦点在横向 77%。边框是容器内装饰物品，不替换全局箱子皮肤。游戏用客户端原版字体及中文回退，不覆盖字体或注入私用区；网页用系统中文无衬线，金额等宽数字，文字不烘焙进图片。
- 背景 `#101820`、底板 `#1B2832`、次级 `#293A46`；黄铜 `#E9B85F` 与翡翠 `#53C9AA` 识别入口和当前行动，文字 `#F1E8D5` / `#AABAC4`。手册与交易用金、家园绿、公会蓝、委托暖橙、邮件青蓝、收藏紫；冒险红紫与管理冷灰仅预留。成功 `#89CF75`、错误 `#EF776F`、稀有 `#B79AF3`，状态必须有文字：勾框表示已选、锁附受限原因、沙漏附等待说明、叉号附错误与可执行下一步。游戏中原版颜色取近似值，不能依赖色相、附魔闪光或音效传达唯一信息。

## 导出及验证

仓库根执行，Python 3.13 标准库、离线可运行。图形按整数坐标绘制，随机细节用固定种子，ZIP 固定日期、顺序和权限；校验按字节比较，复刻环境宜用相同 Python 和 zlib。只写当前目录的图集、横幅、24 张图标和 ZIP。改素材后还须重新构建引用它们的网页。

```sh
python3 assets/m2/build.py
python3 assets/m2/build.py --check
# 可选：传入自己已有、未修改的 26.1.2 客户端 JAR，只读元数据，不运行它。
python3 assets/m2/build.py --check --client-jar "$CLIENT_JAR"
```

本轮另从官方[版本表](https://piston-meta.mojang.com/mc/game/version_manifest_v2.json)定位 [26.1.2 清单](https://piston-meta.mojang.com/v1/packages/895e3cb889ec35a202e0ff6aa20e909154895a35/26.1.2.json)，核验客户端 SHA-1 `4e618f09a0c649dde3fdf829df443ce0b8831e65`，核对其 `version.json` 的 `resource_major/minor` 为 **84.0**（不是数据包的 101.1）、物品图集目录 `item/` 和 `minecraft:item/generated` 父模型。客户端构件未入仓。包根 `pack.mcmeta` 的 `min_format` 与 `max_format` 均为 `[84,0]`。校验追踪 `mcagora:<名称>` → `assets/mcagora/items/` → `models/item/` → `textures/item/`，并与 [Showcase.Icon](../../src/main/java/dev/mcagora/preview/Showcase.java) 对照原版材质。仅有 `mcagora` 命名空间，无全局材质覆写。

## 隔离服下发与退回

1. [预览适配器](../../src/main/java/dev/mcagora/preview/PreviewMenus.java) 仅用于独立 `development` / `test` 环境。默认推荐；未获授权托管包时 URL 与 SHA-1 都留空，直接展示原版图标。可在本地客户端资源包列表检查包封面与兼容标记；手动安装不等于服务端已获得本次下发的加载成功回执。
2. **另获托管授权后**，用服主自有且测试玩家可达的 HTTPS 域名直链到 ZIP，不能是回环、网页首页、带鉴权或查询参数的链接。不得复用本机路径。核对从客户端网络下载的字节和导出器打印的 SHA-1，填入隔离配置 `preview-pack.url` 与 `preview-pack.sha1`，`preview-pack.mode` 选 `recommended`。静态[地址校验](../../src/main/java/dev/mcagora/preview/PackOffer.java)不代表 DNS、证书、下载状态或内容已通过实测。`required` 仅供服主明确选择并提前告知，拒绝可能断开。`off` 停发；改后重启隔离服并重新登录。
3. 仅在收到对应包成功加载事件后附加 `item_model`；拒绝、失败或不发包时保持原版材质、中文名称、说明、动作及费用。用手册、商店和选地逐页对照：拒包不应出现缺图占位，已选、未选、禁领、差额、等待及返回仍可辨认。上述文件与校验不代表已做真人客户端加载、缩放、音效或外网直链复验。
