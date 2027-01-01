# ①～③ 中文和 GUI 缩放 · 独立字形核验

**结论：M2 样板的字形覆盖和几何预算通过。** 这是静态字形数据加真实 Java 菜单状态，不是图形客户端实拍，也不证明真人可读性。[汇总结果](layout.json) · [游戏格位与真人清单](../../ui/game.md)

2027-01-01，JDK 25、Python 3.13，使用 [Showcase](../../../src/main/java/dev/mcagora/preview/Showcase.java) 的未入会/干部、两档余额、手册引导、申请、邮箱、追踪、商店两商品各 1～64 件、差额、等待、回执及多选到 32 块的地图。采样 764 帧（含重复状态），按页面、格位、文案去重后 1,037 条提示；8 页各含图标/原版标题，1,108 个不同字符串。共 306 个不同字符，**未发现缺字**。两种外观共用正文，测量不含客户端自行追加的高级物品信息。

- 最宽标题「样板 · 干部收件箱 · 图标」约 101 GUI 单位，标题可用宽度按 160 计。最宽物品提示行「第 26–36 块：7 × 1200」约 110，最长提示含名称 9 行。正规简中字体配置按空格、默认位图、非日文字形 Unihex 顺序测量；位图按右侧最末有墨像素和缩放估算，Unihex 按字库尺寸覆盖或实际墨迹宽度向上取半宽，均加字距。非等宽字体不能只数汉字。
- 以原版 6 行箱子 176×222、缩放后最低 320×240 为预算。1280×720 的 2/3 倍、1920×1080 的 2/3/4 倍共五档均容纳；取指针左右较宽侧，扣掉最宽行和 24 单位偏移/阴影/留白，最少尚余 79。垂直空间最紧是 720p 3 倍，箱子外只余 18，**优先试 720p 2 倍**。未验证自动缩放实际选档、客户端提示避让、强制统一字体、第三方字库或玩家观感。

## 复现

根目录先 `mvn -B -ntp compile`，再用 [核验器](../../../tools/m2-check/layout/check.py) 和 [状态导出器](../../../tools/m2-check/layout/Layout.java)。测试不会连接游戏服、启动客户端或写玩家数据。资产仅缓存在仓库外指定路径，不得作为插件资源提交。已分别从空缓存下载和断网可用的本地缓存复跑，JSON 相同。

```sh
FONT_CACHE=$(mktemp -d "$HOME/mcagora-font.XXXXXXXX")
python3 tools/m2-check/layout/check.py --cache "$FONT_CACHE" --download
python3 tools/m2-check/layout/check.py --cache "$FONT_CACHE"
```

固定 [26.1.2 官方清单](https://piston-meta.mojang.com/v1/packages/895e3cb889ec35a202e0ff6aa20e909154895a35/26.1.2.json)及[资源索引 30](https://piston-meta.mojang.com/v1/packages/7c9bc21cef31bd38eff99957e18e957fb491f38e/30.json)的 SHA-1。仅使用对应客户端归档中的默认字体描述与位图、资源索引指定的 `include/unifont.json` 和 `unifont.zip`（17.0.01）；不导出原版字形或纹理。
