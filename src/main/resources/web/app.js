"use strict";

// ---------- 基础工具 ----------
let csrf = "";
let currentView = "overview";
let overviewData = null;
let landData = null;
let shopData = null;

const $ = (id) => document.getElementById(id);
const esc = (s) => String(s == null ? "" : s).replace(/[&<>"']/g, (c) => ({
  "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
}[c]));
const money = (c) => (Number(c || 0) / 100).toFixed(2);

async function api(path, opts = {}) {
  const method = opts.method || "GET";
  const headers = { "Content-Type": "application/json", ...(opts.headers || {}) };
  if (csrf && method !== "GET") headers["X-CSRF-Token"] = csrf;
  const r = await fetch(path, {
    headers,
    method,
    body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined
  });
  const j = await r.json().catch(() => ({ ok: false, error: "bad-json" }));
  if (!r.ok) j.httpStatus = r.status;
  return j;
}

function toast(m) {
  const t = $("toast");
  t.textContent = m;
  t.hidden = false;
  clearTimeout(toast._t);
  toast._t = setTimeout(() => { t.hidden = true; }, 3200);
}

// ---------- 登录 / 登出 ----------
async function login() {
  const token = $("token").value.trim();
  if (!token) { $("loginErr").textContent = "请先输入令牌。"; return; }
  $("loginErr").textContent = "";
  try {
    const r = await fetch("/api/login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ token })
    });
    const j = await r.json().catch(() => ({ ok: false }));
    if (r.status === 429) { $("loginErr").textContent = "尝试次数过多，已锁定，请稍后再试。"; return; }
    if (!j.ok) { $("loginErr").textContent = "令牌无效或已过期。"; return; }
    csrf = j.csrf || "";
    $("login").hidden = true;
    $("app").hidden = false;
    $("sidebar").hidden = false;
    $("who").textContent = "你好，" + (j.name || "?");
    show("overview");
  } catch (e) {
    $("loginErr").textContent = "无法连接服务器：" + e;
  }
}

async function logout() {
  try { await api("/api/logout", { method: "POST" }); } catch (e) { /* ignore */ }
  location.reload();
}

// ---------- 视图切换 ----------
function show(v) {
  currentView = v;
  for (const t of ["overview", "guild", "land", "shop"]) {
    const view = $("view-" + t);
    if (view) view.hidden = t !== v;
    const nav = $("nav-" + t);
    if (nav) nav.classList.toggle("active", t === v);
  }
  if (v === "overview") loadOverview();
  else if (v === "guild") loadGuild();
  else if (v === "land") loadLand();
  else if (v === "shop") loadShop();
}

// ---------- 两步确认 ----------
async function twoStep(path, action, body, confirmText) {
  const pv = await api(path + "/preview", { method: "POST", body: { action, ...body } });
  if (!pv.ok) { toast("预览失败：" + (pv.error || "")); return; }
  if (!confirm(confirmText || pv.preview || ("确认执行 " + action + "？"))) return;
  const ex = await api(path + "/execute", { method: "POST", body: { action, confirmToken: pv.confirmToken, ...body } });
  toast(ex.ok ? "操作成功" : ("失败：" + (ex.error || "")));
  show(currentView);
  return ex;
}

// ---------- 总览 ----------
async function loadOverview() {
  const d = await api("/api/overview");
  if (!d.ok) { toast("读取失败"); return; }
  overviewData = d;
  const guildHtml = d.guild ? `
    <div class="panel infobox">
      <h2>公会与资金</h2>
      <p><b>${esc(d.guild.name)}</b> [${esc(d.guild.tag)}] · 我的职位：${esc(d.guild.role)} · 资金池：<b>${money(d.guild.fund)}</b> 金币</p>
    </div>` : "";
  const lands = (d.lands || []).map((l) => `<tr>
      <td>(${l.cx},${l.cz})</td><td>${l.tier === "PREMIUM" ? "高级" : "普通"}</td>
      <td>${esc(l.state)}</td><td>${esc(l.paidUntil)}</td><td>${l.autoRenew ? "自动" : "手动"}</td></tr>`).join("");
  const listings = (d.listings || []).map((l) => `<tr>
      <td>#${l.id}</td><td>${esc(l.item)}</td><td>×${l.qty}</td><td>${money(l.unitPrice)}/件</td>
      <td><button class="btn btn-sm" data-action="cancel-listing" data-id="${l.id}">取消</button></td></tr>`).join("");
  $("view-overview").innerHTML = `
    <h1 class="page-title">总览</h1>
    <div class="panel"><h2>余额</h2><p class="big-number">${money(d.balance)} <span>金币</span></p></div>
    ${guildHtml}
    <div class="panel"><h2>领地与租约</h2>${d.lands && d.lands.length
      ? `<table class="wikitable"><tr><th>区块</th><th>等级</th><th>状态</th><th>付至</th><th>续费</th></tr>${lands}</table>`
      : "<p class='muted'>公会暂无领地</p>"}</div>
    <div class="panel"><h2>我的挂单</h2>${d.listings && d.listings.length
      ? `<table class="wikitable"><tr><th>编号</th><th>物品</th><th>数量</th><th>单价</th><th></th></tr>${listings}</table>`
      : "<p class='muted'>暂无挂单</p>"}</div>`;
  $("balance").textContent = money(d.balance) + " 金币";
}

