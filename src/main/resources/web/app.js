"use strict";

/* ============================================================
 * McAgora 网页控制台
 * 约束：CSP style-src 'self'（禁止内联样式/脚本），全部交互走 data-action 委托。
 * 动态宽度/背景一律用 el.style 由 JS 设置，不写 style="" 属性。
 * ============================================================ */

const VERSION = "v0.7.0-SNAPSHOT";

// ---------- 基础工具 ----------
let csrf = "";
let CURRENT = "overview";
let me = { name: "", balance: 0 };
const state = { overview: null, guild: null, land: null, shop: null, daily: null, mail: null };

const $ = (id) => document.getElementById(id);
const esc = (s) => String(s == null ? "" : s).replace(/[&<>"']/g, (c) => ({
  "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
}[c]));
const money = (c) => {
  const n = Number(c || 0) / 100;
  return n.toLocaleString("zh-CN", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
};
const num = (v, d) => { const n = Number(String(v == null ? "" : v).trim()); return Number.isFinite(n) ? n : d; };
const pct = (a, b) => (b > 0 ? Math.max(0, Math.min(100, (a / b) * 100)) : 0);

function toast(m, type) {
  const t = $("toast");
  t.className = "toast" + (type ? " " + type : "");
  t.textContent = m;
  t.hidden = false;
  clearTimeout(toast._t);
  toast._t = setTimeout(() => { t.hidden = true; }, 3600);
}

async function api(path, opts = {}) {
  const method = opts.method || "GET";
  const headers = { "Content-Type": "application/json", ...(opts.headers || {}) };
  if (csrf && method !== "GET") headers["X-CSRF-Token"] = csrf;
  const r = await fetch(path, {
    headers, method,
    body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined
  });
  const j = await r.json().catch(() => ({ ok: false, error: "bad-json" }));
  if (!r.ok) j.httpStatus = r.status;
  return j;
}

// 相对日期：ISO 日期键（2026-12-31）→ 剩余天数
function daysLeft(iso) {
  if (!iso) return null;
  const p = String(iso).split("-").map(Number);
  if (p.length !== 3 || !p[0]) return null;
  const target = Date.UTC(p[0], p[1] - 1, p[2]);
  const now = new Date();
  const today = Date.UTC(now.getFullYear(), now.getMonth(), now.getDate());
  return Math.round((target - today) / 86400000);
}
function relDay(iso) {
  const d = daysLeft(iso);
  if (d === null) return esc(iso || "?");
  if (d < 0) return `<span class="badge badge-danger">已过期 ${-d} 天</span>`;
  if (d === 0) return `<span class="badge badge-warn">今天到期</span>`;
  return `<span class="badge ${d <= 3 ? "badge-warn" : "badge-muted"}">还剩 ${d} 天</span>`;
}
function fmtTime(ms) {
  if (!ms) return "—";
  try { return new Date(Number(ms)).toLocaleString("zh-CN", { hour12: false, timeZone: me.timezone }); } catch (e) { return "—"; }
}
function stateBadge(s) {
  if (s === "ACTIVE") return `<span class="badge badge-ok">正常</span>`;
  if (s === "GRACE") return `<span class="badge badge-warn">宽限</span>`;
  return `<span class="badge badge-muted">${esc(s || "?")}</span>`;
}
const REASON = {
  SHOP: "商店购买", MARKET_PURCHASE: "市场购买", MARKET_RETURN: "市场退回",
  MARKET_LIST_FAIL: "上架退回", TRADE_RETURN: "交易退回", "SHOP/SPECIAL": "特殊物品购买", "SHOP/SPECIAL_GIVE": "特殊物品发放"
};
const reasonText = (r) => REASON[r] || esc(r || "?");

// 动态样式（避免内联 style 触发 CSP）
function applyDynamics(root) {
  (root || document).querySelectorAll("[data-pct]").forEach((el) => {
    const p = Math.max(0, Math.min(100, num(el.dataset.pct, 0)));
    if (el.classList.contains("donut")) {
      el.style.background = "conic-gradient(#2f7a4f " + (p * 3.6) + "deg, #e3e8ee 0deg)";
    } else {
      el.style.width = p + "%";
    }
  });
}

// ---------- 视图容器 ----------
function setView(html) {
  const root = $("viewRoot");
  root.innerHTML = html;
  applyDynamics(root);
}
function loading(text) {
  return `<div class="panel"><div class="muted">${esc(text || "加载中…")}</div></div>`;
}
function emptyState(ico, title, desc) {
  return `<div class="empty"><span class="ico">${ico || "○"}</span><p><b>${esc(title)}</b></p><p>${esc(desc || "")}</p></div>`;
}

/* ============================================================
 * 弹窗系统
 * ============================================================ */
function overlay(innerHtml, onClose) {
  const root = $("modalRoot");
  const ov = document.createElement("div");
  ov.className = "modal-overlay";
  ov.innerHTML = innerHtml;
  root.appendChild(ov);
  const close = (val) => {
    ov.remove();
    document.removeEventListener("keydown", onKey);
    if (onClose) onClose(val);
  };
  const onKey = (e) => { if (e.key === "Escape") close(null); };
  document.addEventListener("keydown", onKey);
  ov.addEventListener("click", (e) => { if (e.target === ov) close(null); });
  return { ov, close };
}

// 确认弹窗 → Promise<boolean>
function confirmModal(opts) {
  const o = opts || {};
  return new Promise((resolve) => {
    const { ov, close } = overlay(`
      <div class="modal ${o.danger ? "danger" : ""}" role="dialog" aria-modal="true">
        <h3>${esc(o.title || "请确认")}</h3>
        <p class="modal-text">${esc(o.body || "确定执行此操作？")}</p>
        <div class="modal-actions">
          <button class="btn" data-m="cancel">取消</button>
          <button class="btn ${o.danger ? "btn-danger" : "btn-primary"}" data-m="ok">${esc(o.confirmText || "确定")}</button>
        </div>
      </div>`, (v) => resolve(!!v));
    ov.querySelector('[data-m="cancel"]').addEventListener("click", () => close(false));
    ov.querySelector('[data-m="ok"]').addEventListener("click", () => close(true));
    const b = ov.querySelector('[data-m="ok"]'); if (b) b.focus();
  });
}

// 表单弹窗 → Promise<values|null>
function formModal(opts) {
  const o = opts || {};
  return new Promise((resolve) => {
    const fields = o.fields || [];
    const html = fields.map((f) => `
      <label class="field">
        <span>${esc(f.label || f.key)}</span>
        ${f.type === "select"
          ? `<select data-field="${esc(f.key)}">${(f.options || []).map((op) =>
              `<option value="${esc(op.value)}"${String(op.value) === String(f.value) ? " selected" : ""}>${esc(op.label)}</option>`).join("")}</select>`
          : `<input data-field="${esc(f.key)}" type="${esc(f.type || "text")}" inputmode="${esc(f.inputmode || "text")}" placeholder="${esc(f.placeholder || "")}" value="${esc(f.value == null ? "" : f.value)}">`}
        ${f.hint ? `<small class="muted">${esc(f.hint)}</small>` : ""}
      </label>`).join("");
    const { ov, close } = overlay(`
      <div class="modal" role="dialog" aria-modal="true">
        <h3>${esc(o.title || "请填写")}</h3>
        ${o.desc ? `<p class="modal-text">${esc(o.desc)}</p>` : ""}
        <div class="modal-body">${html}</div>
        <div class="modal-actions">
          <button class="btn" data-m="cancel">取消</button>
          <button class="btn btn-primary" data-m="ok">${esc(o.submitText || "确定")}</button>
        </div>
      </div>`, (v) => resolve(v));
    ov.querySelector('[data-m="cancel"]').addEventListener("click", () => close(null));
    ov.querySelector('[data-m="ok"]').addEventListener("click", () => {
      const vals = {};
      ov.querySelectorAll("[data-field]").forEach((el) => { vals[el.dataset.field] = el.value.trim(); });
      close(vals);
    });
    const first = ov.querySelector("input,select"); if (first) first.focus();
  });
}

function infoModal(title, html) {
  const { ov, close } = overlay(`
    <div class="modal" role="dialog" aria-modal="true">
      <h3>${esc(title)}</h3>
      <div class="modal-body">${html}</div>
      <div class="modal-actions"><button class="btn btn-primary" data-m="ok">知道了</button></div>
    </div>`);
  ov.querySelector('[data-m="ok"]').addEventListener("click", () => close(true));
}

function openHelp() {
  infoModal("帮助 · 玩法与命令速查", `
    <div class="help-section"><h4>公会</h4>
      <p>一人一会；干部可邀请/踢普通成员，会长可改抽成、升降职、转让、解散。</p>
      <p>资金池：存入即属公会、不可提取，用于付租金；交易抽成入池（干部 0.2% / 成员 0.5%，会长免收，上限 5%）。</p>
      <p class="muted">命令：<span class="kbd">/guild</span> 面板 · <span class="kbd">/guild deposit</span> 存入 · <span class="kbd">/guild chat</span> 公会频道</p>
    </div>
    <div class="help-section"><h4>领地</h4>
      <p>主世界按 16×16 区块租地，数量不限；普通 5/天，高级 15/天（高级仅会长/干部可进/交互）。</p>
      <p>仅会长/干部可租/续/自动续费/退租。出生点 16 格禁破坏、128 格禁租。到期宽限 3 天，释放只删租约、容器物品保留。</p>
      <p class="muted">命令：<span class="kbd">/land</span> · <span class="kbd">/land rent</span> · <span class="kbd">/land map</span> · <span class="kbd">/land tp</span></p>
    </div>
    <div class="help-section"><h4>商店 / 市场</h4>
      <p>系统商店买价固定、收购价约 60%（金币/特殊物品不可卖回）。玩家市场挂单免费、10 单/人、48 小时有效。</p>
      <p>成交按全额 5% 基础税 + 公会抽成（合计最高 10%）。购买/卖出/上架涉及背包，需你在游戏内在线。</p>
      <p class="muted">命令：<span class="kbd">/shop buy</span> · <span class="kbd">/market sell</span> · <span class="kbd">/mail claim all</span></p>
    </div>
    <div class="help-section"><h4>日常</h4>
      <p>每日 3 个任务（采集/击杀/交易），全部完成额外 +50；每日签到 20（连签第 7 天 100）；在线每 30 分钟 10，日上限 80。</p>
      <p class="muted">命令：<span class="kbd">/checkin</span> · <span class="kbd">/tasks</span></p>
    </div>
    <div class="help-section"><h4>安全提示</h4>
      <p>令牌只在游戏内 <span class="kbd">/web token</span> 生成、明文只显示一次，请勿外传截图；公网访问请用 HTTPS。</p>
    </div>`);
}

function openOnboarding() {
  try { if (localStorage.getItem("mcagora_onboarded") === "1") return; } catch (e) { /* ignore */ }
  const { ov, close } = overlay(`
    <div class="modal" role="dialog" aria-modal="true">
      <h3>欢迎来到 McAgora 网页控制台 👋</h3>
      <ol class="steps">
        <li><b>看资产</b>：总览页展示余额、公会资金、领地、挂单、任务与签到。</li>
        <li><b>打理领地</b>：领地页可拖拽/缩放区块地图，点空区块租地、点自家区块续租/传送。</li>
        <li><b>买卖</b>：商店与市场页可购买；在线时还能从背包卖出/上架。</li>
        <li><b>领奖励</b>：日常页签到、看任务进度；邮箱页领取离线物品。</li>
      </ol>
      <p class="muted">提交前请核对数量与费用；涉及背包的操作需要你在游戏内在线。</p>
      <div class="modal-actions"><button class="btn btn-primary" data-m="ok">开始使用</button></div>
    </div>`, () => {
      try { localStorage.setItem("mcagora_onboarded", "1"); } catch (e) { /* ignore */ }
    });
  ov.querySelector('[data-m="ok"]').addEventListener("click", () => close(true));
}

/* ============================================================
 * 登录 / 登出
 * ============================================================ */
async function login() {
  const token = $("token").value.trim();
  if (!token) { $("loginErr").textContent = "请先输入令牌。"; return; }
  $("loginErr").textContent = "";
  try {
    const r = await fetch("/api/login", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ token })
    });
    const j = await r.json().catch(() => ({ ok: false }));
    if (r.status === 429) { $("loginErr").textContent = "尝试次数过多，已锁定，请稍后再试。"; return; }
    if (!j.ok) { $("loginErr").textContent = "令牌无效或已过期。"; return; }
    csrf = j.csrf || "";
    try { sessionStorage.setItem("mcagora_csrf", csrf); } catch (e) { /* ignore */ }
    enterApp(j.name || "?");
  } catch (e) {
    $("loginErr").textContent = "无法连接服务器：" + e;
  }
}

