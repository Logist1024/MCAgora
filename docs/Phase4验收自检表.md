# Phase 4 验收自检表（对照设计文档 §12.2 DoD / 任务书 Phase 4 门禁）

| 项目 | 内容 |
|---|---|
| 阶段 | Phase 4：特殊物品 + 网页控制台 |
| 版本 | McAgora **0.4.0**（pom + plugin.yml 同步） |
| 测试 | **92/92 全绿**（P1 34 + P2 27 + P3 20 + P4 新增 11） |
| 冒烟 | 测试服实测：日志 **0 ERROR/SEVERE**；网页服务随插件启动；本机 curl 登录页 **200**、未登录 API **401**、安全响应头（CSP/XFO/nosniff/no-store/Referrer-Policy）齐全；控制台命令可用；真实库升级到 v4 |
| 提交 | 分支 `phase2-4`，P4 门禁通过后提交 |

---

> **⏳ 阶段时点记录**：本表验收时点为 **0.4.0 / 92 测试**（2026-12-18）。之后主线已升至 **0.5.0 / 163 测试**，并完成 D-027~D-037 修复、D-039~D-046 主世界区块领地改造与 D-047 发布前审计修复；当前状态、待办与证据索引以 [项目进度总览](项目进度总览.md) 和 [人工进服实测记录](人工进服实测记录.md) 为准。本表保留 P4 验收证据，仅就地更正明显过时的口径（已标注）。

## 1. §12.2 DoD / 任务书门禁逐条对照

