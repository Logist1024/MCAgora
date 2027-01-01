# Q1～Q124｜规格与验收追踪

[原始决定](../../开发提示词/BASELINE.md) · [阶段分批](../development/README.md#plan) · [唯一阶段状态](../development/STATUS.md) · [M0 证据](../development/BASELINE.md)

每行的方向均已确认。**定**＝规则方向；**试**＝含可调数值、示例或观察目标；**议**＝仍有细节未决，见对应规格，不能擅自清理或转权。主责在前，协作或复验在后。验收列写预期而非实测。**待做**＝新版未交付；**旧**＝有[根主线实现或差异](../architecture/README.md#flows)，不是新版验收；**后置**＝只保留边界；**已核**只代表所列证据范围。后续把状态换成具体阶段证据链接，未测不写通过。

| 编号 | 性质 | 规格位置 | 主责/协作 | 可观察验收 | 当前状态或证据 |
|---|---|---|---|---|---|
| Q1 | 定 | [服务对象](README.md#principles) | M8/M5 | 朋友服与公共服分别列可用性和阻断点 | 待做 |
| Q2 | 定 | [轻生存](README.md#principles) | M6/M4 | 完成原版生存循环又能接城镇目标 | 待做 |
| Q3 | 定 | [散人](README.md#journey) | M4 | 无会单人有收入、保护和回家点 | 旧：租地依赖公会 |
| Q4 | 定 | [游戏主入口](../ui/README.md#game) | M4/M7 | 关闭网页仍可走完首日 | 旧：分散命令 |
| Q5 | 定 | [客户端](../ui/README.md#art) | M2/M3 | 原版客户端有包和拒包均可操作 | [M2 真服四路径](../development/m2/live.json)，非图形客户端 |
| Q6 | 定 | [发行栈](../operations/README.md#install) | M0/M8 | Java 25 构建单插件，真服验证 SQLite 与内嵌网页 | [M1 真服](../development/M1-LIVE.md)：单包、SQLite、内嵌网页真服联调 |
| Q7 | 定 | [数据边界](../operations/README.md#isolation) | M1/M3 | 旧库、同名世界未授权时保持原样 | [M1 真服](../development/M1-LIVE.md)：隔离新世界与测试库，未接生产 |
| Q8 | 定 | [旧实现取舍](../architecture/README.md#modules) | M0/M1 | 每包可查取舍，保留有效回归 | [M1](../development/handoff/M1.md)：保留不变量回归，替换实体币测试 |
| Q9 | 定 | [开放原则](README.md#principles) | M8/M4 | 普通玩家不遇假按钮，无法理解的步骤有记录 | 待做 |
| Q10 | 定 | [多路线](README.md#principles) | M6/M5 | 采集交委托、建造消费、收藏展示可相互衔接 | 待做 |
| Q11 | 定 | [轻度](README.md#growth) | M6 | 零级可穿原版装备，挑战无战力门槛 | 待做 |
| Q12 | 定 | [自由成长](README.md#growth) | M6 | 从采矿转农业保留两路进度 | 待做 |
| Q13 | 定 | [原版价值](README.md#principles) | M6/M4 | 合成、附魔、探索、红石、建造仍可用 | 待验 |
| Q14 | 定 | [世界分工](systems.md#travel) | M3 | 资源轮换后主世界建筑仍在 | 待做 |
| Q15 | 定 | [合作](README.md#principles) | M5 | 不参战也能共同建设且不受掠夺 | 待做 |
| Q16 | 定 | [自愿竞争](README.md#principles) | M3/M5 | 日常区非自愿伤害被拒，决斗显示损失与退出条件 | 待做 |
| Q17 | 定 | [组织价值](systems.md#guild) | M5/M4 | 退会保留私产，项目提供共同目标 | 待做 |
| Q18 | 定 | [供需](systems.md#trade) | M5 | 有玩家时互市，无卖家仍有基础补给与收入 | 旧：市场和商店 |
| Q19 | 定 | [自动生产](systems.md#trade) | M5 | 自动农场可用，超收购额度不无限发币 | 旧：固定收购 |
| Q20 | 定 | [可选目标](README.md#journey) | M6 | 缺席数日再来，无断签惩罚或必刷日常 | 旧：连签与在线奖励 |
| Q21 | 试 | [首日观察](README.md#journey) | M4/M8 | 记录 1/5/30/60 分钟行为和周月目标 | 真人未测 |
| Q22 | 定 | [美术方向](../ui/README.md#art) | M2 | 手册和小镇可识别为同一像素幻想风格 | [原创图集与镇景](../../assets/m2/README.md)，[基本评审](../development/m2/README.md) |
| Q23 | 定 | [场景入口](../ui/README.md#game) | M4/M3 | 菜单与公告栏交同一单只结算一次 | 待做 |
| Q24 | 定 | [双端](../ui/README.md#web) | M2/M7 | 手机单手可达，电脑能对比详情 | [Chromium 双端](../development/handoff/M2.md)，未测真机 |
| Q25 | 定 | [公平](README.md#principles) | M8 | 目录、命令与网页无付费战力或特权入口 | 待验 |
| Q26 | 定 | [单服分层](../architecture/README.md#target) | M1/M0 | 同一用例可脱离 Bukkit 测试，无分布式前置 | [M1](../development/handoff/M1.md)：单插件交易服务与主线程端口 |
| Q27 | 定 | [城镇锚点](README.md#town) | M3 | 七类公共位置可辨识，重绑后交互可达 | 待做 |
| Q28 | 定 | [欢迎](README.md#journey) | M4 | 跳过仍能移动，暂停重登可继续 | 待做 |
| Q29 | 定 | [乱序补认](README.md#journey) | M4 | 提前完成可核实步骤后不必重做 | 待做 |
| Q30 | 试 | [一次权益](README.md#journey) | M4 | 重登补手册不重发食物和家园权益 | 待做 |
| Q31 | 定 | [手册入口](../ui/README.md#game) | M4/M2 | 右键、组合键、两条命令、提示和场景均可进，快捷键可关 | [隔离入口](../ui/game.md)，正式入口待做 |
| Q32 | 定 | [首页](../ui/README.md#game) | M2/M4 | 无会、受邀、缺钱、有邮件时行动不同 | [M2 角色剧本](../ui/game.md)，非真实推荐 |
| Q33 | 定 | [轻 HUD](../ui/README.md#game) | M4/M2 | 关闭提示后仍能查看目标与详情 | 旧：局部动作栏 |
| Q34 | 定 | [确认](../ui/README.md#feedback) | M2/M1 | 低风险直达，扣款前见前后值，高危可取消 | [报价预演](../ui/screens/shortfall.png)，不扣真实资产 |
| Q35 | 定 | [阅历](README.md#growth) | M6/M4 | 低阅历不阻交易、家园或原版装备 | 待做 |
| Q36 | 定 | [专项](README.md#growth) | M6 | 高熟练不倍增产出或压制战力 | 待做 |
| Q37 | 定 | [主页](README.md#growth) | M6/M7 | 精选称号、徽章、成就和图鉴可展示与撤下 | 待做 |
| Q38 | 定 | [私产](systems.md#home) | M4/M5 | 散人可授权合建，退会不改地契 | 待做 |
| Q39 | 定 | [区块](systems.md#home) | M4 | 负坐标多选，见全高边界、面积、价格与禁领原因 | [旧区块数学](../../src/test/java/dev/mcagora/ChunkMathTest.java) |
| Q40 | 定 | [个人免租](systems.md#home) | M4 | 跨多日基础地不扣钱，扩张仅扣购置额 | 待做 |
| Q41 | 定 | [资源范围](systems.md#travel) | M3 | 可带资源不可圈地，下界末地不重置 | 待做 |
| Q42 | 试/议 | [死亡记录](systems.md#relic) | M3 | 死亡可导航、经验损失可查，不依赖箱子 | 待做，损失量待定 |
| Q43 | 试 | [自建](systems.md#guild) | M5 | 普通玩家可付费建会，无需管理员代建 | 旧：管理员创建 |
| Q44 | 定 | [招募](systems.md#guild) | M5 | 切换四模式后搜索、费用和邀请动作匹配 | 旧：邀请路径 |
| Q45 | 定 | [外交](systems.md#guild) | M5 | 未开放时不展示联盟按钮，拒绝挑战不遭攻城 | 外交扩展后置 |
| Q46 | 定 | [单钱包](systems.md#balance) | M1 | 普通收入直接入账，不掉无用金币 | [M1 真服](../development/M1-LIVE.md)：真服击杀直入账，未生成实体币的实现见 M1 交接 |
| Q47 | 定 | [币种](systems.md#balance) | M1/M6 | 交易只扣金币，贡献和阅历不变成支付工具 | [M1](../development/handoff/M1.md)：同一可用余额，未引入新币种 |
| Q48 | 定 | [交易路径](systems.md#trade) | M5 | 转账、双确认面交与异步挂单分别结算 | 旧：异步市场 |
| Q49 | 定 | [店铺](systems.md#trade) | M5 | 目录找到店主离线的店，成交扣实存 | 待做 |
| Q50 | 定 | [默认内容](../operations/README.md#install) | M8/M3/M4 | 干净服可玩，缺外部 URL 时明确提示 | 真服未测 |
| Q51 | 定 | [主城模式](README.md#town) | M3 | 独立建城与已有城绑定分流，未确认不改图 | 待做 |
| Q52 | 定 | [结构部署](README.md#town) | M3 | 中断后续建，重启不重复、不抹修改 | 待做 |
| Q53 | 定 | [阿戈拉镇](README.md#town) | M3/M2 | 出生能辨石砖广场、喷泉、木屋、灯光和街道 | [M2 蓝图与渲染](../ui/town/README.md)，未放置 |
| Q54 | 定 | [单插件](../operations/README.md#install) | M8/M0 | 仅一个插件即可加载，无强制附属插件 | [已核包](../development/BASELINE.md)，启动未测 |
| Q55 | 定 | [包降级](../ui/README.md#art) | M2/M3 | 推荐包拒绝后等功能，强制模式明示，远端能下载 | [回环 HTTPS](../development/m2/pack.md)、[协议拒包](../development/m2/live.json)，公网未验 |
| Q56 | 定 | [分期评审](../development/README.md#plan) | M0/M2 | 样板先于批量界面，有评审记录再展开 | [M2 基本评审](../development/m2/README.md)，未推广 |
| Q57 | 试 | [免费额度](systems.md#home) | M4 | 分两次用完 4 块免费额，2×2 为 32×32 | 待做 |
| Q58 | 试/议 | [考察](systems.md#home) | M4 | 看地形、余次、扩张空间，可安全回城 | 次数待定 |
| Q59 | 试 | [已购容量](systems.md#home) | M4 | 第 37 块拒绝，迁居重放已购地不收费 | 待做 |
| Q60 | 试/议 | [多处家园](systems.md#home) | M4 | 三处共享，命名权限独立，不连续及围地有提示 | 防围地阈值待定 |
| Q61 | 定 | [授权矩阵](systems.md#protection) | M4/M5 | 通行不含开箱，撤权与跨界漏斗、活塞、爆炸均核验 | 旧：公会保护 |
| Q62 | 试/议 | [闲置](systems.md#protection) | M4/M7 | 朋友服不收地；公共服 90/150/180 天只到审核 | 最终处置待定 |
| Q63 | 试/议 | [公会维护](systems.md#guild) | M5 | 核心 9 块免租，欠费先禁扩张不撤保护 | 旧：按租约释放；宽限待定 |
| Q64 | 定 | [项目](systems.md#guild) | M5/M6 | 单付钱不能替代材料协作或购买战力 | 待做 |
| Q65 | 议 | [入账来源](systems.md#guild) | M5 | 交易贡献默认关，改费可预见且不立即生效 | 旧：默认抽成；延迟待定 |
| Q66 | 议 | [公款](systems.md#guild) | M5 | 全员可查用途，任意提现被拒，大额需复核 | 复核门槛待定 |
| Q67 | 试 | [公示](systems.md#guild) | M5 | 7 天公示可异议，踢人不删权益，不放新大额款 | 旧：即时解散 |
| Q68 | 试/议 | [代理](systems.md#guild) | M5/M1 | 14/30/60 天提醒、代理、可申请选举；无人休眠 | 旧：自动移交；法定人数待定 |
| Q69 | 定 | [职位](systems.md#guild) | M5 | 不能双会长，离会或被踢可正常另入会 | 旧：踢人冷却 |
| Q70 | 试 | [保底与需求](systems.md#trade) | M5 | 单人能卖，过量供给调价并可售罄 | 待做 |
| Q71 | 试 | [供给](systems.md#trade) | M5/M4 | 基本补给可购，顶级资源不能无限买 | 旧：静态目录 |
| Q72 | 定 | [订单](systems.md#trade) | M5 | 求购先冻结，拆单、整单、属性、关注与成交记录可核 | 旧：整单挂售；竞拍后置 |
| Q73 | 试/议 | [手续费](systems.md#trade) | M5 | 验免费转账面交、店 1%、市场 3%、拍卖预留 5% 与实收 | 旧：市场基础税 5%；余分待定 |
| Q74 | 定 | [账目](systems.md#balance) | M1/M4/M7 | 分列可用、冻结、费用、来源，网页可筛，公款另计 | [M1 真服](../development/M1-LIVE.md)：可用/冻结守恒、费用已核，网页筛选后置 |
| Q75 | 定 | [委托](systems.md#trade) | M5 | 标准委托先托管，部分交付、超交和过期可核 | 标准待做，自由委托后置 |
| Q76 | 议 | [传送](systems.md#travel) | M3/M4/M5 | 免费回城、回家冷却、撤权与受击中断，互邀需同意 | 旧：驻地传送；时长待定 |
| Q77 | 试 | [轮换](systems.md#travel) | M3 | 30 天轮换四次预告，在线撤离、离线安全重返 | 待做 |
| Q78 | 定 | [遗物归属](systems.md#relic) | M3 | 仅本人取，虚空和熔岩有安全点与代取 | 待做 |
| Q79 | 定 | [关系](systems.md#social) | M5 | 退队不删好友，私聊协作不自动授财权 | 待做 |
| Q80 | 定 | [隐私](systems.md#social) | M5/M7 | 隐藏字段不下发，邀请可控，屏蔽举报有效 | 待做 |
| Q81 | 定 | [任务中心](README.md#growth) | M6/M4 | 八类来源可查，追踪同一来源不重复发奖 | 旧：固定三任务 |
| Q82 | 试 | [每日](README.md#growth) | M6 | 6 选 3 换 2、单人够选，区分采集和消耗，记录 15～30 分钟体验 | 待做 |
| Q83 | 定 | [公共事件](README.md#growth) | M6 | 低人数可完成，退出不毁建筑，按人数调整 | 待做 |
| Q84 | 定 | [轻挑战](README.md#growth) | M6 | 有预告可规避，不靠装备数值墙 | 样板待做，复杂副本后置 |
| Q85 | 试 | [阅历等级](README.md#growth) | M6 | 50 级后记荣誉，挂机和互刷无无限成长 | 待做 |
| Q86 | 试 | [六专项](README.md#growth) | M6 | 各 20 级，每 5 级节点，作品贡献另可见 | 待做 |
| Q87 | 试 | [物品分类](README.md#growth) | M6 | 五品级六类别可辨，不以品级叠战力 | 旧：特殊品三类 |
| Q88 | 定 | [收藏](README.md#growth) | M6 | 限量可追来源与编号，错过纪念仍能满普通图鉴 | 旧：限量库存 |
| Q89 | 试 | [收入](systems.md#balance) | M6/M4 | 核新手、单件、每日、周奖励和 200～400/小时样本，不按在线发薪 | 旧：在线奖励；未试玩 |
| Q90 | 试 | [价格组](systems.md#balance)与[地价](systems.md#home) | M4/M5/M6 | 9/16/25/36 块累计 750/3200/9500/22700，另核建会、维护、补给与项目 | 算例已核，业务待做 |
| Q91 | 定 | [经济观察](systems.md#balance) | M7/M6 | 新增、回收、冻结、流转分列，异常不触发静默调价 | 待做 |
| Q92 | 试/议 | [费用时钟](systems.md#relic) | M3 | 跨 24 小时、7、30 天查收费状态，纪念品另恢复 | 费率与清理待定 |
| Q93 | 试 | [迁居](systems.md#home) | M4 | 放弃后 24 小时保护且占额，期满只释放一次占用，不退币、不复制建筑 | 待做 |
| Q94 | 议 | [分源清算](systems.md#guild) | M5 | 先结债，已耗不返，分配不超可用余额且不优待干部 | 旧：全退会长；贡献算法待定 |
| Q95 | 试/议 | [解散后](systems.md#guild) | M5 | 解散后另保 30 天，私产按归属，争议移交审核 | 公产处置待定 |
| Q96 | 试 | [色板](../ui/README.md#art) | M2 | 对照十个起始色与实机可读性，去色仍可判状态 | [色板与状态](../../assets/m2/README.md)，实机未验 |
| Q97 | 定 | [主题](../ui/README.md#art) | M2 | 九主题可辨且相同操作位置一致 | [格位](../ui/game.md)，仅样板主题 |
| Q98 | 定 | [反馈](../ui/README.md#feedback) | M2/M4 | 空、等待、失败、成功可区分，防连点、静音可用 | [M2 静音与等待](../development/m2/live.json)，声音包已测，未实听 |
| Q99 | 定 | [中文](../ui/README.md#feedback) | M2/M1 | 可替换文案，不露材料 ID、原始 JSON 与库错误 | [中文样板](../ui/game.md)，未全面模板化 |
| Q100 | 定 | [中心首页](../ui/README.md#web) | M2/M7 | 名称准确，从目标、资产与动态可进入下一步 | [桌面预览](../ui/screens/desktop.png)，正式只读分支 |
| Q101 | 定 | [响应布局](../ui/README.md#web) | M2/M7 | 桌面筛选看详情，手机底栏、抽屉与触控可用 | [窄屏预览](../ui/screens/mobile.png)，高级筛选后置 |
| Q102 | 定 | [瓦片](../ui/README.md#map) | M7 | 地表增量缓存，浏览不生成新区块、不泄露地下或私宅 | 旧：区块画布 |
| Q103 | 定 | [跨端](../ui/README.md#map) | M7 | 网页选地游戏可预览，目标与钱包同步，离线禁传送和背包写 | 旧：部分在线检查 |
| Q104 | 定 | [运营](../ui/README.md#admin) | M7 | 独立鉴权，处置可查原因与审计，无任意命令 | 待做 |
| Q105 | 定 | [职责边界](../architecture/README.md#target) | M1/M0 | 单插件内能追溯领域、存储、平台、界面、网页和资产工具 | [M1](../development/handoff/M1.md)：入口、交易、凭证存储、背包分开 |
| Q106 | 定 | [网页构建](../ui/README.md#web) | M2/M7 | Vue 3、TS、Vite 构建进入 JAR，运行无需 Node | [M2 构建检查](../development/handoff/M2.md#checks) |
| Q107 | 定 | [证据分层](../operations/README.md#acceptance) | M0/M8 | 单测、真服、浏览器、真人、多人、性能、恢复和盲测分列 | [M1 真服](../development/M1-LIVE.md)：真服、双协议玩家、Chromium、恢复分列；非真人 |
| Q108 | 定 | [首屏分流](../ui/README.md#game) | M2/M4 | 新人三步，熟手可定制，全部功能始终可达 | [M2 手册](../ui/game.md)，未持久化 |
| Q109 | 试 | [建议](../ui/README.md#game) | M4/M2 | 最多三条可执行，按身份和紧急度变化，可隐藏非紧急项 | [剧本测试](../../src/test/java/dev/mcagora/preview/ShowcaseTest.java) |
| Q110 | 定 | [无命令](../ui/README.md#game) | M4/M2 | 不输命令完成主线，文本可退出、超时与恢复 | [可点入口](../ui/game.md)，无完整主线 |
| Q111 | 定 | [精确出售](../ui/README.md#feedback) | M1/M4 | 非法数量拒绝，换槽中止，不误扣同材质命名物 | [M1 真服](../development/M1-LIVE.md)：实测主手、单槽、非法数量、待执行时换物与撤权 |
| Q112 | 定 | [交付凭证](systems.md#balance) | M1/M8 | 重试不双扣、去向可追，不明结果隔离而非重发 | [M1 真服](../development/M1-LIVE.md)：实测满包、重放、断线、回滚和两种中断隔离 |
| Q113 | 定 | [遗物迁移](systems.md#relic) | M3 | 第 23 小时重置约余 1 小时免费，旧点失效，普通箱风险预告 | [M1](../development/handoff/M1.md)：仅迁移值契约，未执行世界重置 |
| Q114 | 议 | [行为记录](systems.md#protection) | M4/M1/M7 | 可按时间、玩家、地点查关键行为，范围和保留期可调 | [M1](../development/handoff/M1.md)：地点审计接口和查询窗，事件接线后置 |
| Q115 | 定 | [原创资产](../ui/README.md#art) | M2 | 原创源件、许可、导出可复查，不用 Emoji 代替成品 | [M2 源与许可](../../assets/m2/README.md) |
| Q116 | 定 | [六样板](../ui/README.md#samples) | M2 | 三游戏、两网页、广场与一栋建筑均能评审再推广 | [可操作离线页](../ui/index.html)，[六项基本通过](../development/m2/README.md) |
| Q117 | 定 | [增强边界](../ui/README.md#web) | M7 | 网页可筛选看地形统计，基本生活无需网页 | 待做 |
| Q118 | 定 | [统一导航](../README.md) | M0 | 设计、交互、工程、运维、验收与历史均能到达 | [已建入口](../README.md) |
| Q119 | 定 | [隔离清单](../history/README.md) | M0/M1 | 旧工程不入包，旧测试保留，废键和重复路径可定位 | [已核清单](../architecture/README.md#modules)，实现替换待做 |
| Q120 | 定 | [隔离](../operations/README.md#isolation) | M1/M8 | 三环境不共库，正式包无模拟服务和测试管理员 | [M1 真服](../development/M1-LIVE.md)：隔离服 test 目录、探针不进包、未部署 |
| Q121 | 定 | [完整旅程](README.md#journey) | M4/M8 | 从干净安装到回家，能复述首笔收支、成长和下一步 | 未实现，盲测未做 |
| Q122 | 定 | [逐步开放](../ui/README.md#game) | M4/M8 | 建议、场景和菜单均无未接通动作 | 待验 |
| Q123 | 定 | [阶段顺序](../development/README.md#plan) | M0/M8 | M0～M8 每阶段有验证、文档及交接要求 | [M0](../development/handoff/M0.md) · [M1](../development/handoff/M1.md) · [M2](../development/handoff/M2.md) |
| Q124 | 定 | [版本政策](../development/DECISIONS.md#version) | M0/M8 | POM、插件、页脚和 JAR 同一 0.x，无正式发布 | [已核 0.7.0-SNAPSHOT](../development/BASELINE.md) |