function enterApp(name) {
  me.name = name;
  $("login").hidden = true;
  $("app").hidden = false;
  $("sidebar").hidden = false;
  $("btn-help").hidden = false;
  $("who").textContent = "你好，" + name;
  const av = $("avatar");
  av.onerror = () => { av.style.visibility = "hidden"; };
  av.style.visibility = "visible";
  av.src = "https://mc-heads.net/avatar/" + encodeURIComponent(name) + "/36";
  const view = location.hash.slice(1);
  show(["guild", "land", "shop", "daily", "mail"].includes(view) ? view : "overview");
  if (view) history.replaceState(null, "", location.pathname);
  openOnboarding();
}

async function logout() {
  try { await api("/api/logout", { method: "POST" }); } catch (e) { /* ignore */ }
  try { sessionStorage.removeItem("mcagora_csrf"); } catch (e) { /* ignore */ }
  location.reload();
}

// ---------- 两步确认 ----------
async function twoStep(base, action, body, confirmText, opts) {
  const pv = await api(base + "/preview", { method: "POST", body: Object.assign({ action }, body) });
  if (!pv.ok) { toast("预览失败：" + (pv.error || ""), "error"); return null; }
  const ok = await confirmModal({
    title: (opts && opts.title) || "确认操作",
    body: pv.preview || confirmText || ("确认执行 " + action + "？"),
    confirmText: (opts && opts.confirmText) || "确认执行",
    danger: !!(opts && opts.danger)
  });
  if (!ok) return null;
  const ex = await api(base + "/execute", {
    method: "POST", body: Object.assign({ action, confirmToken: pv.confirmToken }, body)
  });
  if (ex.ok) toast("操作成功", "success"); else toast("失败：" + (ex.error || ""), "error");
  return ex;
}

function refreshBalance(balance) {
  if (typeof balance === "number") me.balance = balance;
  $("balance").textContent = money(me.balance) + " 金币";
}

/* ============================================================
 * 视图切换
 * ============================================================ */
function show(v) {
  CURRENT = v;
  document.querySelectorAll("#nav [data-view]").forEach((a) => {
    a.classList.toggle("active", a.dataset.view === v);
  });
  if (v === "overview") renderOverview();
  else if (v === "guild") renderGuild();
  else if (v === "land") renderLand();
  else if (v === "shop") renderShop();
  else if (v === "daily") renderDaily();
  else if (v === "mail") renderMail();
}

/* ============================================================
 * 总览
 * ============================================================ */