async function cancelListing(id) {
  if (!confirm("取消挂单 #" + id + "？物品将按统一投递退回（在线优先进背包，放不下才进邮箱）。")) return;
  const ex = await twoStep("/api/market", "cancel", { id: String(id) });
  if (ex && ex.ok) toast("已取消，物品已按统一投递退回");
}

// ---------- 公会 ----------
async function loadGuild() {
  const d = await api("/api/overview");
  const g = d.guild;
  if (!g) { $("view-guild").innerHTML = "<h1 class='page-title'>公会管理</h1><div class='panel'>你还没有公会。</div>"; return; }
  $("view-guild").innerHTML = `
    <h1 class="page-title">公会管理</h1>
    <div class="panel">
      <h2>${esc(g.name)} [${esc(g.tag)}]</h2>
      <p>资金池：<b>${money(g.fund)}</b> 金币 · 我的职位：${esc(g.role)}</p>
      <div class="row">
        <input id="depAmt" placeholder="存入金额，如 50.00" inputmode="decimal">
        <button class="btn btn-primary" data-action="deposit">存入资金池</button>
      </div>
      ${g.role === "LEADER" ? `
      <div class="row">
        <select id="feeTarget"><option value="officer">干部</option><option value="member">成员</option></select>
        <input id="feeVal" placeholder="费率 0~0.05" inputmode="decimal">
        <button class="btn" data-action="fee">设置抽成</button>
      </div>
      <div class="row">
        <input id="kickName" placeholder="成员名"><button class="btn" data-action="kick">踢出成员</button>
        <input id="trName" placeholder="新会长"><button class="btn" data-action="transfer">转让会长</button>
      </div>
      <div class="row">
        <input id="invName" placeholder="邀请对象"><button class="btn" data-action="invite">邀请</button>
        <button class="btn btn-danger" data-action="dissolve">解散公会</button>
      </div>` : ""}
    </div>`;
}

async function doDeposit() {
  const amt = $("depAmt").value.trim();
  const ex = await twoStep("/api/guild", "deposit", { amount: amt }, `确认存入 ${amt} 到公会资金池？存入即属公会、不可提取。`);
  if (ex && ex.ok) toast("已存入");
}
async function doFee() {
  const t = $("feeTarget").value;
  const permille = Math.round(parseFloat($("feeVal").value || "0") * 1000);
  const ex = await twoStep("/api/guild", "fee", { target: t, permille: String(permille) },
    `确认设置${t === "officer" ? "干部" : "成员"}抽成 ${(permille / 1000).toFixed(3)}？`);
  if (ex && ex.ok) toast("费率已更新");
}
async function doKick() {
  const n = $("kickName").value.trim();
  const ex = await twoStep("/api/guild", "kick", { player: n }, `确认踢出 ${n}？`);
  if (ex && ex.ok) toast("已踢出");
}
async function doTransfer() {
  const n = $("trName").value.trim();
  const ex = await twoStep("/api/guild", "transfer", { player: n }, `确认转让会长给 ${n}？`);
  if (ex && ex.ok) toast("已转让");
}
async function doInvite() {
  const n = $("invName").value.trim();
  const ex = await twoStep("/api/guild", "invite", { player: n }, `确认邀请 ${n}？`);
  if (ex && ex.ok) toast("已发出邀请");
}
async function doDissolve() {
  if (!confirm("解散公会是不可逆操作！资金池将退还会长，领地将收回（容器物品保留）。继续？")) return;
  const ex = await twoStep("/api/guild", "dissolve", {}, "再次确认：解散公会？");
  if (ex && ex.ok) toast("公会已解散");
}