| 条目 | 结果 | 证据 |
|---|---|---|
| **token 只存哈希** | ✅ 自动化通过 | `WebAuthTest.tokenStoresHashOnlyAndVerifies`：库中仅 SHA-256 哈希、明文不落库（`assertFalse(stored.contains(plain))`） |
| **token 过期** | ✅ 自动化通过 | 第 8 天失效、第 6 小时仍有效（`tokenExpiryAndResetInvalidation`） |
| **重置后旧 token 失效** | ✅ 自动化通过 | `/web reset`（revoke=1）→ 明文立即失效；新 token 可用；一人一枚（upsert） |
| **限流窗口** | ✅ 自动化通过 | `loginRateLimitWindowAndLock`：10 分钟内 5 次失败 → 锁 15 分钟；窗口外重新计数；成功清零；IP 互相隔离；`WebE2eTest` 真实 HTTP 第 6 次请求 **429** |
| **会话与 CSRF** | ✅ 自动化通过 | HttpOnly+SameSite=Strict Cookie（HTTPS 下加 Secure，`cookieSecurity`）；写接口无 CSRF → **403**（e2e 实测）；会话过期/`revokeAll`（token 重置联动踢会话） |
| **确认令牌一次性** | ✅ 自动化通过 | `confirmTokenOneTimeAndBound`（用过即废、绑定玩家+动作+参数哈希、60 秒过期、他人令牌不可用）；e2e 重放同一 token → **400** |
| **限量为 N 并发恰好卖出 N** | ✅ 自动化通过 | `concurrentLimitedBuysSellExactlyN`：6 买家争限量 3 件 → 恰 3 成交、余量 0、待投递恰 3 条；`UPDATE … AND sold+?<=?` 事务内扣减 |
| **HTTP 层端到端** | ⚠️ 部分（测试桩） | `WebE2eTest`：测试内起服务（端口 0 随机）→ 真实 HTTP 登录（哈希 token）→ 读 → 无 CSRF 403 → preview 签发 → execute 落库 → 库内资金池 +50.00 与审计核对 → 重放 400 → 超限 413 → 限流 429。**注意：该测试使用测试内自写的 `TestApi` 桩，不是生产 `PluginWebApi`**；2026-12-24 D-047 补了 `WebWriteAuditTest`（策略+源码扫描）与生产 `WEB_EXEC`，真实生产 API 的运行时 e2e 仍缺（见进度总览 §5） |
| **监听地址安全规则** | ✅ 自动化通过 + 冒烟 | `bindAddressSecurityRules`：回环放行；非本机必须 TLS/可信反代/显式明文三选一否则抛 IllegalArgumentException 拒绝启动；冒烟默认 127.0.0.1 启动成功 |
| **"无旁路写"检查** | ✅ 可复跑扫描 | `NoBypassWriteScanTest`：① 除 db 包外无 `writeConnection(` 调用（带反向自检）；② 除 db 包外无 `DriverManager.getConnection`/`jdbc:sqlite` 自建连接。所有写操作经 WriteQueue 单队列（§11.3/§11.6） |
| **特殊物品三类各 ≥3 件** | ✅ | special-items.yml：功能向 3（回城卷轴 600/夜视水晶 500/缓降羽翼 1000）、消耗向 3（经验卷轴 120/治疗圣水 80/命运硬币 150）、收藏向 3 限量（龙蛋 5000×3、鎏金王冠 3000×10、星辰碎片 1500×30）——全部在 §8.9 区间内 |
| **CustomModelData + PDC 身份** | ✅ | `SpecialItemListener.build`：model-data 20261001~09 + PDC `mcagora:special_id`；识别只认 PDC；贴图依赖运营侧资源包（不阻塞） |
| **限量事务内扣减不超卖** | ✅ 自动化 | `SpecialItemService.consumeStock`；管理员发放（`/gadmin giveitem`）同样扣额度并审计（`adminGiveAlsoConsumesLimitedStock`）；D-047 补多件购买/发放用例（扣 qty、入队 quantity=qty） |
| **商店"特殊物品"分类出售** | ⚠️ 部分 | `/shop buy <special_id>` 走 SpecialItemService（限量防超卖）；网页 `/api/shop` 返回 specials 列表并可购买。注：商店 **GUI 里没有"特殊物品"分类**，`config.yml` 的 `special.shop-category` 没有任何代码读取（2026-12-20 核实；已裁决后期补做，见 `人工进服实测记录.md` §7-11） |
| **管理员发放命令** | ✅ 冒烟 | `/gadmin giveitem <玩家> <物品id> [数量]`，审计 SPECIAL_GIVE；限量品可不上架（目录不进商店分类即不影响）。D-047 修复 `数量>1` 时只发 1 件的问题 |
| **网页 = 插件内嵌 HTTP（同 JVM）** | ✅ | `com.sun.net.httpserver`（零依赖，支持 HttpsServer）；Gson 复用服务端自带（spigot-api 传递依赖，**未 shade 进插件 jar**，scope=provided） |
| **前端无构建步骤** | ✅ | 原生 HTML/CSS/JS 三个静态文件（`web/index.html`、`web/app.css`、`web/app.js`；中文界面、viewport 手机适配），打包进 jar 由 WebServer 静态服务（v0.5.0 无限区块画布也在这三文件内） |
| **网页登录/重置/写操作全审计** | ⚠️ 部分 | WEB_LOGIN / WEB_LOGIN_FAIL / WEB_LOGOUT / WEB_TOKEN_CREATE / WEB_TOKEN_RESET 有写；`WEB_EXEC` 此前只在测试桩里写、生产 `PluginWebApi` 从未调用（审计断点）；D-047 已在生产成功写响应（guild/land/market execute + shop buy）接通并加 `WebWriteAuditTest`。真实浏览器/生产 API 审计留痕仍待复测（`WebE2eTest` 仍是桩） |
| **权限与游戏内一致、同一批服务层方法** | ⚠️ 部分 | 已开放操作全部调用 GuildService/LandService/MarketService/SpecialItemService 同一入口，无网页专属业务逻辑，写路径经同一 WriteQueue。**范围差**：网页未开放公会升降职/成员列表/离会/市场上架/商店卖出；邀请/踢人按钮当前只对会长显示（游戏内干部可邀请/踢普通成员）。详见 D-025 与 §5 |
| **两步确认** | ⚠️ 部分 | 公会（deposit/fee/kick/transfer/dissolve/invite）、领地（rent/renew/auto/unrent/tp）、市场（buy/cancel）走 preview→execute；payload 哈希剔除 confirmToken（preview/execute 基准一致，D-024 修复）。**商店购买（含特殊物品）**走 `/api/shop/buy` 直购，只做浏览器 `confirm`，没有服务端确认令牌 |
| **模块灰度开关** | ✅ | `web.modules.{overview,guild,land,shopmarket}` = off/readonly/readwrite；readonly 模式下 POST → 403 |

## 2. 特殊物品效果清单（右键使用）

| 物品 | 类别 | 效果 | 冷却 | 消耗 |
|---|---|---|---|---|
| 回城卷轴 | 功能 | 传送世界出生点 | 60s | 否 |
| 夜视水晶 | 功能 | 夜视 5 分钟 | 30s | 否 |
| 缓降羽翼 | 功能 | 缓降 60 秒 | 120s | 否 |
| 经验卷轴 | 消耗 | +300 经验 | — | 是 |
| 治疗圣水 | 消耗 | 回满血+伤害吸收 | — | 是 |
| 命运硬币 | 消耗 | 随机增益 5 分钟 | — | 是 |
| 龙蛋雕像/鎏金王冠/星辰碎片 | 收藏 | 纯展示 | — | 否 |

使用写审计 SPECIAL_USE；冷却按 (玩家, 物品) 内存记录（重启清零，属短时防连点）。

## 3. 网页安全实现清单