async function renderOverview() {
  setView(loading("加载总览…"));
  const [d, summary] = await Promise.all([api("/api/overview"), api("/api/summary")]);
  if (summary.ok) {
    d.balance = summary.availableCents;
    me.timezone = summary.timezone;
  }
  if (!d.ok) { setView(`<h1 class="page-title">总览</h1>${emptyState("⚠", "读取失败", d.error || "")}`); return; }
  state.overview = d;
  me.balance = d.balance || 0;
  refreshBalance(d.balance || 0);
  $("guildTag").textContent = d.guild ? (d.guild.name + " [" + d.guild.tag + "] · " + roleText(d.guild.role)) : "未加入公会";

  const task = d.taskSummary || { done: 0, total: 0, bonus: 0 };
  const taskPct = pct(task.done, task.total || 1);
  const daily = d.daily || {};
  const soonest = d.landSoonestExpiry ? relDay(d.landSoonestExpiry) : `<span class="faint">暂无领地</span>`;

  const cards = `
    <div class="cards">
      <div class="stat-card accent">
        <div class="stat-label">可用余额</div>
        <div class="stat-value">${money(d.balance)} <span class="faint">金币</span></div>
        <div class="stat-sub">冻结：${summary.ok ? money(summary.frozenCents) + " 金币" : "读取失败"}</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">公会资金</div>
        <div class="stat-value">${d.guild ? money(d.guild.fund) : "—"}</div>
        <div class="stat-sub">${d.guild ? esc(d.guild.name) + " · " + roleText(d.guild.role) : "未加入公会"}</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">领地</div>
        <div class="stat-value">${d.landCount || 0} <span class="faint">块</span></div>
        <div class="stat-sub">${soonest}</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">今日任务</div>
        <div class="row">
          <div class="donut" data-donut data-pct="${taskPct}"><b>${task.done}/${task.total}</b></div>
          <div><div class="stat-value">${task.done}/${task.total}</div><div class="stat-sub">全完成 +${money(task.bonus)}</div></div>
        </div>
      </div>
    </div>`;

  const status = `
    <div class="panel">
      <h2>今日状态</h2>
      <div class="row">
        <span class="pill">✉ 邮箱 ${d.mailCount || 0} 件</span>
        <span class="pill">${daily.checkedIn ? "✓ 已签到" : "○ 未签到"}${daily.streak ? " · 连签 " + daily.streak + " 天" : ""}</span>
        <span class="pill">⏱ 在线奖励已获 ${daily.onlineRewardPaid || 0} 次</span>
        <span class="pill">👥 公会成员 ${d.memberCount || 0}</span>
      </div>
    </div>`;

  // 上手清单
  const todo = [];
  if (!d.guild) todo.push(["加入或创建一个公会（游戏内 /guild，或让管理员 /gadmin create）", null]);
  if (d.guild && (d.landCount || 0) === 0) todo.push(["租下你的第一块领地", "land"]);
  if ((d.mailCount || 0) > 0) todo.push(["领取邮箱里的 " + d.mailCount + " 件物品", "mail"]);
  if ((task.done || 0) < (task.total || 0)) todo.push(["完成今日任务赚取金币", "daily"]);
  const allDone = todo.length === 0;
  const checklist = `
    <div class="panel">
      <h2>上手清单</h2>
      <ul class="checklist">
        ${allDone ? `<li class="done"><span class="ck">✓</span><span class="txt">一切就绪！去逛逛市场或打理你的领地吧。</span></li>` : ""}
        ${todo.map(([txt, view]) => `<li>
            <span class="ck">○</span>
            <span class="txt">${esc(txt)}</span>
            ${view ? `<span class="flex-spacer"></span><button class="btn btn-sm" data-view="${view}">前往</button>` : ""}
          </li>`).join("")}
      </ul>
    </div>`;

  const lands = (d.lands || []).map((l) => `<tr>
      <td class="mono">(${l.cx},${l.cz})</td>
      <td>${l.tier === "PREMIUM" ? '<span class="badge badge-warn">高级</span>' : '<span class="badge badge-muted">普通</span>'}</td>
      <td>${stateBadge(l.state)}</td>
      <td>${esc(l.paidUntil)} ${relDay(l.paidUntil)}</td>
      <td>${l.autoRenew ? "自动" : "手动"}</td></tr>`).join("");
  const listings = (d.listings || []).map((l) => `<tr>
      <td class="mono">#${l.id}</td><td>${esc(l.item)}</td><td class="num">×${l.qty}</td>
      <td class="num">${money(l.unitPrice)}/件</td>
      <td><button class="btn btn-sm btn-danger" data-action="cancel-listing" data-id="${l.id}">取消</button></td></tr>`).join("");

  setView(`
    <h1 class="page-title">总览</h1>
    ${cards}
    ${status}
    ${checklist}
    <div class="panel"><h2>领地与租约</h2>
      ${(d.lands && d.lands.length)
        ? `<div class="table-wrap"><table class="wikitable"><thead><tr><th>区块</th><th>等级</th><th>状态</th><th>付至</th><th>续费</th></tr></thead><tbody>${lands}</tbody></table></div>`
        : emptyState("▦", "公会暂无领地", "去领地页点击空置区块租地。")}
    </div>
    <div class="panel"><h2>我的挂单</h2>
      ${(d.listings && d.listings.length)
        ? `<div class="table-wrap"><table class="wikitable"><thead><tr><th>编号</th><th>物品</th><th>数量</th><th>单价</th><th></th></tr></thead><tbody>${listings}</tbody></table></div>`
        : emptyState("🛒", "暂无挂单", "可在商店与市场页从背包上架，或在游戏内 /market sell。")}
    </div>`);
}

const roleText = (r) => r === "LEADER" ? "会长" : r === "OFFICER" ? "干部" : r === "MEMBER" ? "成员" : (r || "?");

/* ============================================================
 * 公会
 * ============================================================ */
async function renderGuild() {
  setView(loading("加载公会…"));
  const d = await api("/api/guild");
  if (!d.ok) { setView(`<h1 class="page-title">公会</h1>${emptyState("⚠", "读取失败", d.error || "")}`); return; }
  state.guild = d;
  if (!d.guild) {
    setView(`<h1 class="page-title">公会</h1>
      <div class="panel">${emptyState("⚔", "你还没有公会", "公会由管理员创建，或接受会长/干部的邀请。游戏内可用 /guild 查看面板。")}</div>`);
    return;
  }
  const g = d.guild;
  const my = g.role;
  const isLeader = my === "LEADER";
  const isOfficer = my === "OFFICER";

  const memberRows = (d.members || []).map((m) => {
    const actions = [];
    if (isLeader && m.role === "MEMBER") actions.push(`<button class="btn btn-sm" data-action="guild-promote" data-player="${esc(m.name)}">升职</button>`);
    if (isLeader && m.role === "OFFICER") actions.push(`<button class="btn btn-sm" data-action="guild-demote" data-player="${esc(m.name)}">降职</button>`);
    if (isLeader && m.role !== "LEADER") actions.push(`<button class="btn btn-sm" data-action="guild-transfer" data-player="${esc(m.name)}">转让</button>`);
    if ((isLeader && m.role !== "LEADER") || (isOfficer && m.role === "MEMBER"))
      actions.push(`<button class="btn btn-sm btn-danger" data-action="guild-kick" data-player="${esc(m.name)}">踢出</button>`);
    return `<tr>
      <td>${m.role === "LEADER" ? "👑 " : ""}${esc(m.name)}</td>
      <td><span class="badge ${m.role === "LEADER" ? "badge-ok" : m.role === "OFFICER" ? "badge-warn" : "badge-muted"}">${esc(m.roleText || roleText(m.role))}</span></td>
      <td><span class="dot ${m.online ? "on" : ""}"></span>${m.online ? "在线" : "离线"}</td>
      <td class="faint">${fmtTime(m.joinedAt)}</td>
      <td>${actions.join(" ") || '<span class="faint">—</span>'}</td>
    </tr>`;
  }).join("");

  const feeForm = isLeader ? `
    <div class="panel"><h2>抽成设置</h2>
      <p class="muted">交易抽成费率（0~5%，会长免收；合计受 5% 上限约束）。</p>
      <div class="row">
        <label class="field"><span>干部抽成 (%)</span><input id="feeOfficer" type="number" step="0.1" min="0" max="5" value="${(g.officerFeePermille / 10).toFixed(1)}"></label>
        <label class="field"><span>成员抽成 (%)</span><input id="feeMember" type="number" step="0.1" min="0" max="5" value="${(g.memberFeePermille / 10).toFixed(1)}"></label>
        <button class="btn btn-primary" data-action="guild-fee">保存抽成</button>
      </div>
    </div>` : "";

  const inviteForm = (isLeader || isOfficer) ? `
    <div class="panel"><h2>邀请成员</h2>
      <div class="row">
        <input id="invName" placeholder="玩家名">
        <button class="btn btn-accent" data-action="guild-invite">发出邀请</button>
      </div>
      <p class="muted">邀请 5 分钟过期。</p>
    </div>` : "";

  const danger = isLeader ? `
    <div class="panel"><h2>危险操作</h2>
      <p class="muted">解散公会将退还会长资金池、收回领地（容器物品保留），不可逆。</p>
      <div class="row"><button class="btn btn-danger" data-action="guild-dissolve">解散公会</button></div>
    </div>` : (my === "MEMBER" || my === "OFFICER") ? `
    <div class="panel"><h2>退出公会</h2>
      <p class="muted">会长需先转让后才能退出。</p>
      <div class="row"><button class="btn btn-danger" data-action="guild-leave">退出公会</button></div>
    </div>` : "";

  setView(`
    <h1 class="page-title">公会</h1>
    <div class="panel">
      <h2>${esc(g.name)} <span class="faint">[${esc(g.tag)}]</span></h2>
      <div class="row">
        <span class="pill">资金池 ${money(g.fund)} 金币</span>
        <span class="pill">成员 ${g.memberCount}/${g.memberLimit}</span>
        <span class="pill">干部上限 ${g.officerLimit}</span>
        <span class="pill">我的职位 ${esc(roleText(my))}</span>
      </div>
      <h2 class="mt">存入资金池</h2>
      <p class="muted">存入即属公会、不可提取，用于支付领地租金。</p>
      <div class="row">
        <input id="depAmt" placeholder="金额，如 50.00" inputmode="decimal">
        <button class="btn btn-sm" data-action="guild-deposit-quick" data-amt="10">10</button>
        <button class="btn btn-sm" data-action="guild-deposit-quick" data-amt="50">50</button>
        <button class="btn btn-sm" data-action="guild-deposit-quick" data-amt="100">100</button>
        <button class="btn btn-primary" data-action="guild-deposit">存入</button>
      </div>
    </div>
    ${feeForm}
    ${inviteForm}
    <div class="panel"><h2>成员列表</h2>
      <div class="table-wrap"><table class="wikitable"><thead>
        <tr><th>成员</th><th>职位</th><th>状态</th><th>入会时间</th><th>操作</th></tr>
      </thead><tbody>${memberRows || `<tr><td colspan="5" class="muted">暂无成员</td></tr>`}</tbody></table></div>
    </div>
    ${danger}`);
}