// ---------- 领地（无限区块地图 · canvas） ----------
const FALLBACK_AVATAR = "data:image/svg+xml;utf8," + encodeURIComponent(
  "<svg xmlns='http://www.w3.org/2000/svg' width='32' height='32'>" +
  "<rect width='32' height='32' fill='#8b5a2b'/>" +
  "<rect x='5' y='9' width='7' height='7' fill='#ffffff'/><rect x='20' y='9' width='7' height='7' fill='#ffffff'/>" +
  "<rect x='6' y='10' width='4' height='4' fill='#333333'/><rect x='21' y='10' width='4' height='4' fill='#333333'/>" +
  "<rect x='10' y='22' width='12' height='3' fill='#5c3a1a'/></svg>");
const FALLBACK_IMG = new Image();
FALLBACK_IMG.src = FALLBACK_AVATAR;
let avatarImg = null;

// 视图：cx/cz 为视口中心的区块坐标（可为小数），zoom = 每区块像素。
let mapView = {
  cx: 0.5, cz: 0.5, zoom: 22, W: 800, H: 560, dpr: 1,
  drag: false, moved: false, sx: 0, sy: 0, cx0: 0, cz0: 0
};
let landClaims = new Map(); // "cx,cz" -> claim

function claimColor(p) {
  if (!p) return "#d9ecd9";                 // 空置
  if (p.mine) {
    if (p.tier === "PREMIUM") return "#d9c2ec"; // 自家高级
    return p.state === "GRACE" ? "#f0d6b0" : "#b9d4ef"; // 自家 / 宽限
  }
  return p.state === "GRACE" ? "#f0d6b0" : "#c6ccd2"; // 他公会 / 宽限
}

async function loadLand() {
  const d = await api("/api/land");
  if (!d.ok) { toast("读取失败"); return; }
  landData = d;
  landClaims = new Map();
  for (const p of (d.claims || [])) landClaims.set(p.cx + "," + p.cz, p);
  const cfg = d.config || {};
  const normal = money(cfg.normalRent), premium = money(cfg.premiumRent);
  $("view-land").innerHTML = `
    <h1 class="page-title">领地</h1>
    <div class="panel">
      <div class="map-toolbar">
        <button class="btn btn-primary" data-action="land-locate">📍 定位到我的位置</button>
        <button class="btn" data-action="land-zoom-in" title="放大">＋</button>
        <button class="btn" data-action="land-zoom-out" title="缩小">－</button>
        <button class="btn" data-action="land-reset">重置视角</button>
        <span class="map-coord" id="mapCoord">坐标：—</span>
      </div>
      <p class="muted">拖拽平移 · 滚轮或 ＋/－ 缩放 · 点击区块查看或租地。图例：绿=空置 · 蓝=自家 · 紫=自家高级 · 橙=宽限 · 灰=他公会；双圈=出生点 16 保护 / 128 禁租。价格：普通 ${normal}/天，高级 ${premium}/天（会长/干部可租）。</p>
      <div class="map-viewport" id="mapViewport">
        <canvas id="landCanvas"></canvas>
      </div>
    </div>
    <div class="panel" id="plotPanel"><p class="muted">点击地图上的区块查看详情或租地。</p></div>`;
  resizeCanvas();
  loadAvatar(d.player);
  const pl = d.player;
  if (pl && pl.inWorld && Number.isFinite(pl.cx)) {
    mapView.cx = pl.cx + 0.5; mapView.cz = pl.cz + 0.5;
  } else {
    const mine = (d.claims || []).find((q) => q.mine);
    if (mine) { mapView.cx = mine.cx + 0.5; mapView.cz = mine.cz + 0.5; }
  }
  initMapInteractions();
  drawMap();
}

function loadAvatar(pl) {
  avatarImg = null;
  if (!pl || !pl.name) return;
  const img = new Image();
  img.onload = () => { avatarImg = img; drawMap(); };
  img.onerror = () => { avatarImg = FALLBACK_IMG; drawMap(); };
  img.src = "https://mc-heads.net/avatar/" + encodeURIComponent(pl.name) + "/32";
}

