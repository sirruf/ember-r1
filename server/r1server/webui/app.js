"use strict";
const T = JSON.parse(document.getElementById("texts").textContent);
const $ = (id) => document.getElementById(id);
const lang = document.documentElement.lang;

class Refused extends Error { constructor(status, code) { super(String(status)); this.status = status; this.code = code; } }

async function api(path, body = {}) {
  const r = await fetch("/web/" + path, { method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json", "X-R1-Web": "1" }, body: JSON.stringify(body) });
  if (!r.ok) throw new Refused(r.status, (await r.json().catch(() => ({}))).error);
  return r.json();
}

/** Runs what a press asks for: the button waits, a failure is said, a lost session goes to the sign-in. */
async function act(button, f) {
  if (button) button.disabled = true;
  try { $("error").hidden = true; await f(); } catch (e) {
    if (e.status === 401) showLogin();
    else { $("error").textContent = T["err"]; $("error").hidden = false; }
  } finally { if (button) button.disabled = false; }
}

function drawQr(box, qr) {
  const ns = "http://www.w3.org/2000/svg", svg = document.createElementNS(ns, "svg"), p = document.createElementNS(ns, "path");
  svg.setAttribute("viewBox", `0 0 ${qr.size} ${qr.size}`);
  svg.setAttribute("shape-rendering", "crispEdges");
  p.setAttribute("d", qr.path);
  svg.append(p);
  box.replaceChildren(svg);
}

function el(tag, text, props = {}) { const e = document.createElement(tag); if (text != null) e.textContent = text; Object.assign(e, props); return e; }

/* ---- sign-in ---- */

let round = 0; // the running wait; a newer one ends it
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const visible = () => document.hidden ? new Promise((r) => document.addEventListener("visibilitychange", r, { once: true })) : null;

function stopLogin(text) {
  $("login-qr").classList.add("old");
  $("number").textContent = "";
  $("login-state").textContent = text;
  $("again").hidden = false;
}

/** On a server without a paired R1 there is nothing to read a QR with: the code from the server is the only way in. */
function drawFirst(first) {
  $("login-title").textContent = T[first ? "first.title" : "login.title"];
  $("first-about").hidden = !first;
  $("login").classList.toggle("first", first);
  for (const id of ["login-qr", "login-steps", "login-about", "without"]) $(id).hidden = first;
  if (first) { $("code-form").hidden = false; $("code").focus(); }
}

async function showLogin() {
  const me = ++round;
  clearInterval(devicesTimer);
  ai = null; checked = {}; closeKey();
  $("home").hidden = true; $("login").hidden = false; $("again").hidden = true; $("login-state").textContent = "";
  try {
    // A code lives two minutes; a page left open stops asking after ten.
    for (let n = 0; n < 5; n++) {
      const x = await api("login");
      if (me !== round) return;
      drawFirst(!!x.first);
      if (x.first) return;
      drawQr($("login-qr"), x.qr);
      $("login-qr").classList.remove("old");
      $("number").textContent = x.number;
      $("login-state").textContent = "";
      const until = Date.now() + (x.ttl - 3) * 1000;
      for (let seen = false; Date.now() < until || seen;) {
        await wait(1500);
        await visible();
        if (me !== round) return;
        let s;
        try { s = (await api("login/poll", { secret: x.secret })).state; } catch (e) { if (e instanceof Refused) throw e; continue; } // the network blinked
        if (me !== round) return;
        if (s === "ok") return showHome();
        if (s === "no") return stopLogin(T["login.no"]);
        if (s === "gone") break;
        seen = s === "seen";
        $("login-state").textContent = seen ? T["login.seen"] : "";
      }
    }
    stopLogin(T["login.paused"]);
  } catch { if (me === round) stopLogin(T["err"]); }
}

$("again").onclick = showLogin;
$("without").onclick = () => {
  const open = $("code-form").hidden;
  $("code-form").hidden = !open;
  $("without").setAttribute("aria-expanded", String(open));
  if (open) $("code").focus();
};
$("code-form").onsubmit = (ev) => {
  ev.preventDefault();
  $("code-state").textContent = "";
  act(ev.submitter, async () => {
    try { await api("login/code", { code: $("code").value }); } catch (e) {
      if (e.status !== 403) throw e;
      $("code-state").textContent = T["login.bad"];
      return;
    }
    $("code").value = "";
    await showHome();
    if (!known.length) { // a new server: straight to its first R1
      location.hash = "#devices";
      await newCode();
      $("new-title").scrollIntoView({ block: "start" });
    }
  });
};

/* ---- the devices ---- */

const rel = new Intl.RelativeTimeFormat(lang, { numeric: "auto" });
const day = new Intl.DateTimeFormat(lang, { day: "2-digit", month: "2-digit", year: "numeric" });
const clock = new Intl.DateTimeFormat(lang, { hour: "2-digit", minute: "2-digit", second: "2-digit" });
const moment = new Intl.DateTimeFormat(lang, { day: "numeric", month: "long", hour: "2-digit", minute: "2-digit" });
function ago(at, now) {
  const s = now - at;
  if (s < 60) return T["dev.now"];
  if (s < 3600) return rel.format(-Math.floor(s / 60), "minute");
  if (s < 86400) return rel.format(-Math.floor(s / 3600), "hour");
  return rel.format(-Math.floor(s / 86400), "day");
}

let devicesTimer = 0, asking = null, drawn = "", known = null;

async function loadDevices() {
  const d = await api("devices");
  const ids = d.devices.map((x) => x.id);
  if (!$("new-code").hidden && known && ids.some((i) => !known.includes(i))) { hideCode(); $("new-state").textContent = T["new.done"]; }
  known = ids;
  drawDevices(d);
}

function drawDevices(d) {
  const rows = d.devices.map((x) => ({ ...x, when: x.state === "expired" ? T["dev.expired"] : x.seen ? ago(x.seen, d.now) : T["dev.never"] }));
  const key = JSON.stringify([rows.map((x) => [x.id, x.name, x.state, x.when]), asking]);
  if (key === drawn) return; // nothing new: the focus stays where it is
  drawn = key;
  const again = () => drawDevices(d);
  $("devices").replaceChildren(...rows.map((x) => {
    const tr = el("tr"), last = el("td"), box = el("div", null, { className: "row" });
    const button = (text, main, f) => { const b = el("button", text, { className: main ? "main" : "", onclick: () => f(b) }); b.setAttribute("aria-label", `${text}: ${x.name}`); return b; };
    const go = (path) => (b) => act(b, async () => { await api("devices/" + path, { id: x.id }); asking = null; await loadDevices(); });
    const ask = () => { asking = x.id; again(); $("devices").querySelector("button.main")?.focus(); };
    if (asking === x.id) box.append(
      button(T[x.state === "off" ? "dev.delsure" : "dev.sure"], true, go(x.state === "off" ? "delete" : "cut")),
      button(T["dev.cancel"], false, () => { asking = null; again(); }));
    else if (x.state === "off") box.append(el("span", T["dev.off"], { className: "state" }), button(T["dev.restore"], false, go("restore")), button(T["dev.del"], false, ask));
    else box.append(button(T["dev.cut"], false, ask));
    last.append(box);
    const cell = (h, text) => { const c = el("td", text); c.dataset.h = h; return c; };
    tr.append(el("th", x.name, { scope: "row" }), cell(T["dev.seen"], x.when), cell(T["dev.created"], day.format(x.created * 1000)), last);
    return tr;
  }));
  if (!rows.length) { const td = el("td", T["dev.none"], { colSpan: 4 }), tr = el("tr"); tr.append(td); $("devices").append(tr); }
}

async function loadStatus() {
  const s = await api("status");
  const put = (id, text, bad) => { $(id).textContent = text; $(id).classList.toggle("bad", !!bad); };
  put("st-search", s.search === "ok" ? T["st.works"] : s.search === "off" ? T["st.off"] : T["st.bad"], s.search === "bad");
  put("st-ai", s.ai === "ok" ? T["st.ready"] : s.ai === "off" ? T["st.offf"] : T["st.bad"], s.ai === "bad");
  if (s.ai === "off") $("st-ai").replaceChildren(el("a", T["first.link"], { href: "#ai" }));
  put("st-backup", s.backup ? moment.format(s.backup * 1000) : T["st.none"], !s.backup);
  put("st-launcher", s.launcher || T["st.none"]);
  put("st-os", s.os || T["st.none"]);
}

function hideCode() { $("new-code").hidden = true; $("new-form").hidden = false; $("new-qr").replaceChildren(); $("new-typed").textContent = ""; }

async function newCode() {
  const x = await api("pair", { name: $("new-name").value });
  $("new-state").textContent = "";
  drawQr($("new-qr"), x.qr);
  $("new-typed").textContent = x.code;
  $("new-code").hidden = false; $("new-form").hidden = true;
  setTimeout(() => { if ($("new-typed").textContent === x.code) hideCode(); }, 10 * 60 * 1000);
}
$("new-form").onsubmit = (ev) => { ev.preventDefault(); act(ev.submitter, newCode); };
$("new-hide").onclick = (ev) => act(ev.currentTarget, async () => { hideCode(); await api("pair/drop"); });
$("logout").onclick = (ev) => act(ev.currentTarget, async () => { await api("logout"); await showLogin(); });

/* ---- the AI ---- */

const NAMES = { local: T["ai.local"], cloud: "Ollama Cloud", claude: "Claude", openai: "OpenAI" };
const PAY = { local: T["ai.free"], cloud: T["ai.sub"], claude: T["ai.key"], openai: T["ai.key"] };
const slots = [...document.querySelectorAll(".slot")];
let ai = null, dropping = null, adding = null, checked = {};
const fill = (text, x) => text.replace(/{(\w+)}/g, (_, k) => x[k]);

async function loadAi(check) { const x = await api("ai", { check }); drawAi(x, !ai || !dirty()); }

/** [choice]: also show what is saved; without it the person's unsaved choice stays. [p]: the provider just connected. */
function drawAi(x, choice, p) {
  ai = x;
  const none = !(x.split ? ["simple", "hard"] : ["all"]).every((s) => x[s].m); // nothing answers the R1 yet
  const have = x.providers.filter((v) => v.models.length), offer = none && (have.find((v) => v.id === p) || have[0]);
  const first = none && !have.length;
  $("ai-first").hidden = !first; $("ai-who").hidden = $("ai-accounts").hidden = first;
  if (first) $("first-key").append($("key-form")); else $("ai-accounts").append($("key-form"));
  if (choice) $("ai-split").checked = x.split;
  for (const s of slots) {
    const p = s.querySelector(".p"), m = s.querySelector(".m"), saved = x[s.dataset.slot];
    const was = choice ? (offer ? { p: offer.id, m: "" } : saved) : { p: p.value, m: m.value };
    p.replaceChildren(...x.providers.map((v) => {
      const can = v.models.length || v.id === saved.p;
      return el("option", can ? NAMES[v.id] : fill(T["ai.notyet"], { name: NAMES[v.id] }), { value: v.id, disabled: !can });
    }));
    p.value = was.p;
    drawModels(s, was.m);
  }
  drawSlots();
  if (dirty()) $("ai-said").textContent = T[none ? "first.save" : "ai.dirty"];
  drawAccounts();
}

for (const b of document.querySelectorAll("[data-key]")) b.onclick = () => askKey(b.dataset.key);
for (const b of document.querySelectorAll("[data-look]")) b.onclick = () => act(b, async () => {
  const p = b.dataset.look, say = b.nextElementSibling;
  say.textContent = T["st.wait"];
  try { await wait(400); await loadAi(p); } catch (e) { say.textContent = ""; throw e; }
  const v = ai.providers.find((x) => x.id === p);
  say.textContent = v.models.length ? "" : `${T[v.state === "bad" ? "first.bad" : "first." + p + "no"]} (${fill(T["ai.checked"], { time: clock.format(new Date()) })})`;
  if (!$("ai-first").hidden) return;
  $("ai-save").focus(); $("ai-who").scrollIntoView({ block: "start" });
});

function drawModels(s, chosen) {
  const p = s.querySelector(".p").value, m = s.querySelector(".m"), saved = ai[s.dataset.slot];
  const list = [...(ai.providers.find((v) => v.id === p)?.models || [])];
  if (saved.p === p && saved.m && !list.includes(saved.m)) list.unshift(saved.m); // in use, though the provider is not answering now
  m.replaceChildren(...(list.length ? list.map((x) => el("option", x, { value: x })) : [el("option", T["ai.nomodel"], { value: "" })]));
  m.value = list.includes(chosen) ? chosen : list[0] || "";
}

const picked = () => Object.fromEntries(slots.map((s) => [s.dataset.slot, { p: s.querySelector(".p").value, m: s.querySelector(".m").value }]));
const shown = () => $("ai-split").checked ? ["simple", "hard"] : ["all"];
function dirty() {
  const c = picked();
  return $("ai-split").checked !== ai.split || shown().some((s) => c[s].p !== ai[s].p || c[s].m !== (ai[s].m || ""));
}
function drawSlots() { for (const s of slots) s.hidden = !shown().includes(s.dataset.slot); }
function changed() { drawSlots(); $("ai-said").textContent = dirty() ? T["ai.dirty"] : ""; }

$("ai-split").onchange = changed;
for (const s of slots) { s.querySelector(".p").onchange = () => { drawModels(s); changed(); }; s.querySelector(".m").onchange = changed; }

/** An answer with a reason goes to [where]; the rest is as for any press. */
async function said(where, name, f) {
  where.textContent = "";
  try { await f(); } catch (e) {
    const text = T["ai.e." + e.code];
    if (!text) throw e;
    where.textContent = fill(text, { name });
  }
}

$("ai-form").onsubmit = (ev) => {
  ev.preventDefault();
  act($("ai-save"), () => said($("ai-said"), "", async () => {
    drawAi(await api("ai/choose", { split: $("ai-split").checked, ...picked() }), true);
    $("ai-said").textContent = T["ai.saved"];
  }));
};

function drawAccounts() {
  $("accounts").replaceChildren(...ai.providers.map((v) => {
    const name = NAMES[v.id], keyed = v.id === "claude" || v.id === "openai", tr = el("tr"), last = el("td"), box = el("div", null, { className: "row" });
    const button = (text, main, f) => { const b = el("button", text, { className: main ? "main" : "", onclick: () => f(b) }); b.setAttribute("aria-label", `${text}: ${name}`); box.append(b); return b; };
    const state = v.state === "ok" ? (v.last4 ? fill(T["ai.last4"], v) : v.id === "local" ? (v.models.length ? T["ai.ok"] : T["ai.nomodel"]) : T["ai.on"]) : T["ai." + v.state];
    const more = [v.models.length ? fill(T["ai.count"], { n: v.models.length }) : "", checked[v.id] ? fill(T["ai.checked"], { time: checked[v.id] }) : ""].filter(Boolean).join(", ");
    if (dropping === v.id) {
      button(T["ai.dropsure"], true, (b) => act(b, () => said($("account-said"), name, async () => { dropping = null; try { drawAi(await api("ai/disconnect", { provider: v.id }), !dirty()); } catch (e) { drawAccounts(); throw e; } })));
      button(T["dev.cancel"], false, () => { dropping = null; drawAccounts(); });
    } else {
      if (!keyed || v.last4) button(T["ai.check"], false, (b) => act(b, async () => {
        b.textContent = T["st.wait"];
        try { await wait(400); await loadAi(v.id); checked[v.id] = clock.format(new Date()); } finally { drawAccounts(); }
        $("accounts").querySelector(`[data-check=${v.id}]`)?.focus();
      })).dataset.check = v.id;
      if (keyed) button(v.last4 ? T["ai.replace"] : T["ai.connect"], false, () => askKey(v.id));
      if (v.last4) button(T["ai.drop"], false, () => { dropping = v.id; drawAccounts(); $("accounts").querySelector("button.main")?.focus(); });
    }
    last.append(box);
    const cell = (h, text, bad) => { const c = el("td", text, { className: bad ? "bad" : "" }); c.dataset.h = h; return c; };
    const now = cell(T["ai.state"], state, v.state === "bad" || v.state === "denied");
    if (more) now.append(el("small", more));
    tr.append(el("th", name, { scope: "row" }), now, cell(T["ai.pay"], PAY[v.id]), last);
    return tr;
  }));
}

function askKey(p) {
  adding = p;
  $("key").value = ""; $("account-said").textContent = "";
  $("key-said").textContent = crypto.subtle ? "" : T["ai.insecure"];
  $("key-title").textContent = fill(T["ai.adding"], { name: NAMES[p] });
  $("key-claude").hidden = p !== "claude";
  $("key-form").hidden = false;
  $("key").focus();
}
function closeKey() { adding = null; $("key").value = ""; $("key-form").hidden = true; }
$("key-cancel").onclick = closeKey;

const b64u = (b) => btoa(String.fromCharCode(...new Uint8Array(b))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const unb64u = (s) => Uint8Array.from(atob(s.replace(/-/g, "+").replace(/_/g, "/")), (c) => c.charCodeAt(0));

/** The key, encrypted for the server's own public key: only the server can open it (crypto.py, open_from_page). */
async function sealKey(text, provider) {
  const c = crypto.subtle, curve = { name: "ECDH", namedCurve: "P-256" }, utf8 = new TextEncoder();
  const server = await c.importKey("spki", unb64u(ai.server_key), curve, false, []);
  const mine = await c.generateKey(curve, false, ["deriveBits"]);
  const shared = await c.importKey("raw", await c.deriveBits({ name: "ECDH", public: server }, mine.privateKey, 256), "HKDF", false, ["deriveKey"]);
  const salt = crypto.getRandomValues(new Uint8Array(16)), iv = crypto.getRandomValues(new Uint8Array(12));
  const k = await c.deriveKey({ name: "HKDF", hash: "SHA-256", salt, info: utf8.encode("r1-web key") }, shared, { name: "AES-GCM", length: 256 }, false, ["encrypt"]);
  const sealed = await c.encrypt({ name: "AES-GCM", iv, additionalData: utf8.encode("r1-web key\n" + provider) }, k, utf8.encode(text));
  return { eph: b64u(await c.exportKey("spki", mine.publicKey)), salt: b64u(salt), iv: b64u(iv), c: b64u(sealed) };
}

$("key-form").onsubmit = (ev) => {
  ev.preventDefault();
  if (!crypto.subtle) return;
  const p = adding;
  act(ev.submitter, () => said($("key-said"), NAMES[p], async () => {
    const x = await api("ai/connect", { provider: p, box: await sealKey($("key").value.trim(), p) });
    closeKey();
    const first = !$("ai-first").hidden;
    drawAi(x, !dirty(), p);
    if (first) { $("ai-save").focus(); $("ai-who").scrollIntoView({ block: "start" }); }
  }));
};

/* ---- the sections ---- */

function showPage() {
  const onAi = location.hash === "#ai", onCon = location.hash === "#contacts", onDev = !onAi && !onCon;
  $("page-ai").hidden = !onAi; $("page-con").hidden = !onCon; $("page-dev").hidden = !onDev;
  for (const [id, on] of [["nav-ai", onAi], ["nav-con", onCon], ["nav-dev", onDev]]) on ? $(id).setAttribute("aria-current", "page") : $(id).removeAttribute("aria-current");
  if (onAi) act(null, () => loadAi());
  else if (onCon) { closeKey(); act(null, loadContacts); }
  else { closeKey(); act(null, loadStatus); }
}

/* ---- contacts: a vCard waits here until every R1 has taken it ---- */

function drawContacts(v) {
  const d = v.drop;
  $("con-drop").hidden = !d;
  if (!d) return;
  $("con-what").textContent = T["con.waiting"].replace("{n}", d.cards).replace("{at}", new Date(d.at * 1000).toLocaleString(lang));
  const took = d.taken.map((x) => x.name).join(", "), wait = d.waiting.join(", ");
  $("con-who").textContent = [took && T["con.took"].replace("{who}", took), wait && T["con.wait"].replace("{who}", wait)].filter(Boolean).join(" · ");
}
async function loadContacts() { drawContacts(await api("contacts")); }
$("con-form").addEventListener("submit", (e) => {
  e.preventDefault();
  const f = $("con-file").files[0];
  if (!f) return;
  act(e.submitter, async () => {
    $("con-state").textContent = "";
    if (f.size > 1000000) { $("con-state").textContent = T["con.big"]; return; }
    try { drawContacts(await api("contacts/put", { vcf: await f.text() })); $("con-state").textContent = T["con.sent"]; $("con-file").value = ""; }
    catch (x) { if (x.code === "not_vcard" || x.code === "too_large") $("con-state").textContent = T[x.code === "not_vcard" ? "con.bad" : "con.big"]; else throw x; }
  });
});
$("con-delete").addEventListener("click", (e) => act(e.currentTarget, async () => { drawContacts(await api("contacts/delete")); $("con-state").textContent = T["con.deleted"]; }));
addEventListener("hashchange", () => { if (!$("home").hidden) showPage(); });

async function showHome() {
  const me = ++round;
  await loadDevices();
  if (me !== round) return;
  asking = null;
  $("login").hidden = true; $("home").hidden = false;
  showPage();
  clearInterval(devicesTimer);
  devicesTimer = setInterval(() => {
    if (!document.hidden) loadDevices().catch((e) => { if (e.status === 401) showLogin(); });
  }, 5000);
}

showHome().catch(showLogin);
