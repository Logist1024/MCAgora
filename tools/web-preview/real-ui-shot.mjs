// Drive a real headless Chrome (remote debugging) against the LIVE McAgora web console,
// auto-login with a real token, and screenshot each view. Dev-only helper.
import fs from "node:fs";

const DBG = process.env.CDP || "http://127.0.0.1:9223";
const BASE = "http://127.0.0.1:8080/";
const TOKEN = "webtest-060-20261226";
const OUT = "C:/Users/Logist/Documents/GitHub/MCAgora/tools/web-preview";
const VIEWS = ["overview", "guild", "land", "shop", "daily", "mail"];
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function main() {
  const t = await (await fetch(DBG + "/json/new?" + encodeURIComponent(BASE), { method: "PUT" })).json();
  const ws = new WebSocket(t.webSocketDebuggerUrl);
  let id = 0;
  const pending = new Map();
  ws.addEventListener("message", (ev) => {
    const m = JSON.parse(ev.data);
    if (m.id && pending.has(m.id)) { const { res, rej } = pending.get(m.id); pending.delete(m.id); m.error ? rej(new Error(JSON.stringify(m.error))) : res(m.result); }
  });
  await new Promise((res, rej) => { ws.addEventListener("open", res); ws.addEventListener("error", rej); });
  const send = (method, params = {}) => new Promise((res, rej) => { const i = ++id; pending.set(i, { res, rej }); ws.send(JSON.stringify({ id: i, method, params })); });
  const evalJs = async (expr) => (await send("Runtime.evaluate", { expression: expr, returnByValue: true, awaitPromise: true })).result.value;

  await send("Page.enable");
  await send("Runtime.enable");
  await send("Emulation.setDeviceMetricsOverride", { width: 1366, height: 1750, deviceScaleFactor: 1, mobile: false });
  await send("Page.navigate", { url: BASE });
  await sleep(1500);

  // skip onboarding + auto login with the real token
  const login = await evalJs(`(()=>{try{localStorage.setItem('mcagora_onboarded','1');}catch(e){}
    const t=document.getElementById('token'); if(!t) return 'no-token';
    t.value=${JSON.stringify(TOKEN)}; document.getElementById('btn-login').click(); return 'clicked';})()`);
  await sleep(3000);
  const who = await evalJs(`(document.getElementById('who')||{}).textContent||''`);
  const appShown = await evalJs(`document.getElementById('app') && !document.getElementById('app').hidden`);
  console.log("login:", login, "| who:", who, "| appShown:", appShown);

  for (const v of VIEWS) {
    await evalJs(`(()=>{const n=document.querySelector('[data-view="${v}"]'); if(n) n.click(); return !!n;})()`);
    await sleep(1600);
    const shot = await send("Page.captureScreenshot", { format: "png" });
    fs.writeFileSync(OUT + "/real-" + v + ".png", Buffer.from(shot.data, "base64"));
    console.log("captured", v);
  }
  // summary of any visible error text
  const errText = await evalJs(`(()=>{const e=document.querySelector('.toast'); return e&&!e.hidden?e.textContent:'';})()`);
  console.log("toast:", errText);
  ws.close();
}
main().then(() => process.exit(0)).catch((e) => { console.error("ERR", e); process.exit(1); });