function resizeCanvas() {
  const vp = $("mapViewport"), c = $("landCanvas");
  if (!vp || !c) return;
  const r = vp.getBoundingClientRect();
  const dpr = window.devicePixelRatio || 1;
  mapView.W = Math.max(1, r.width); mapView.H = Math.max(1, r.height);
  mapView.dpr = dpr;
  c.width = Math.round(mapView.W * dpr);
  c.height = Math.round(mapView.H * dpr);
  c.style.width = mapView.W + "px"; c.style.height = mapView.H + "px";
}

function chunkScreen(cx, cz) {
  return [(cx - mapView.cx) * mapView.zoom + mapView.W / 2,
          (cz - mapView.cz) * mapView.zoom + mapView.H / 2];
}
function eventToChunk(e) {
  const c = $("landCanvas"), r = c.getBoundingClientRect();
  const mx = e.clientX - r.left, my = e.clientY - r.top;
  return {
    cx: Math.floor(mapView.cx + (mx - mapView.W / 2) / mapView.zoom),
    cz: Math.floor(mapView.cz + (my - mapView.H / 2) / mapView.zoom)
  };
}

function drawMap() {
  const c = $("landCanvas");
  if (!c) return;
  const ctx = c.getContext("2d");
  const dpr = mapView.dpr || 1;
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  const W = mapView.W, H = mapView.H, zoom = mapView.zoom;
  ctx.clearRect(0, 0, W, H);
  ctx.fillStyle = "#e8ede8";
  ctx.fillRect(0, 0, W, H);
  const cx0 = Math.floor(mapView.cx - (W / 2) / zoom) - 1;
  const cx1 = Math.ceil(mapView.cx + (W / 2) / zoom) + 1;
  const cz0 = Math.floor(mapView.cz - (H / 2) / zoom) - 1;
  const cz1 = Math.ceil(mapView.cz + (H / 2) / zoom) + 1;
  const maxCells = 20000;
  let cells = (cx1 - cx0 + 1) * (cz1 - cz0 + 1);
  // 极端缩放下的保护：避免绘制过多区块
  if (cells <= maxCells) {
    for (let cz = cz0; cz <= cz1; cz++) {
      for (let cx = cx0; cx <= cx1; cx++) {
        const p = landClaims.get(cx + "," + cz);
        const x = chunkScreen(cx, cz)[0], y = chunkScreen(cx, cz)[1];
        ctx.fillStyle = claimColor(p);
        ctx.fillRect(x, y, zoom + 0.5, zoom + 0.5);
      }
    }
    if (zoom >= 10) {
      ctx.strokeStyle = "rgba(0,0,0,0.06)";
      ctx.lineWidth = 1;
      for (let cx = cx0; cx <= cx1 + 1; cx++) {
        const x = chunkScreen(cx, 0)[0];
        ctx.beginPath(); ctx.moveTo(x, 0); ctx.lineTo(x, H); ctx.stroke();
      }
      for (let cz = cz0; cz <= cz1 + 1; cz++) {
        const y = chunkScreen(0, cz)[1];
        ctx.beginPath(); ctx.moveTo(0, y); ctx.lineTo(W, y); ctx.stroke();
      }
    }
  } else {
    // 低缩放级别网格过密时，只绘制已租区块（不再整屏空白）；出生点圈与玩家仍照常绘制。
    for (const p of landClaims.values()) {
      const x = chunkScreen(p.cx, p.cz)[0], y = chunkScreen(p.cx, p.cz)[1];
      if (x + zoom < 0 || y + zoom < 0 || x > W || y > H) continue;
      ctx.fillStyle = claimColor(p);
      ctx.fillRect(x, y, zoom + 0.5, zoom + 0.5);
    }
  }
  drawSpawnCircles(ctx);
  drawPlayerMarker(ctx);
}

function drawSpawnCircles(ctx) {
  const sp = landData && landData.spawn;
  if (!sp || !Number.isFinite(sp.x)) return;
  const sx = chunkScreen(sp.x / 16, sp.z / 16)[0];
  const sy = chunkScreen(sp.x / 16, sp.z / 16)[1];
  const rings = [
    { r: sp.protectRadius, color: "rgba(179,36,36,0.85)", fill: "rgba(179,36,36,0.08)" },
    { r: sp.rentRadius, color: "rgba(51,102,204,0.75)", fill: "rgba(51,102,204,0.05)" }
  ];
  for (const ring of rings) {
    if (!(ring.r > 0)) continue;
    const rp = (ring.r / 16) * mapView.zoom;
    ctx.beginPath();
    ctx.arc(sx, sy, rp, 0, Math.PI * 2);
    ctx.fillStyle = ring.fill; ctx.fill();
    ctx.strokeStyle = ring.color; ctx.lineWidth = 1.5; ctx.stroke();
  }
}