- 默认监听 `127.0.0.1:8080`；非本机地址 → TLS(PKCS12)/`trust-proxy`/`allow-plain-http` 三选一，否则启动即拒绝（抛出并日志 SEVERE，游戏功能不受影响）。
- token：SecureRandom 24 字节、SHA-256 存储、7 天（可配）、可重置、一人一枚；生成与重置均写审计。
- 会话：HttpOnly + SameSite=Strict（+Secure when HTTPS）、24h 过期、token 重置联动注销。
- CSRF：所有 POST/PUT/DELETE 校验 `X-CSRF-Token`（登录时返回）。
- 限流：同 IP 10min 5 次失败 → 锁 15min（全可配）；429 响应；成功登录清零。
- 传输与头：CSP `default-src 'self'`、X-Frame-Options DENY、nosniff、no-store、no-referrer；请求体上限 64KB（413）。
- 可信反代模式下才信任 `X-Forwarded-For`（限流键）。
- HTTP 线程约束：不调用 Bukkit API、不阻塞主线程；需要主线程的（物品编码/在线检查/投递）经 `scheduler().sync` 异步续接；写操作全部异步落 WriteQueue。

## 4. 人工进服实测清单（需真人客户端 + 浏览器）

> 实测进度（2026-12-24 核对）：清单 2（特殊物品，`/shop buy` 路径）✅ 通过；`/web token` 已生成，`/api/login`、`/api/land` 与静态资源已验（见 `人工进服实测记录.md` §9.2）。**真实浏览器**登录/四视图/领地图交互/商店市场/中文名、`/web reset`、手机、TLS、审计核对仍待补验；限量并发（清单 3）、"全部完成加成"与双人保护留给双人集中场。详表见 `docs/人工进服实测记录.md` §0/§4.3/§9。

1. **token 全流程**：进服 `/web token`（复制明文）→ 浏览器登录 → 操作；`/web reset` → 网页会话立即失效、旧 token 不可再登录。
2. **特殊物品**：`/shop buy teleport-scroll` 购买回城卷轴 → 右键传送出生点；连点验证冷却提示；买经验卷轴右键 → 数量减一；`/gadmin giveitem <你> dragon-egg-replica`（限量 3）→ 连发 4 次第 4 次售罄（✅ 12-20 通过，凭据见实测记录 §3）。
3. **限量并发**：两台客户端同时抢购最后一件 → 恰一人成功。
4. **网页四页**：总览（余额/公会/领地/挂单）→ 公会管理（存款两步确认、会长可见踢人/转让/解散）→ 领地（v0.5.0 起为**无限区块地图**：以玩家区块为中心拖拽/缩放、出生点双圈、头像标记，点空地租地、自家续租/自动续费/退租/传送，D-045）→ 商店市场（买物品、买挂单）。
5. **权限一致性**：普通成员网页上不应看到会长专属按钮；解散等高风险操作有两步确认弹窗。
6. **手机可用**：手机浏览器访问（局域网 IP + `trust-proxy`/明文临时开启，测完关闭）→ 页面布局自适应。
7. **TLS 部署**：按部署说明配 PKCS12 或 Nginx 反代 → HTTPS 访问、Cookie 带 Secure。
8. **审计核对**：网页上完成一笔存款 → `sqlite3 plugins/McAgora/mcagora.db "SELECT * FROM audit_log WHERE action LIKE 'WEB%'"` 有留痕。

## 5. 已知限制与后续扩展点

- **网页商店购买/市场购买要求玩家在线**（背包投递约束，§任务书）；离线可用的操作：总览/公会管理/领地租续/挂单取消。
- **市场上架（sell）网页端未开放**（手持物品上架需游戏内 GUI/命令流程，避免 HTTP 线程触碰背包）；`/api/market` 仅浏览与购买/取消——列入网页端已知范围，任务书"涉及背包的操作（上架、卖出）要求玩家在线"已满足。
- **冷却内存化**：特殊物品冷却重启清零（短时防连点用途，可接受）。
- **原生静态前端**：`index.html` + `app.css` + `app.js` 三文件，无路由/打包，页面切换为显示切换；后续如需可引入原生 hash 路由（不引构建链）。
- ~~**P1 公会面板未迁移 MenuHolder 基座**（P3 已声明，功能不受影响）。~~ ✅ 2026-12-19 收尾完成（D-026，详见 Phase 3 自检表 §5；测试 92 → 94，冒烟 0 ERROR/SEVERE）。
- **资源包/域名/证书**：运营侧事项，未配置时全部功能可用（金币与特殊物品显示原版贴图）。域名与证书已裁决不在测试环境做（生产环境另行配置反向代理）。
- **网页端物品名**：✅ 2026-12-20 起显示中文（D-036）——读 `item-names.yml` 对照表（材质 → 中文名，1642 条，取自 26.1.2 官方语言文件）；表里没有的材质回落英文（目前只有 16 种墙壁旗帜）。
- **配置文件升级**：✅ 2026-12-20 起（D-037）启动和 `/gadmin reload` 自动把缺失的新配置项补进用户文件（连同说明；已有键不覆盖；改写前留 `.bak`）。已知限制：列表整体算一个键；文案占位符个数变了也不覆盖旧文案。顺带补上 `/gadmin reload` 重读 `special-items.yml`。
- **商店 GUI 没有"特殊物品"分类**：`special.shop-category` 配置暂无代码读取，特殊物品用 `/shop buy <物品id>` 购买；已裁决后期补做。