/* ============================================================
 * 领地（无限区块地图）
 * ============================================================ */
const FALLBACK_AVATAR = "data:image/svg+xml;utf8," + encodeURIComponent(
  "<svg xmlns='http://www.w3.org/2000/svg' width='32' height='32'>" +
  "<rect width='32' height='32' fill='#8b5a2b'/>" +
  "<rect x='5' y='9' width='7' height='7' fill='#ffffff'/><rect x='20' y='9' width='7' height='7' fill='#ffffff'/>" +
  "<rect x='6' y='10' width='4' height='4' fill='#333333'/><rect x='21' y='10' width='4' height='4' fill='#333333'/>" +
  "<rect x='10' y='22' width='12' height='3' fill='#5c3a1a'/></svg>");
const FALLBACK_IMG = new Image();
FALLBACK_IMG.src = FALLBACK_AVATAR;
let avatarImg = null;
let landData = null;
let landClaims = new Map();
let mapView = {
  cx: 0.5, cz: 0.5, zoom: 22, W: 800, H: 560, dpr: 1,
  drag: false, moved: false, sx: 0, sy: 0, cx0: 0, cz0: 0
};

function claimColor(p) {
  if (!p) return "#d9ecd9";
  if (p.mine) {
    if (p.tier === "PREMIUM") return "#d9c2ec";
    return p.state === "GRACE" ? "#f0d6b0" : "#b9d4ef";
  }
  return p.state === "GRACE" ? "#f0d6b0" : "#c6ccd2";
}