function drawPlayerMarker(ctx) {
  const pl = landData && landData.player;
  if (!pl || !pl.inWorld || !Number.isFinite(pl.x)) return;
  const px = chunkScreen(pl.x / 16, pl.z / 16)[0];
  const py = chunkScreen(pl.x / 16, pl.z / 16)[1];
  const img = avatarImg || FALLBACK_IMG;
  const sz = 26;
  ctx.save();
  ctx.strokeStyle = "#3366cc"; ctx.lineWidth = 2;
  ctx.fillStyle = "#ffffff";
  ctx.fillRect(px - sz / 2 - 1, py - sz / 2 - 1, sz + 2, sz + 2);
  ctx.strokeRect(px - sz / 2 - 1, py - sz / 2 - 1, sz + 2, sz + 2);
  try { ctx.drawImage(img, px - sz / 2, py - sz / 2, sz, sz); }
  catch (e) { ctx.fillStyle = "#8b5a2b"; ctx.fillRect(px - sz / 2, py - sz / 2, sz, sz); }
  ctx.fillStyle = "#3366cc";
  const label = pl.name || "你";
  ctx.font = "11px sans-serif";
  const w = ctx.measureText(label).width + 8;
  ctx.fillRect(px - w / 2, py + sz / 2 + 2, w, 14);
  ctx.fillStyle = "#fff";
  ctx.fillText(label, px - w / 2 + 4, py + sz / 2 + 12);
  ctx.restore();
}

function zoomAt(mx, my, factor) {
  const beforeX = mapView.cx + (mx - mapView.W / 2) / mapView.zoom;
  const beforeZ = mapView.cz + (my - mapView.H / 2) / mapView.zoom;
  const nz = Math.min(80, Math.max(4, mapView.zoom * factor));
  mapView.zoom = nz;
  mapView.cx = beforeX - (mx - mapView.W / 2) / nz;
  mapView.cz = beforeZ - (my - mapView.H / 2) / nz;
  drawMap();
}

function centerOnChunk(cx, cz) {
  mapView.cx = cx + 0.5; mapView.cz = cz + 0.5;
  drawMap();
}

function centerOnPlayer() {
  const pl = landData && landData.player;
  if (pl && pl.inWorld && Number.isFinite(pl.x)) {
    mapView.cx = pl.x / 16; mapView.cz = pl.z / 16;
    drawMap();
  }
}

function landLocate() {
  const pl = landData && landData.player;
  if (pl && pl.inWorld && Number.isFinite(pl.x)) {
    centerOnPlayer();
    toast(`已定位到你的位置 (${pl.cx}, ${pl.cz})`);
    return;
  }
  const mine = (landData.claims || []).find((q) => q.mine);
  if (mine) {
    centerOnChunk(mine.cx, mine.cz);
    toast(`你当前不在主世界，已定位到你的领地 (${mine.cx},${mine.cz})`);
    return;
  }
  toast("你当前不在主世界，也没有领地；可在游戏内用 /land rent 租当前区块。");
}

function mapZoom(factor) {
  zoomAt(mapView.W / 2, mapView.H / 2, factor);
}

function mapReset() {
  mapView.zoom = 22;
  const pl = landData && landData.player;
  if (pl && pl.inWorld && Number.isFinite(pl.x)) centerOnPlayer();
  else centerOnChunk(0, 0);
}

function updateCoordReadout(cx, cz) {
  const read = $("mapCoord");
  if (!read) return;
  const p = landClaims.get(cx + "," + cz);
  const wx0 = cx * 16, wz0 = cz * 16;
  const status = p ? `${p.tag || "?"} · ${p.tier === "PREMIUM" ? "高级" : "普通"} · ${p.state}` : "空置可租";
  read.textContent = `区块 (${cx}, ${cz}) · 世界 X ${wx0}~${wx0 + 15} · Z ${wz0}~${wz0 + 15} · ${status}`;
}

