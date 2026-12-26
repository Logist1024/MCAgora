// McAgora 网页控制台 —— 本地 mock 预览服务器（仅开发用，不打包进 jar）。
// 复用 src/main/resources/web 下的真实 index.html / app.css / app.js，
// 用假数据实现 /api/*，便于在没有 Minecraft 服务器时逐页查看 UI。
// 用法：node tools/web-preview/mock-server.mjs  然后浏览器打开 http://127.0.0.1:8791/
import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const WEB_DIR = path.resolve(__dirname, "../../src/main/resources/web");
const PORT = Number(process.env.PORT || 8791);

const json = (res, code, obj) => {
  const body = JSON.stringify(obj);
  res.writeHead(code, { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" });
  res.end(body);
};

const OVERVIEW = {
  ok: true, balance: 123456,
  guild: { id: 1, name: "黎明公会", tag: "DAWN", fund: 500000, role: "LEADER" },
  memberCount: 5, landCount: 2, landSoonestExpiry: "2026-12-29",
  lands: [
    { plot: 1, cx: 0, cz: -1, tier: "NORMAL", state: "ACTIVE", paidUntil: "2026-12-29", autoRenew: true },
    { plot: 2, cx: 3, cz: 2, tier: "PREMIUM", state: "GRACE", paidUntil: "2026-12-27", autoRenew: false }
  ],
  listings: [
    { id: 101, item: "钻石", qty: 8, unitPrice: 22000 },
    { id: 102, item: "铁锭", qty: 64, unitPrice: 1800 }
  ],
  taskSummary: { done: 1, total: 3, bonus: 5000 },
  daily: { checkedIn: false, streak: 4, onlineSeconds: 3600, onlineRewardPaid: 2 },
  mailCount: 2
};

const GUILD = {
  ok: true,
  guild: { id: 1, name: "黎明公会", tag: "DAWN", fund: 500000, role: "LEADER",
    officerFeePermille: 2, memberFeePermille: 5, officerLimit: 5, memberLimit: 30, memberCount: 5 },
  members: [
    { name: "Steve", role: "LEADER", roleText: "会长", online: true, joinedAt: 1730000000000 },
    { name: "Alex", role: "OFFICER", roleText: "干部", online: true, joinedAt: 1730100000000 },
    { name: "Notch", role: "OFFICER", roleText: "干部", online: false, joinedAt: 1730200000000 },
    { name: "Herobrine", role: "MEMBER", roleText: "成员", online: false, joinedAt: 1730300000000 },
    { name: "Creeper", role: "MEMBER", roleText: "成员", online: true, joinedAt: 1730400000000 }
  ]
};

const LAND = {
  ok: true,
  claims: [
    { plot: 1, cx: 0, cz: -1, tag: "DAWN", mine: true, tier: "NORMAL", state: "ACTIVE", paidUntil: "2026-12-29", autoRenew: true },
    { plot: 2, cx: 3, cz: 2, tag: "DAWN", mine: true, tier: "PREMIUM", state: "GRACE", paidUntil: "2026-12-27", autoRenew: false },
    { plot: 3, cx: -2, cz: 1, tag: "NOVA", mine: false, tier: "NORMAL", state: "ACTIVE", paidUntil: "2027-01-10", autoRenew: true },
    { plot: 4, cx: 5, cz: -3, tag: "NOVA", mine: false, tier: "PREMIUM", state: "ACTIVE", paidUntil: "2027-02-01", autoRenew: true }
  ],
  spawn: { x: 0, z: 0, protectRadius: 16, rentRadius: 128 },
  config: { normalRent: 500, premiumRent: 1500, maxPrepaidDays: 30, graceDays: 3, worldName: "world" },
  player: { name: "Steve", uuid: "0000", world: "world", x: 12.5, y: 70, z: -8.5, inWorld: true, cx: 0, cz: -1 }
};

const SHOP = {
  ok: true,
  items: [
    { material: "BREAD", name: "面包", category: "食物", buy: 500, sell: 300, sellable: true },
    { material: "IRON_INGOT", name: "铁锭", category: "材料", buy: 2000, sell: 1200, sellable: true },
    { material: "DIAMOND", name: "钻石", category: "材料", buy: 20000, sell: 12000, sellable: true },
    { material: "COBBLESTONE", name: "圆石", category: "方块", buy: 100, sell: 0, sellable: false }
  ],
  specials: [
    { id: "special-flight", name: "飞行卷轴", category: "FUNCTION", price: 50000, limited: 0 },
    { id: "special-revive", name: "复活图腾", category: "CONSUMABLE", price: 30000, limited: 10 },
    { id: "special-crown", name: "王者之冠", category: "COLLECTIBLE", price: 100000, limited: 3 }
  ]
};

const MARKET = {
  ok: true,
  listings: [
    { id: 201, item: "钻石", qty: 4, unitPrice: 21500, total: 86000, seller: "Alex" },
    { id: 202, item: "附魔金苹果", qty: 2, unitPrice: 60000, total: 120000, seller: "Notch" }
  ]
};

const DAILY = {
  ok: true,
  tasks: [
    { slot: 0, type: "GATHER", target: 64, progress: 40, rewardCents: 3000, completed: false, label: "采集 64 个方块" },
    { slot: 1, type: "KILL", target: 16, progress: 16, rewardCents: 4000, completed: true, label: "击杀 16 只怪物" },
    { slot: 2, type: "TRADE", target: 1, progress: 0, rewardCents: 3000, completed: false, label: "完成 1 笔市场交易" }
  ],
  daily: { checkedIn: false, streak: 4, onlineSeconds: 3600, onlineRewardPaid: 2 },
  config: { checkinCents: 2000, checkinStreakCents: 10000, checkinStreakDays: 7,
    onlineRewardCents: 1000, onlineIntervalSeconds: 1800, onlineDailyCapCents: 8000, bonusAllCents: 5000 }
};

const MAIL = {
  ok: true, capacity: 36,
  items: [
    { id: 301, item: "钻石", qty: 4, reason: "MARKET_RETURN", createdAt: Date.now() - 3600000 },
    { id: 302, item: "附魔金苹果", qty: 1, reason: "MARKET_PURCHASE", createdAt: Date.now() - 7200000 }
  ]
};

const INVENTORY = {
  ok: true, online: true,
  slots: [
    { slot: 0, material: "DIAMOND", name: "钻石", amount: 32, hasPdc: false, sellable: true, sellUnit: 12000 },
    { slot: 1, material: "IRON_INGOT", name: "铁锭", amount: 64, hasPdc: false, sellable: true, sellUnit: 1200 },
    { slot: 2, material: "COBBLESTONE", name: "圆石", amount: 64, hasPdc: false, sellable: false, sellUnit: 0 },
    { slot: 3, material: "GOLD_NUGGET", name: "金币", amount: 12, hasPdc: true, sellable: false, sellUnit: 0 }
  ]
};

const POST_OK = {
  "/api/login": { ok: true, csrf: "mock-csrf", name: "Steve" },
  "/api/shop/buy": { ok: true, cost: "5.00" },
  "/api/shop/sell": { ok: true, removed: 16, income: 9600, balance: 133056 },
  "/api/market/list": { ok: true, id: 999, expireAt: Date.now() + 172800000, name: "钻石", qty: 8, unitPrice: 22000 },
  "/api/daily/checkin": { ok: true, reward: 2000, streak: 5 },
  "/api/mail/claim": { ok: true, claimed: 1 },
  "/api/logout": { ok: true }
};

function previewBoot() {
  return `/* auto-login for mock preview only */
(function(){
  try { localStorage.setItem('mcagora_onboarded','1'); } catch(e){}
  function go(){
    var t = document.getElementById('token');
    if (t && !document.getElementById('app').hidden === false) {}
    if (t && document.getElementById('login').hidden === false) { t.value='mock'; document.getElementById('btn-login').click(); }
  }
  window.addEventListener('load', function(){
    go();
    var params = new URLSearchParams(location.search);
    var view = params.get('view');
    if (view) setTimeout(function(){ var n=document.querySelector('[data-view="'+view+'"]'); if(n) n.click(); }, 700);
  });
})();`;
}

function serveIndex(res) {
  let html = fs.readFileSync(path.join(WEB_DIR, "index.html"), "utf8");
  html = html.replace("</body>", '<script src="/preview-boot.js"></script>\n</body>');
  res.writeHead(200, { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" });
  res.end(html);
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url, "http://127.0.0.1");
  const p = url.pathname;
  const method = req.method || "GET";

  if (p === "/" || p === "/index.html") return serveIndex(res);
  if (p === "/preview-boot.js") {
    res.writeHead(200, { "Content-Type": "application/javascript; charset=utf-8" });
    return res.end(previewBoot());
  }
  if (p === "/app.css" || p === "/app.js") {
    const f = path.join(WEB_DIR, p.slice(1));
    const type = p.endsWith(".css") ? "text/css; charset=utf-8" : "application/javascript; charset=utf-8";
    res.writeHead(200, { "Content-Type": type, "Cache-Control": "no-store" });
    return res.end(fs.readFileSync(f));
  }

  if (p.startsWith("/api/")) {
    if (method === "POST") {
      // 吞掉请求体
      req.resume();
      req.on("end", () => {
        if (p.endsWith("/preview")) {
          return json(res, 200, { ok: true, action: "mock", confirmToken: "mock-token", preview: "（预览）确认执行该操作？" });
        }
        if (p.endsWith("/execute")) {
          return json(res, 200, { ok: true });
        }
        const r = POST_OK[p];
        return json(res, r ? 200 : 404, r || { ok: false, error: "not-found" });
      });
      return;
    }
    const map = {
      "/api/me": { ok: true, name: "Steve", balance: 123456 },
      "/api/overview": OVERVIEW,
      "/api/guild": GUILD,
      "/api/land": LAND,
      "/api/shop": SHOP,
      "/api/market": MARKET,
      "/api/daily": DAILY,
      "/api/mail": MAIL,
      "/api/inventory": INVENTORY
    };
    return json(res, 200, map[p] || { ok: false, error: "not-found" });
  }

  res.writeHead(404, { "Content-Type": "text/plain" });
  res.end("not found");
});

server.listen(PORT, "127.0.0.1", () => {
  console.log("McAgora mock preview: http://127.0.0.1:" + PORT + "/  (views: ?view=overview|guild|land|shop|daily|mail)");
});