async function renderLand() {
  setView(loading("加载领地数据…"));
  const d = await api("/api/land");
  if (!d.ok) { setView(`<h1 class="page-title">领地</h1>${emptyState("⚠", "读取失败", d.error || "")}`); return; }
  state.land = d;
  landData = d;
  landClaims = new Map();
  for (const p of (d.claims || [])) landClaims.set(p.cx + "," + p.cz, p);
  const cfg = d.config || {};
  const normal = money(cfg.normalRent), premium = money(cfg.premiumRent);
  const mine = (d.claims || []).filter((p) => p.mine);
  const mineRows = mine.length ? mine.map((p) => `<tr>
      <td class="mono">(${p.cx},${p.cz})</td>
      <td>${p.tier === "PREMIUM" ? '<span class="badge badge-warn">高级</span>' : '<span class="badge badge-muted">普通</span>'}</td>
      <td>${stateBadge(p.state)}</td>
      <td>${esc(p.paidUntil || "?")} ${relDay(p.paidUntil)}</td>
      <td>${p.autoRenew ? "自动" : "手动"}</td>
      <td><button class="btn btn-sm" data-action="land-center" data-cx="${p.cx}" data-cz="${p.cz}">定位</button></td>
    </tr>`).join("") : `<tr><td colspan="6" class="muted">公会暂无领地，点击地图上的空置区块即可租地。</td></tr>`;

  setView(`
    <h1 class="page-title">领地</h1>
    <div class="panel">
      <div class="map-toolbar">
        <button class="btn btn-primary" data-action="land-locate">📍 定位到我的位置</button>
        <button class="btn" data-action="land-zoom-in" title="放大">＋</button>
        <button class="btn" data-action="land-zoom-out" title="缩小">－</button>
        <button class="btn" data-action="land-reset">重置视角</button>
        <span class="map-coord" id="mapCoord">坐标：—</span>
      </div>
      <div class="legend">
        <span><i class="lg-empty"></i>空置</span>
        <span><i class="lg-mine"></i>自家</span>
        <span><i class="lg-premium"></i>自家高级</span>
        <span><i class="lg-grace"></i>宽限</span>
        <span><i class="lg-other"></i>他公会</span>
        <span class="faint">双圈=出生点 16 保护 / 128 禁租 · 拖拽平移 · 滚轮缩放 · 点击区块查看/租地</span>
      </div>
      <div class="row">
        <span class="pill">普通 ${normal}/天</span>
        <span class="pill">高级 ${premium}/天</span>
        <span class="faint">会长/干部可租 · 上限：普通 ${(cfg.maxNormalPerGuild || 0) > 0 ? cfg.maxNormalPerGuild : "不限"} / 高级 ${(cfg.maxPremiumPerGuild || 0) > 0 ? cfg.maxPremiumPerGuild : "不限"}</span>
      </div>
      <div class="map-viewport" id="mapViewport"><canvas id="landCanvas"></canvas></div>
    </div>
    <div class="panel" id="plotPanel"><p class="muted">点击地图上的区块查看详情或租地。</p></div>
    <div class="panel"><h2>我的领地</h2>
      <div class="table-wrap"><table class="wikitable"><thead><tr><th>区块</th><th>等级</th><th>状态</th><th>付至</th><th>续费</th><th></th></tr></thead><tbody>${mineRows}</tbody></table></div>
    </div>`);

  resizeCanvas();
  loadAvatar(d.player);
  if (d.player && d.player.inWorld && Number.isFinite(d.player.cx)) {
    mapView.cx = d.player.cx + 0.5; mapView.cz = d.player.cz + 0.5;
  } else if (mine.length) {
    mapView.cx = mine[0].cx + 0.5; mapView.cz = mine[0].cz + 0.5;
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
  ctx.fillStyle = "#e8ede8"; ctx.fillRect(0, 0, W, H);
  const cx0 = Math.floor(mapView.cx - (W / 2) / zoom) - 1;
  const cx1 = Math.ceil(mapView.cx + (W / 2) / zoom) + 1;
  const cz0 = Math.floor(mapView.cz - (H / 2) / zoom) - 1;
  const cz1 = Math.ceil(mapView.cz + (H / 2) / zoom) + 1;
  const maxCells = 20000;
  const cells = (cx1 - cx0 + 1) * (cz1 - cz0 + 1);
  if (cells <= maxCells) {
    for (let cz = cz0; cz <= cz1; cz++) {
      for (let cx = cx0; cx <= cx1; cx++) {
        const p = landClaims.get(cx + "," + cz);
        const s = chunkScreen(cx, cz);
        ctx.fillStyle = claimColor(p);
        ctx.fillRect(s[0], s[1], zoom + 0.5, zoom + 0.5);
      }
    }
    if (zoom >= 10) {
      ctx.strokeStyle = "rgba(0,0,0,0.06)"; ctx.lineWidth = 1;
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
    for (const p of landClaims.values()) {
      const s = chunkScreen(p.cx, p.cz);
      if (s[0] + zoom < 0 || s[1] + zoom < 0 || s[0] > W || s[1] > H) continue;
      ctx.fillStyle = claimColor(p);
      ctx.fillRect(s[0], s[1], zoom + 0.5, zoom + 0.5);
    }
  }
  drawSpawnCircles(ctx);
  drawPlayerMarker(ctx);
}
function drawSpawnCircles(ctx) {
  const sp = landData && landData.spawn;
  if (!sp || !Number.isFinite(sp.x)) return;
  const s = chunkScreen(sp.x / 16, sp.z / 16);
  const rings = [
    { r: sp.protectRadius, color: "rgba(179,36,36,0.85)", fill: "rgba(179,36,36,0.08)" },
    { r: sp.rentRadius, color: "rgba(51,102,204,0.75)", fill: "rgba(51,102,204,0.05)" }
  ];
  for (const ring of rings) {
    if (!(ring.r > 0)) continue;
    const rp = (ring.r / 16) * mapView.zoom;
    ctx.beginPath(); ctx.arc(s[0], s[1], rp, 0, Math.PI * 2);
    ctx.fillStyle = ring.fill; ctx.fill();
    ctx.strokeStyle = ring.color; ctx.lineWidth = 1.5; ctx.stroke();
  }
}
function drawPlayerMarker(ctx) {
  const pl = landData && landData.player;
  if (!pl || !pl.inWorld || !Number.isFinite(pl.x)) return;
  const s = chunkScreen(pl.x / 16, pl.z / 16);
  const img = avatarImg || FALLBACK_IMG;
  const sz = 26;
  ctx.save();
  ctx.strokeStyle = "#3366cc"; ctx.lineWidth = 2; ctx.fillStyle = "#ffffff";
  ctx.fillRect(s[0] - sz / 2 - 1, s[1] - sz / 2 - 1, sz + 2, sz + 2);
  ctx.strokeRect(s[0] - sz / 2 - 1, s[1] - sz / 2 - 1, sz + 2, sz + 2);
  try { ctx.drawImage(img, s[0] - sz / 2, s[1] - sz / 2, sz, sz); }
  catch (e) { ctx.fillStyle = "#8b5a2b"; ctx.fillRect(s[0] - sz / 2, s[1] - sz / 2, sz, sz); }
  ctx.fillStyle = "#3366cc";
  const label = pl.name || "你";
  ctx.font = "11px sans-serif";
  const w = ctx.measureText(label).width + 8;
  ctx.fillRect(s[0] - w / 2, s[1] + sz / 2 + 2, w, 14);
  ctx.fillStyle = "#fff";
  ctx.fillText(label, s[0] - w / 2 + 4, s[1] + sz / 2 + 12);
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
function centerOnChunk(cx, cz) { mapView.cx = cx + 0.5; mapView.cz = cz + 0.5; drawMap(); }
function centerOnPlayer() {
  const pl = landData && landData.player;
  if (pl && pl.inWorld && Number.isFinite(pl.x)) { mapView.cx = pl.x / 16; mapView.cz = pl.z / 16; drawMap(); }
}
function landLocate() {
  const pl = landData && landData.player;
  if (pl && pl.inWorld && Number.isFinite(pl.x)) { centerOnPlayer(); toast("已定位到你的位置 (" + pl.cx + ", " + pl.cz + ")", "info"); return; }
  const mine = (landData.claims || []).find((q) => q.mine);
  if (mine) { centerOnChunk(mine.cx, mine.cz); toast("你当前不在主世界，已定位到你的领地", "info"); return; }
  toast("你当前不在主世界，也没有领地；可到空置区块租地。", "info");
}
function mapZoom(factor) { zoomAt(mapView.W / 2, mapView.H / 2, factor); }
function mapReset() {
  mapView.zoom = 22;
  const pl = landData && landData.player;
  if (pl && pl.inWorld && Number.isFinite(pl.x)) centerOnPlayer(); else centerOnChunk(0, 0);
}
function updateCoordReadout(cx, cz) {
  const read = $("mapCoord");
  if (!read) return;
  const p = landClaims.get(cx + "," + cz);
  const wx0 = cx * 16, wz0 = cz * 16;
  const status = p ? (p.tag || "?") + " · " + (p.tier === "PREMIUM" ? "高级" : "普通") + " · " + p.state : "空置可租";
  read.textContent = "区块 (" + cx + ", " + cz + ") · 世界 X " + wx0 + "~" + (wx0 + 15) + " · Z " + wz0 + "~" + (wz0 + 15) + " · " + status;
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
      mapView.cx = mapView.cx0 - dx; mapView.cz = mapView.cz0 - dz;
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
  if (!window.__mapResizeBound) {
    window.__mapResizeBound = true;
    window.addEventListener("resize", () => { if (CURRENT === "land") { resizeCanvas(); drawMap(); } });
  }
}
function pickChunk(cx, cz) {
  const p = landClaims.get(cx + "," + cz);
  const panel = $("plotPanel");
  if (!panel) return;
  const wx0 = cx * 16, wz0 = cz * 16;
  const coordLine = `<p class="muted mono">区块 (${cx}, ${cz}) · 世界 X ${wx0}~${wx0 + 15} · Z ${wz0}~${wz0 + 15}</p>`;
  updateCoordReadout(cx, cz);
  const cfg = (landData && landData.config) || {};
  if (p) {
    const tierText = p.tier === "PREMIUM" ? "高级（仅会长/干部可进入）" : "普通（本会成员可进入）";
    panel.innerHTML = `<h2>(${cx},${cz}) ${esc(p.tag || "?")}</h2>${coordLine}
      <div class="row">
        <span class="badge ${p.tier === "PREMIUM" ? "badge-warn" : "badge-muted"}">${p.tier === "PREMIUM" ? "高级" : "普通"}</span>
        ${stateBadge(p.state)}
        <span class="faint">付至 ${esc(p.paidUntil || "?")} ${relDay(p.paidUntil)} · 自动续费 ${p.autoRenew ? "开" : "关"}</span>
      </div>
      <p class="muted">${tierText}</p>
      <div class="row">
        ${p.mine ? `
          <button class="btn btn-primary" data-action="land-renew" data-cx="${cx}" data-cz="${cz}">续租 7 天</button>
          <button class="btn" data-action="land-auto" data-cx="${cx}" data-cz="${cz}" data-on="${p.autoRenew ? 0 : 1}">${p.autoRenew ? "关闭" : "开启"}自动续费</button>
          <button class="btn" data-action="land-tp" data-cx="${cx}" data-cz="${cz}">传送到区块</button>
          <button class="btn btn-danger" data-action="land-unrent" data-cx="${cx}" data-cz="${cz}">退租</button>` : `
          <span class="muted">只读：他公会领地</span>`}
        <button class="btn" data-action="land-center" data-cx="${cx}" data-cz="${cz}">居中显示</button>
      </div>`;
  } else {
    panel.innerHTML = `<h2>(${cx},${cz}) 空置区块</h2>${coordLine}
      <div class="row">
        <select id="rentTier"><option value="normal">普通（${money(cfg.normalRent)}/天）</option><option value="premium">高级（${money(cfg.premiumRent)}/天）</option></select>
        <select id="rentDays"><option>1</option><option>7</option><option>14</option><option>30</option></select>
        <button class="btn btn-primary" data-action="land-rent" data-cx="${cx}" data-cz="${cz}">租下（会长/干部）</button>
        <button class="btn" data-action="land-center" data-cx="${cx}" data-cz="${cz}">居中显示</button>
      </div>`;
  }
  applyDynamics(panel);
}

/* ============================================================
 * 商店与市场
 * ============================================================ */
async function renderShop() {
  setView(loading("加载商店与市场…"));
  const [s, m, inv, ov] = await Promise.all([
    api("/api/shop"), api("/api/market"), api("/api/inventory"), api("/api/overview")
  ]);
  if (CURRENT !== "shop") return;
  // 进店及每次成交后都以本次服务端快照刷新；签到或游戏内操作也可能改变可用额。
  if (ov.ok) refreshBalance(ov.balance);
  else {
    const account = await api("/api/me");
    if (CURRENT !== "shop") return;
    if (account.ok) refreshBalance(account.balance);
    else $("balance").textContent = "余额暂不可用";
  }
  if (!s.ok) { setView(`<h1 class="page-title">商店与市场</h1>${emptyState("⚠", "读取失败", s.error || "")}`); return; }
  state.shop = { s, m, inv, ov };
  const categories = [];
  (s.items || []).forEach((i) => { if (i.category && categories.indexOf(i.category) < 0) categories.push(i.category); });
  const catOpts = ["<option value=\"\">全部分类</option>"].concat(
    categories.map((c) => `<option value="${esc(c)}">${esc(c)}</option>`)).join("");

  const invHtml = inv.ok
    ? `<div class="inv-grid" id="invGrid">${(inv.slots || []).map((it) => `
        <div class="inv-item">
          <div class="nm" title="${esc(it.name)}">${esc(it.name)}</div>
          <div class="meta">×${it.amount}${it.hasPdc ? ' <span class="tag">不可售</span>' : ""}</div>
          <div class="acts">
            ${it.sellable ? `<button class="btn btn-sm" data-action="shop-sell-slot" data-slot="${it.slot}" data-amount="${it.amount}" data-name="${esc(it.name)}">卖 ${money(it.sellUnit)}/个</button>` : ""}
            <button class="btn btn-sm" data-action="market-list-slot" data-slot="${it.slot}" data-amount="${it.amount}" data-name="${esc(it.name)}">上架</button>
          </div>
        </div>`).join("") || `<p class="muted">背包是空的。</p>`}</div>`
    : `<div class="empty"><span class="ico">🎒</span><p><b>需在游戏内在线</b></p><p>${esc(inv.error === "require-online" ? "读取背包需要在游戏内在线。" : (inv.error || "背包暂不可用"))}</p></div>`;

  setView(`
    <h1 class="page-title">商店与市场</h1>
    <div class="grid-2">
      <div class="panel">
        <h2>系统商店</h2>
        <p class="muted">收购价 ≈ 买价 × 60%。点「买 1 / 买 16」直接购买（背包满则转邮箱，需在线）。</p>
        <input id="shopSearch" class="search" placeholder="🔍 搜索商店物品…" autocomplete="off">
        <div class="row"><select id="shopCat">${catOpts}</select></div>
        <div id="shopItems"></div>
        <h2 class="mt">特殊物品</h2>
        <div id="shopSpecials"></div>
      </div>
      <div class="panel">
        <h2>玩家市场</h2>
        <p class="muted">玩家之间挂单交易（基础税 5%）。购买需你在游戏内在线。</p>
        <input id="marketSearch" class="search" placeholder="🔍 搜索物品或卖家…" autocomplete="off">
        <div id="marketList"></div>
        <h2 class="mt">我的上架</h2>
        <div id="myListings"></div>
      </div>
    </div>
    <div class="panel">
      <h2>我的背包 · 卖出 / 上架</h2>
      <p class="muted">在线可用。卖出 = 卖给系统商店；上架 = 挂到玩家市场（成交收税）。</p>
      <div class="row"><button class="btn btn-sm" data-action="shop-refresh">刷新背包</button></div>
      ${invHtml}
    </div>`);

  renderShopItems("");
  renderSpecials();
  renderMarket("");
  renderMyListings();
  const ss = $("shopSearch"), ms = $("marketSearch"), sc = $("shopCat");
  if (ss) ss.addEventListener("input", () => renderShopItems(ss.value));
  if (sc) sc.addEventListener("change", () => renderShopItems(ss ? ss.value : ""));
  if (ms) ms.addEventListener("input", () => renderMarket(ms.value));
}

function renderShopItems(filter) {
  const box = $("shopItems"); if (!box) return;
  const items = (state.shop.s.items || []);
  const f = (filter || "").trim().toLowerCase();
  const cat = $("shopCat") ? $("shopCat").value : "";
  const list = items.filter((i) => (!f || i.name.toLowerCase().includes(f)) && (!cat || i.category === cat));
  if (!list.length) { box.innerHTML = `<p class="muted">${items.length ? "没有匹配的物品。" : "商店暂无商品。"}</p>`; return; }
  const rows = list.map((i) => `<tr>
      <td>${esc(i.name)}</td>
      <td class="num">${money(i.buy)}</td>
      <td class="num">${i.sellable ? money(i.sell) : "—"}</td>
      <td><button class="btn btn-sm" data-action="shop-buy" data-mat="${esc(i.material)}" data-qty="1">买 1</button>
          <button class="btn btn-sm" data-action="shop-buy" data-mat="${esc(i.material)}" data-qty="16">买 16</button></td>
    </tr>`).join("");
  box.innerHTML = `<div class="table-wrap"><table class="wikitable"><thead><tr><th>物品</th><th class="num">买价</th><th class="num">卖价</th><th></th></tr></thead><tbody>${rows}</tbody></table></div>`;
}

function specialCategory(i) {
  if (i.category === "FUNCTION") return "功能";
  if (i.category === "CONSUMABLE") return "消耗";
  return "收藏" + (i.limited ? "（限量 " + i.limited + "）" : "");
}
function renderSpecials() {
  const box = $("shopSpecials"); if (!box) return;
  const list = state.shop.s.specials || [];
  if (!list.length) { box.innerHTML = `<p class="muted">暂无特殊物品。</p>`; return; }
  const rows = list.map((i) => `<tr>
      <td>${esc(i.name)}</td><td>${esc(specialCategory(i))}</td>
      <td class="num">${money(i.price)}</td>
      <td><button class="btn btn-sm" data-action="special-buy" data-special="${esc(i.id)}" data-name="${esc(i.name)}">购买</button></td>
    </tr>`).join("");
  box.innerHTML = `<div class="table-wrap"><table class="wikitable"><thead><tr><th>物品</th><th>类别</th><th class="num">价格</th><th></th></tr></thead><tbody>${rows}</tbody></table></div>`;
}

function renderMarket(filter) {
  const box = $("marketList"); if (!box) return;
  const all = (state.shop.m && state.shop.m.listings) || [];
  const f = (filter || "").trim().toLowerCase();
  const list = all.filter((l) => !f || String(l.item).toLowerCase().includes(f) || String(l.seller || "").toLowerCase().includes(f));
  if (!list.length) { box.innerHTML = `<p class="muted">${all.length ? "没有匹配的挂单。" : "暂无挂单（可在下方背包上架，或游戏内 /market sell）。"}</p>`; return; }
  const rows = list.map((l) => `<tr>
      <td class="mono">#${l.id}</td><td>${esc(l.item)}</td><td class="num">×${l.qty}</td>
      <td class="num">${money(l.unitPrice)}/件</td><td>${esc(l.seller)}</td>
      <td><button class="btn btn-sm btn-primary" data-action="market-buy" data-id="${l.id}">购买</button></td>
    </tr>`).join("");
  box.innerHTML = `<div class="table-wrap"><table class="wikitable"><thead><tr><th>编号</th><th>物品</th><th class="num">数量</th><th class="num">单价</th><th>卖家</th><th></th></tr></thead><tbody>${rows}</tbody></table></div>`;
}

function renderMyListings() {
  const box = $("myListings"); if (!box) return;
  const list = (state.shop.ov && state.shop.ov.listings) || [];
  if (!list.length) { box.innerHTML = `<p class="muted">暂无挂单。</p>`; return; }
  const rows = list.map((l) => `<tr>
      <td class="mono">#${l.id}</td><td>${esc(l.item)}</td><td class="num">×${l.qty}</td>
      <td class="num">${money(l.unitPrice)}/件</td>
      <td><button class="btn btn-sm btn-danger" data-action="cancel-listing" data-id="${l.id}">取消</button></td>
    </tr>`).join("");
  box.innerHTML = `<div class="table-wrap"><table class="wikitable"><thead><tr><th>编号</th><th>物品</th><th class="num">数量</th><th class="num">单价</th><th></th></tr></thead><tbody>${rows}</tbody></table></div>`;
}

/* ============================================================
 * 日常
 * ============================================================ */
async function renderDaily() {
  setView(loading("加载日常…"));
  const d = await api("/api/daily");
  if (!d.ok) { setView(`<h1 class="page-title">日常</h1>${emptyState("⚠", "读取失败", d.error || "")}`); return; }
  state.daily = d;
  const cfg = d.config || {};
  const daily = d.daily || {};
  const tasks = (d.tasks || []).map((t) => {
    const p = pct(t.progress, t.target);
    return `<div class="panel">
      <h3>${esc(t.label || t.type)}</h3>
      <div class="progress-row"><span>${t.progress}/${t.target}</span><span>奖励 ${money(t.rewardCents)} 金币 ${t.completed ? '<span class="badge badge-ok">已完成</span>' : ""}</span></div>
      <div class="progress ${t.completed ? "" : ""}"><i data-pct="${p}"></i></div>
    </div>`;
  }).join("");
  const cap = cfg.onlineRewardCents > 0 ? Math.round(cfg.onlineDailyCapCents / cfg.onlineRewardCents) : 0;
  const paid = daily.onlineRewardPaid || 0;
  const onlinePct = pct(paid, cap || 1);
  const nextReward = ((daily.streak || 0) + 1) % (cfg.checkinStreakDays || 7) === 0
    ? cfg.checkinStreakCents : cfg.checkinCents;

  setView(`
    <h1 class="page-title">日常</h1>
    <div class="cards">
      <div class="stat-card accent">
        <div class="stat-label">每日签到</div>
        <div class="stat-value">${daily.checkedIn ? "已签到" : "未签到"}</div>
        <div class="stat-sub">连签 ${daily.streak || 0} 天 · 下次可得 ${money(nextReward)} 金币</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">在线奖励</div>
        <div class="stat-value">${paid}/${cap}</div>
        <div class="stat-sub">已获 ${money(paid * (cfg.onlineRewardCents || 0))} / 上限 ${money(cfg.onlineDailyCapCents)}</div>
        <div class="progress"><i data-pct="${onlinePct}"></i></div>
      </div>
      <div class="stat-card">
        <div class="stat-label">全完成加成</div>
        <div class="stat-value">+${money(cfg.bonusAllCents)}</div>
        <div class="stat-sub">三任务全完成额外奖励</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">签到规则</div>
        <div class="stat-value">${money(cfg.checkinCents)}</div>
        <div class="stat-sub">连签第 ${cfg.checkinStreakDays} 天 ${money(cfg.checkinStreakCents)}</div>
      </div>
    </div>
    <div class="panel">
      <h2>每日签到</h2>
      <div class="row">
        <button class="btn ${daily.checkedIn ? "" : "btn-primary"}" ${daily.checkedIn ? "disabled" : ""} data-action="daily-checkin">${daily.checkedIn ? "今日已签到" : "立即签到"}</button>
        <span class="faint">连续第 ${cfg.checkinStreakDays} 天可得 ${money(cfg.checkinStreakCents)} 金币</span>
      </div>
    </div>
    <h2 class="page-title">今日任务</h2>
    ${tasks || emptyState("✓", "暂无任务", "")}`);
  applyDynamics($("viewRoot"));
}

/* ============================================================
 * 邮箱
 * ============================================================ */
async function renderMail() {
  setView(loading("加载邮箱…"));
  const d = await api("/api/mail");
  if (!d.ok) { setView(`<h1 class="page-title">邮箱</h1>${emptyState("⚠", "读取失败", d.error || "")}`); return; }
  state.mail = d;
  const items = d.items || [];
  const rows = items.map((it) => `<tr>
      <td class="mono">#${it.id}</td>
      <td>${esc(it.item)}</td>
      <td class="num">×${it.qty}</td>
      <td>${reasonText(it.reason)}</td>
      <td class="faint">${fmtTime(it.createdAt)}</td>
      <td><button class="btn btn-sm btn-primary" data-action="mail-claim" data-id="${it.id}">领取</button></td>
    </tr>`).join("");
  setView(`
    <h1 class="page-title">邮箱</h1>
    <div class="panel">
      <h2>待领取物品 <span class="faint">(${items.length}/${d.capacity})</span></h2>
      <p class="muted">离线时收到的物品会进邮箱；领取需你在游戏内在线。</p>
      ${items.length ? `
        <div class="row"><button class="btn btn-accent" data-action="mail-claim-all">一键全部领取</button></div>
        <div class="table-wrap"><table class="wikitable"><thead><tr><th>编号</th><th>物品</th><th class="num">数量</th><th>来源</th><th>时间</th><th></th></tr></thead><tbody>${rows}</tbody></table></div>`
        : emptyState("✉", "邮箱是空的", "市场退回、离线购买等物品会出现在这里。")}
    </div>`);
}

/* ============================================================
 * 动作处理
 * ============================================================ */
const ACTIONS = {
  // 全局
  "refresh-view": () => show(CURRENT),
  "open-help": () => openHelp(),

  // 总览
  "cancel-listing": (el) => cancelListing(Number(el.dataset.id)),

  // 公会
  "guild-deposit-quick": (el) => { const i = $("depAmt"); if (i) { i.value = el.dataset.amt; i.focus(); } },
  "guild-deposit": () => guildDeposit(),
  "guild-fee": () => guildFee(),
  "guild-invite": () => guildInvite(),
  "guild-promote": (el) => guildRole("promote", el.dataset.player),
  "guild-demote": (el) => guildRole("demote", el.dataset.player),
  "guild-transfer": (el) => guildTransfer(el.dataset.player),
  "guild-kick": (el) => guildKick(el.dataset.player),
  "guild-leave": () => guildLeave(),
  "guild-dissolve": () => guildDissolve(),

  // 领地
  "land-locate": () => landLocate(),
  "land-zoom-in": () => mapZoom(1.25),
  "land-zoom-out": () => mapZoom(1 / 1.25),
  "land-reset": () => mapReset(),
  "land-center": (el) => centerOnChunk(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-rent": (el) => landRent(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-renew": (el) => landRenew(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-auto": (el) => landAuto(Number(el.dataset.cx), Number(el.dataset.cz), el.dataset.on === "1"),
  "land-unrent": (el) => landUnrent(Number(el.dataset.cx), Number(el.dataset.cz)),
  "land-tp": (el) => landTp(Number(el.dataset.cx), Number(el.dataset.cz)),

  // 商店 / 市场
  "shop-buy": (el) => shopBuy(el.dataset.mat, Number(el.dataset.qty)),
  "special-buy": (el) => specialBuy(el.dataset.special, el.dataset.name),
  "market-buy": (el) => marketBuy(Number(el.dataset.id)),
  "shop-sell-slot": (el) => sellSlot(Number(el.dataset.slot)),
  "market-list-slot": (el) => listSlot(Number(el.dataset.slot)),
  "shop-refresh": () => renderShop(),

  // 日常
  "daily-checkin": () => dailyCheckin(),

  // 邮箱
  "mail-claim": (el) => mailClaim(Number(el.dataset.id)),
  "mail-claim-all": () => mailClaimAll()
};

/* ---------- 公会动作 ---------- */
function guildDeposit() {
  const amt = ($("depAmt") && $("depAmt").value.trim()) || "";
  if (!amt) { toast("请输入存入金额", "error"); return; }
  twoStep("/api/guild", "deposit", { amount: amt },
    "确认向公会资金池存入 " + amt + " 金币？存入即属公会、不可提取。")
    .then((ex) => { if (ex && ex.ok) renderGuild(); });
}
function guildFee() {
  const o = num($("feeOfficer").value, 0);
  const m = num($("feeMember").value, 0);
  if (o < 0 || o > 5 || m < 0 || m > 5) { toast("抽成需在 0~5% 之间", "error"); return; }
  twoStep("/api/guild", "fee", { target: "officer", permille: String(Math.round(o * 10)) },
    "确认设置干部抽成 " + o + "%？")
    .then((ex) => {
      if (!ex || !ex.ok) return;
      twoStep("/api/guild", "fee", { target: "member", permille: String(Math.round(m * 10)) },
        "确认设置成员抽成 " + m + "%？").then((ex2) => { if (ex2 && ex2.ok) renderGuild(); });
    });
}
function guildInvite() {
  const n = ($("invName") && $("invName").value.trim()) || "";
  if (!n) { toast("请输入玩家名", "error"); return; }
  twoStep("/api/guild", "invite", { player: n }, "确认邀请 " + n + "？").then((ex) => { if (ex && ex.ok) renderGuild(); });
}
function guildRole(action, player) {
  const label = action === "promote" ? "提拔为干部" : "降职为成员";
  twoStep("/api/guild", action, { player }, "确认" + label + "：" + player + "？").then((ex) => { if (ex && ex.ok) renderGuild(); });
}
function guildTransfer(player) {
  twoStep("/api/guild", "transfer", { player }, "确认把会长转让给 " + player + "？此操作不可逆。", { danger: true })
    .then((ex) => { if (ex && ex.ok) renderGuild(); });
}
function guildKick(player) {
  twoStep("/api/guild", "kick", { player }, "确认踢出 " + player + "？", { danger: true })
    .then((ex) => { if (ex && ex.ok) renderGuild(); });
}
function guildLeave() {
  twoStep("/api/guild", "leave", {}, "确认退出当前公会？", { danger: true, confirmText: "退出公会" })
    .then((ex) => { if (ex && ex.ok) renderGuild(); });
}
function guildDissolve() {
  twoStep("/api/guild", "dissolve", {},
    "解散不可逆：资金池退还会长、领地收回（容器物品保留）。确定继续？", { danger: true, confirmText: "解散公会" })
    .then((ex) => { if (ex && ex.ok) renderGuild(); });
}

/* ---------- 领地动作 ---------- */
function landRent(cx, cz) {
  const premium = $("rentTier").value === "premium";
  const days = parseInt($("rentDays").value, 10) || 1;
  twoStep("/api/land", "rent", { cx: String(cx), cz: String(cz), days: String(days), premium },
    "确认以" + (premium ? "高级" : "普通") + "等级租下区块 (" + cx + "," + cz + ") " + days + " 天？")
    .then((ex) => { if (ex && ex.ok) renderLand(); });
}
function landRenew(cx, cz) {
  twoStep("/api/land", "renew", { cx: String(cx), cz: String(cz), days: "7" }, "确认续租区块 (" + cx + "," + cz + ") 7 天？")
    .then((ex) => { if (ex && ex.ok) renderLand(); });
}
function landAuto(cx, cz, on) {
  twoStep("/api/land", "auto", { cx: String(cx), cz: String(cz), on: on ? "on" : "off" },
    "确认" + (on ? "开启" : "关闭") + "自动续费？").then((ex) => { if (ex && ex.ok) renderLand(); });
}
function landUnrent(cx, cz) {
  twoStep("/api/land", "unrent", { cx: String(cx), cz: String(cz) },
    "确认退租 (" + cx + "," + cz + ")？剩余整日按预付时各段实付退回公会资金池，记录不全将保留租约。", { danger: true })
    .then((ex) => { if (ex && ex.ok) renderLand(); });
}
function landTp(cx, cz) {
  twoStep("/api/land", "tp", { cx: String(cx), cz: String(cz) }, "确认传送到区块 (" + cx + "," + cz + ")？")
    .then((ex) => { if (ex && ex.ok) toast("已传送（需游戏内在线）", "success"); });
}

/* ---------- 商店 / 市场动作 ---------- */
// 一个已确认的意图只发一次。网络结果不明时保留编号，只查凭证，不自动重发。
const inFlight = new Set();
function operationId() {
  const data = crypto.getRandomValues(new Uint8Array(16));
  data[6] = (data[6] & 15) | 64;
  data[8] = (data[8] & 63) | 128;
  return Array.from(data, (n, i) => ([4, 6, 8, 10].includes(i) ? "-" : "") + n.toString(16).padStart(2, "0")).join("");
}
async function assetWrite(path, body) {
  const scope = path === "/api/mail/claim" ? "mail" : "shop";
  const key = "mcagora_pending:" + me.name + ":" + scope;
  if (inFlight.has(key)) return { ok: false, error: "正在处理，请稍候。" };
  const id = operationId();
  inFlight.add(key);
  try {
    const previous = sessionStorage.getItem(key);
    if (previous) {
      const result = await api(`/api/${scope}/receipt/${previous}`);
      const rows = result.ok ? [].concat(result.receipt || []) : [];
      const uncertain = rows.some(row => ["APPLYING", "REVIEW"].includes(row.state));
      if (!rows.length || uncertain) {
        const acknowledge = await confirmModal({ title: "上一笔操作仍待核对", danger: true,
          body: `凭证：${previous}。请先联系管理员对账。仅当已确认结果后，才清除本页提醒。本次不会重复提交。`,
          confirmText: "已核对，清除提醒" });
        if (acknowledge) sessionStorage.removeItem(key);
        return { ok: false, error: "未再次提交。凭证：" + previous };
      }
      sessionStorage.removeItem(key);
      return { ok: false, error: "已查到上一笔凭证，请刷新核对，未重复提交：" + previous };
    }
    sessionStorage.setItem(key, id);
    const ex = await api(path, { method: "POST", body: { ...body, operationId: id } });
    if (ex.review || ex.httpStatus >= 500 || ["asset.review", "error.uncertain", "asset.processing", "bad-json"].includes(ex.error)) {
      return { ok: false, error: "结果待核对，勿重复提交。凭证：" + id };
    }
    sessionStorage.removeItem(key);
    if (!ex.ok) ex.error = (ex.message || "请求未完成，请刷新核对。") + " 凭证：" + id;
    return ex;
  } catch (e) {
    return { ok: false, error: "未取得确定结果，请核对凭证：" + id };
  } finally {
    inFlight.delete(key);
  }
}
async function shopBuy(mat, qty) {
  const entry = state.shop.s.items.find(item => item.material === mat);
  if (!entry) return;
  const ok = await confirmModal({ title: "购买", body: `确认购买 ${entry.name} ×${qty}，共 ${money(entry.buy * qty)} 金币？（需游戏内在线）`, confirmText: "购买" });
  if (!ok) return;
  const ex = await assetWrite("/api/shop/buy", { item: mat, qty, unitCents: entry.buy });
  if (ex.ok) { toast("购买成功，已提交投递 #" + ex.pendingId, "success"); renderShop(); }
  else toast(ex.error, "error");
}
async function specialBuy(id, name) {
  const item = state.shop.s.specials.find(entry => entry.id === id);
  if (!item) return;
  const ok = await confirmModal({ title: "购买特殊物品", body: `确认购买 ${name}，支付 ${money(item.price)} 金币？限量品售完即止。`, confirmText: "购买" });
  if (!ok) return;
  const ex = await assetWrite("/api/shop/buy", { item: id, qty: 1, unitCents: item.price });
  if (ex.ok) { toast("购买成功，已提交投递 #" + ex.pendingId, "success"); renderShop(); }
  else toast(ex.error, "error");
}
function marketBuy(id) {
  twoStep("/api/market", "buy", { id: String(id) }, "确认购买挂单 #" + id + "？")
    .then((ex) => { if (ex && ex.ok) { toast("购买成功，已提交投递", "success"); renderShop(); } });
}
function cancelListing(id) {
  twoStep("/api/market", "cancel", { id: String(id) },
    "确认取消挂单 #" + id + "？物品将按统一投递退回（在线优先背包，否则邮箱）。")
    .then((ex) => { if (ex && ex.ok) { toast("已取消，已提交退货投递", "success"); renderOverviewSafe(); } });
}
function renderOverviewSafe() { if (CURRENT === "overview") renderOverview(); else if (CURRENT === "shop") renderShop(); }

async function sellSlot(slot) {
  const { material, amount, name, version, sellUnit } = state.shop.inv.slots.find(item => item.slot === slot);
  const v = await formModal({
    title: "出售给系统商店",
    desc: `仅出售第 ${slot + 1} 格的「${name}」，单价 ${money(sellUnit)} 金币。`,
    fields: [{ key: "qty", label: "数量", type: "number", value: "1", hint: "本格持有 " + amount + " 个" }],
    submitText: "确认卖出"
  });
  if (!v) return;
  const ex = await assetWrite("/api/shop/sell", { item: material, slot, version, sellUnit, qty: v.qty });
  if (ex.ok) { toast("已卖出 " + ex.removed + " 个，获得 " + money(ex.income) + " 金币", "success"); refreshBalance(ex.balance); renderShop(); }
  else toast("失败：" + (ex.error || ""), "error");
}
async function listSlot(slot) {
  const { amount, name, version } = state.shop.inv.slots.find(item => item.slot === slot);
  const v = await formModal({
    title: "上架到玩家市场",
    desc: "将背包中「" + (name || "物品") + "」挂单到玩家市场，48 小时有效，成交收 5% 基础税。",
    fields: [
      { key: "qty", label: "数量", type: "number", value: String(amount) },
      { key: "unitPrice", label: "单价（金币/件）", type: "text", placeholder: "如 12.50" }
    ],
    submitText: "确认上架"
  });
  if (!v) return;
  const ex = await assetWrite("/api/market/list", { slot, version, qty: v.qty, unitPrice: v.unitPrice });
  if (ex.ok) { toast("已上架 #" + ex.id, "success"); renderShop(); }
  else toast("失败：" + (ex.error || ""), "error");
}

/* ---------- 日常动作 ---------- */
async function dailyCheckin() {
  const ex = await api("/api/daily/checkin", { method: "POST", body: {} });
  if (ex.ok) { toast("签到成功：+" + money(ex.reward) + " 金币（连签 " + ex.streak + " 天）", "success"); renderDaily(); }
  else if (ex.error === "daily.already-checked") toast("今天已经签到过了", "info");
  else toast("失败：" + (ex.error || ""), "error");
}

/* ---------- 邮箱动作 ---------- */
async function mailClaim(id) {
  const ok = await confirmModal({ title: "领取物品", body: "确认领取邮箱物品 #" + id + "？（需游戏内在线）", confirmText: "领取" });
  if (!ok) return;
  const ex = await assetWrite("/api/mail/claim", { id: String(id) });
  if (ex.ok) { toast(`已发 ${ex.claimed} 件，余 ${ex.remaining} 件转邮箱或托管`, "success"); renderMail(); }
  else toast("失败：" + (ex.error || ""), "error");
}
async function mailClaimAll() {
  const ok = await confirmModal({ title: "全部领取", body: "确认领取邮箱全部物品？（需游戏内在线）", confirmText: "全部领取" });
  if (!ok) return;
  const ex = await assetWrite("/api/mail/claim", { all: true });
  if (ex.ok) { toast(`已发 ${ex.claimed} 件，余 ${ex.remaining} 件转邮箱或托管`, "success"); renderMail(); }
  else toast("失败：" + (ex.error || ""), "error");
}

/* ============================================================
 * 事件绑定
 * ============================================================ */
document.addEventListener("click", (ev) => {
  const nav = ev.target.closest("[data-view]");
  if (nav) {
    ev.preventDefault();
    if ($("app").hidden) return;
    show(nav.dataset.view);
    return;
  }
  const el = ev.target.closest("[data-action]");
  if (!el) return;
  const fn = ACTIONS[el.dataset.action];
  if (!fn) return;
  ev.preventDefault();
  fn(el, ev);
});

window.addEventListener("mouseup", () => {
  if (!mapView.drag) return;
  mapView.drag = false;
  const vp = $("mapViewport");
  if (vp) vp.classList.remove("grabbing");
});

function bindStatic() {
  $("btn-login").addEventListener("click", login);
  $("btn-logout").addEventListener("click", logout);
  $("token").addEventListener("keydown", (e) => { if (e.key === "Enter") login(); });
  $("appVersion").textContent = VERSION;
}

(function boot() {
  bindStatic();
  try { csrf = sessionStorage.getItem("mcagora_csrf") || ""; } catch (e) { csrf = ""; }
  // 若已有有效会话（刷新页面），尝试直接进入；无会话则停留在登录页。
  if (csrf) {
    api("/api/me").then((r) => {
      if (r && r.ok) enterApp(r.name || "?"); else { csrf = ""; }
    }).catch(() => { });
  }
})();