function initMapInteractions() {
  const vp = $("mapViewport");
  if (!vp || vp.dataset.bound === "1") return;
  vp.dataset.bound = "1";
  vp.addEventListener("wheel", (e) => {
    e.preventDefault();
    const r = vp.getBoundingClientRect();
    zoomAt(e.clientX - r.left, e.clientY - r.top, e.deltaY < 0 ? 1.15 : 1 / 1.15);
  }, { passive: false });
  vp.addEventListener("mousedown", (e) => {
    if (e.button !== 0) return;
    mapView.drag = true; mapView.moved = false;
    mapView.sx = e.clientX; mapView.sy = e.clientY;
    mapView.cx0 = mapView.cx; mapView.cz0 = mapView.cz;
    vp.classList.add("grabbing");
  });
  vp.addEventListener("mousemove", (e) => {
    if (mapView.drag) {
      const dx = (e.clientX - mapView.sx) / mapView.zoom;
      const dz = (e.clientY - mapView.sy) / mapView.zoom;
      if (Math.abs(e.clientX - mapView.sx) + Math.abs(e.clientY - mapView.sy) > 4) mapView.moved = true;
      mapView.cx = mapView.cx0 - dx;
      mapView.cz = mapView.cz0 - dz;
      drawMap();
      return;
    }
    const q = eventToChunk(e);
    updateCoordReadout(q.cx, q.cz);
  });
  vp.addEventListener("click", (e) => {
    if (mapView.moved) { mapView.moved = false; return; }
    const q = eventToChunk(e);
    pickChunk(q.cx, q.cz);
  });
  window.addEventListener("resize", () => {
    if (currentView === "land") { resizeCanvas(); drawMap(); }
  });
}

function pickChunk(cx, cz) {
  const p = landClaims.get(cx + "," + cz);
  const panel = $("plotPanel");
  if (!panel) return;
  const wx0 = cx * 16, wx1 = wx0 + 15, wz0 = cz * 16, wz1 = wz0 + 15;
  const coordLine = `<p class="muted">区块 (${cx}, ${cz}) · 世界 X ${wx0}~${wx1} · Z ${wz0}~${wz1}</p>`;
  updateCoordReadout(cx, cz);
  const cfg = (landData && landData.config) || {};
  if (p) {
    const tierText = p.tier === "PREMIUM" ? "高级（仅会长/干部可进入）" : "普通（本会成员可进入）";
    panel.innerHTML = `<h2>(${cx},${cz}) ${esc(p.tag || "?")}</h2>
      ${coordLine}
      <p>等级：${tierText} · 状态：${esc(p.state)} · 付至：${esc(p.paidUntil || "?")} · 自动续费：${p.autoRenew ? "开" : "关"}</p>
      <div class="row">
        ${p.mine ? `
        <button class="btn" data-action="land-renew" data-cx="${cx}" data-cz="${cz}">续租 7 天</button>
        <button class="btn" data-action="land-auto" data-cx="${cx}" data-cz="${cz}" data-on="${p.autoRenew ? 0 : 1}">${p.autoRenew ? "关闭" : "开启"}自动续费</button>
        <button class="btn" data-action="land-tp" data-cx="${cx}" data-cz="${cz}">传送到区块</button>
        <button class="btn btn-danger" data-action="land-unrent" data-cx="${cx}" data-cz="${cz}">退租</button>` : `
        <span class="muted">${p.mine ? "" : "只读：他公会领地"}</span>`}
        <button class="btn" data-action="land-center" data-cx="${cx}" data-cz="${cz}">居中显示</button>
      </div>`;
  } else {
    panel.innerHTML = `<h2>(${cx},${cz}) 空置区块</h2>
      ${coordLine}
      <div class="row">
        <select id="rentTier"><option value="normal">普通（${money(cfg.normalRent)}/天）</option><option value="premium">高级（${money(cfg.premiumRent)}/天）</option></select>
        <select id="rentDays"><option>1</option><option>7</option><option>14</option><option>30</option></select>
        <button class="btn btn-primary" data-action="land-rent" data-cx="${cx}" data-cz="${cz}">租下（会长/干部）</button>
        <button class="btn" data-action="land-center" data-cx="${cx}" data-cz="${cz}">居中显示</button>
      </div>`;
  }
}

async function landRent(cx, cz) {
  const premium = $("rentTier").value === "premium";
  const days = parseInt($("rentDays").value, 10);
  const ex = await twoStep("/api/land", "rent",
    { cx: String(cx), cz: String(cz), days: String(days), premium },
    `确认以${premium ? "高级" : "普通"}等级租下区块 (${cx},${cz}) ${days} 天？`);
  if (ex && ex.ok) { toast("租地成功"); loadLand(); }
}
async function landRenew(cx, cz) {
  const ex = await twoStep("/api/land", "renew", { cx: String(cx), cz: String(cz), days: "7" }, `确认续租区块 (${cx},${cz}) 7 天？`);
  if (ex && ex.ok) { toast("续租成功"); loadLand(); }
}
async function landAuto(cx, cz, on) {
  const ex = await twoStep("/api/land", "auto", { cx: String(cx), cz: String(cz), on: on ? "on" : "off" });
  if (ex && ex.ok) { toast("已更新自动续费"); loadLand(); }
}
async function landUnrent(cx, cz) {
  if (!confirm(`确认退租区块 (${cx},${cz})？剩余整天数 × 日租将退回公会资金池。`)) return;
  const ex = await twoStep("/api/land", "unrent", { cx: String(cx), cz: String(cz) }, "再次确认退租？");
  if (ex && ex.ok) { toast("已退租"); loadLand(); }
}
async function landTp(cx, cz) {
  const ex = await twoStep("/api/land", "tp", { cx: String(cx), cz: String(cz) }, `确认传送到区块 (${cx},${cz})？`);
  if (ex && ex.ok) toast("已传送（需游戏内在线）");
}

// ---------- 商店与市场 ----------
function specialCategory(i) {
  if (i.category === "FUNCTION") return "功能";
  if (i.category === "CONSUMABLE") return "消耗";
  return "收藏" + (i.limited ? `（限量 ${i.limited}）` : "");
}

async function loadShop() {
  const s = await api("/api/shop");
  const m = await api("/api/market");
  if (!s.ok) { toast("读取失败"); return; }
  shopData = { s, m };
  $("view-shop").innerHTML = `
    <h1 class="page-title">商店与市场</h1>
    <div class="grid-2">
      <div class="panel">
        <h2>系统商店</h2>
        <p class="muted">收购价 = 买价 × 60%。点「买 1 / 买 16」直接购买（背包满则转邮箱）。</p>
        <input id="shopSearch" class="search" placeholder="🔍 搜索商店物品…" autocomplete="off">
        <div id="shopItems"></div>
        <h2 class="mt">特殊物品</h2>
        <div id="shopSpecials"></div>
      </div>
      <div class="panel">
        <h2>玩家市场</h2>
        <p class="muted">玩家之间挂单交易（基础税 5%）。购买需你在游戏内在线。</p>
        <input id="marketSearch" class="search" placeholder="🔍 搜索物品或卖家…" autocomplete="off">
        <div id="marketList"></div>
      </div>
    </div>`;
  renderShopItems("");
  renderShopSpecials();
  renderMarket("");
  $("shopSearch").addEventListener("input", (e) => renderShopItems(e.target.value));
  $("marketSearch").addEventListener("input", (e) => renderMarket(e.target.value));
}

function renderShopItems(filter) {
  const items = (shopData.s.items || []);
  const f = (filter || "").trim().toLowerCase();
  const list = items.filter((i) => !f || i.name.toLowerCase().includes(f));
  if (!list.length) {
    $("shopItems").innerHTML = `<p class="muted">${items.length ? "没有匹配的物品。" : "商店暂无商品。"}</p>`;
    return;
  }
  const rows = list.map((i) => `<tr>
      <td>${esc(i.name)}</td><td>${money(i.buy)}</td><td>${i.sellable ? money(i.sell) : "—"}</td>
      <td><button class="btn btn-sm" data-action="shop-buy" data-mat="${esc(i.material)}" data-qty="1">买 1</button>
          <button class="btn btn-sm" data-action="shop-buy" data-mat="${esc(i.material)}" data-qty="16">买 16</button></td></tr>`).join("");
  $("shopItems").innerHTML = `<table class="wikitable"><tr><th>物品</th><th>买价</th><th>卖价</th><th></th></tr>${rows}</table>`;
}

function renderShopSpecials() {
  const rows = (shopData.s.specials || []).map((i) => `<tr>
      <td>${esc(i.name)}</td><td>${specialCategory(i)}</td><td>${money(i.price)}</td>
      <td><button class="btn btn-sm" data-action="special-buy" data-special="${esc(i.id)}">购买</button></td></tr>`).join("");
  $("shopSpecials").innerHTML = `<table class="wikitable"><tr><th>物品</th><th>类别</th><th>价格</th><th></th></tr>${rows}</table>`;
}

function renderMarket(filter) {
  const all = shopData.m.listings || [];
  const f = (filter || "").trim().toLowerCase();
  const list = all.filter((l) => !f
    || String(l.item).toLowerCase().includes(f)
    || String(l.seller || "").toLowerCase().includes(f));
  if (!list.length) {
    $("marketList").innerHTML = `<p class="muted">${all.length ? "没有匹配的挂单。" : "暂无挂单（可在游戏内 /market sell 上架）。"}</p>`;
    return;
  }
  const rows = list.map((l) => `<tr>
      <td>#${l.id}</td><td>${esc(l.item)}</td><td>×${l.qty}</td><td>${money(l.total)}</td><td>${esc(l.seller)}</td>
      <td><button class="btn btn-sm" data-action="market-buy" data-id="${l.id}">购买</button></td></tr>`).join("");
  $("marketList").innerHTML = `<table class="wikitable"><tr><th>编号</th><th>物品</th><th>数量</th><th>总价</th><th>卖家</th><th></th></tr>${rows}</table>`;
}

async function shopBuy(mat, qty) {
  qty = qty || 1;
  if (!confirm(`确认购买 ${mat} ×${qty}？`)) return;
  const ex = await api("/api/shop/buy", { method: "POST", body: { item: mat, qty: String(qty) } });
  toast(ex.ok ? "已购买，物品已发放" : ("失败：" + (ex.error || "")));
  show(currentView);
  return ex;
}
async function specialBuy(id) {
  if (!confirm("确认购买特殊物品 " + id + "？限量品售完即止。")) return;
  const ex = await api("/api/shop/buy", { method: "POST", body: { item: id, qty: "1" } });
  toast(ex.ok ? "已购买" : ("失败：" + (ex.error || "")));
  show(currentView);
  return ex;
}
async function marketBuy(id) {
  if (!confirm("确认购买挂单 #" + id + "？总价以挂单为准。")) return;
  const ex = await twoStep("/api/market", "buy", { id: String(id) }, "确认购买？");
  if (ex && ex.ok) toast("购买成功，物品已发放");
}

// ---------- 事件绑定（无内联 handler，配合严格 CSP） ----------
const ACTIONS = {
  "cancel-listing": (el) => cancelListing(Number(el.dataset.id)),
  "deposit": () => doDeposit(),
  "fee": () => doFee(),
  "kick": () => doKick(),
  "transfer": () => doTransfer(),
  "invite": () => doInvite(),
  "dissolve": () => doDissolve(),
  "land-rent": (el) => landRent(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-renew": (el) => landRenew(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-auto": (el) => landAuto(Number(el.dataset.cx), Number(el.dataset.cz), el.dataset.on === "1"),
  "land-unrent": (el) => landUnrent(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-tp": (el) => landTp(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-center": (el) => centerOnChunk(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-locate": () => landLocate(),
  "land-zoom-in": () => mapZoom(1.25),
  "land-zoom-out": () => mapZoom(1 / 1.25),
  "land-reset": () => mapReset(),
  "shop-buy": (el) => shopBuy(el.dataset.mat, Number(el.dataset.qty)),
  "special-buy": (el) => specialBuy(el.dataset.special),
  "market-buy": (el) => marketBuy(Number(el.dataset.id))
};

document.addEventListener("click", (ev) => {
  const nav = ev.target.closest("[data-view]");
  if (nav) {
    ev.preventDefault();
    if (nav.closest("#sidebar") && $("app").hidden) return;
    show(nav.dataset.view);
    return;
  }
  const el = ev.target.closest("[data-action]");
  if (!el) return;
  const fn = ACTIONS[el.dataset.action];
  if (!fn) return;
  ev.preventDefault();
  fn(el);
});

window.addEventListener("mouseup", () => {
  if (!mapView.drag) return;
  mapView.drag = false;
  const vp = $("mapViewport");
  if (vp) vp.classList.remove("grabbing");
});

$("btn-login").addEventListener("click", login);
$("btn-logout").addEventListener("click", logout);
$("token").addEventListener("keydown", (e) => {
  if (e.key === "Enter") login();
});
