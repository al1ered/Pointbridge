#!/usr/bin/env node
// Loads a web page in headless Chrome at phone and desktop widths and reports what went wrong: console errors,
// uncaught exceptions, failed requests, horizontal overflow. Saves a screenshot per width. Talks to Chrome over the
// DevTools Protocol with Node's built-in WebSocket, so nothing needs installing.
import { spawn, execFileSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";

const USAGE = `Usage: web-check.mjs <url or file> [options]

  --widths 390,1440     viewport widths in CSS pixels (default 390,1440; under 600 is treated as a phone)
  --height N            viewport height (default 844 for phones, 900 otherwise)
  --full-page           screenshot the whole page height, not just the viewport
  --wait MS             extra time after the load event for late requests and animations (default 1000)
  --timeout MS          give up on a load after this long (default 30000)
  --color-scheme dark   emulate prefers-color-scheme (dark or light)
  --eval "JS"           evaluate an expression after loading and print the result (per width)
  --no-screenshots      only report
  --out DIR             where screenshots go (default: $TMPDIR/pointbridge-captures/web-<time>)
  --json                print the report as JSON

Exit status: 0 when nothing went wrong, 1 when the page logged errors, threw, had failed requests or
overflowed, 2 when it could not be loaded or checked at all.`;

function fail(message) {
  console.error(`web-check: ${message}`);
  process.exit(2);
}

const opts = { widths: [390, 1440], height: 0, fullPage: false, wait: 1000, timeout: 30000, scheme: "", eval: "", shots: true, out: "", json: false };
let target = "";
const argv = process.argv.slice(2);
for (let i = 0; i < argv.length; i++) {
  const a = argv[i], next = () => { if (i + 1 >= argv.length) fail(`${a} needs a value`); return argv[++i]; };
  switch (a) {
    case "--widths": opts.widths = next().split(",").map((w) => parseInt(w, 10)).filter((w) => w > 0); break;
    case "--width": opts.widths = [parseInt(next(), 10)]; break;
    case "--height": opts.height = parseInt(next(), 10); break;
    case "--full-page": opts.fullPage = true; break;
    case "--wait": opts.wait = parseInt(next(), 10); break;
    case "--timeout": opts.timeout = parseInt(next(), 10); break;
    case "--color-scheme": opts.scheme = next(); break;
    case "--eval": opts.eval = next(); break;
    case "--no-screenshots": opts.shots = false; break;
    case "--out": opts.out = next(); break;
    case "--json": opts.json = true; break;
    case "-h": case "--help": console.log(USAGE); process.exit(0);
    default:
      if (a.startsWith("--") || target) { console.error(USAGE); process.exit(2); }
      target = a;
  }
}
if (!target) { console.error(USAGE); process.exit(2); }
if (!opts.widths.length) fail("--widths needs at least one width");
if (typeof WebSocket !== "function") fail(`Node ${process.version} has no built-in WebSocket; Node 22 or newer is needed`);

// A bare path or a folder with index.html becomes a file:// URL; "localhost:3000" gets http://.
let url = target;
if (!/^[a-z][a-z0-9+.-]*:/i.test(target) || /^localhost:\d+/i.test(target)) {
  const local = resolve(target);
  if (existsSync(local)) url = pathToFileURL(existsSync(join(local, "index.html")) ? join(local, "index.html") : local).href;
  else url = `http://${target}`;
}

function findChrome() {
  const names = [process.env.CHROME, "google-chrome-stable", "google-chrome", "chromium", "chromium-browser", "chrome"].filter(Boolean);
  for (const name of names) {
    if (name.includes("/")) { if (existsSync(name)) return name; continue; }
    try { return execFileSync("sh", ["-c", `command -v "${name}"`], { encoding: "utf8" }).trim(); } catch { /* next */ }
  }
  fail("no Chrome or Chromium found (set CHROME=/path/to/chrome)");
}

// Chrome keeps a Unix socket in its temp folder and socket paths are limited to 108 bytes, so a long TMPDIR (agent
// sandboxes often set one) stops it at startup: the profile then lives under /tmp. Chrome's temp files go inside the
// profile, which is deleted afterwards.
const base = tmpdir().length > 60 && existsSync("/tmp") ? "/tmp" : tmpdir();
const profile = mkdtempSync(join(base, "pointbridge-web-check-"));
const chromeTmp = join(profile, "tmp");
mkdirSync(chromeTmp);
const extra = (process.env.POINTBRIDGE_CHROME_FLAGS || "").split(/\s+/).filter(Boolean);
const chrome = spawn(findChrome(), ["--headless=new", "--remote-debugging-port=0", `--user-data-dir=${profile}`, "--no-first-run",
  "--no-default-browser-check", "--disable-extensions", "--disable-component-update", "--disable-background-networking",
  "--hide-scrollbars", "--mute-audio", ...extra, "about:blank"],
  { stdio: ["ignore", "ignore", "pipe"], env: { ...process.env, TMPDIR: chromeTmp } });
let chromeLog = "", socket = null;
const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
const exited = new Promise((done) => chrome.once("exit", done));
const running = () => chrome.exitCode === null && chrome.signalCode === null;

// Closes Chrome properly (so it removes its own temp files), deletes the profile, then exits.
async function finish(code, message) {
  if (message) console.error(`web-check: ${message}`);
  if (running() && socket && socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify({ id: 0, method: "Browser.close" }));
  if (running()) await Promise.race([exited, sleep(3000)]);
  if (running()) { chrome.kill("SIGKILL"); await Promise.race([exited, sleep(2000)]); }
  try { rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 }); } catch { /* best effort */ }
  process.exit(code);
}
for (const signal of ["SIGINT", "SIGTERM"]) process.on(signal, () => finish(2, "interrupted"));

const endpoint = await new Promise((done, reject) => {
  const timer = setTimeout(() => reject(new Error("Chrome did not start within 20 s")), 20000);
  chrome.stderr.on("data", (chunk) => {
    chromeLog += chunk;
    const m = /DevTools listening on (ws:\/\/\S+)/.exec(chromeLog);
    if (m) { clearTimeout(timer); done(m[1]); }
  });
  chrome.on("exit", (code) => { clearTimeout(timer); reject(new Error(`Chrome exited (${code}): ${chromeLog.trim().split("\n").slice(-3).join(" ")}`)); });
}).catch((e) => finish(2, e.message));

// ── DevTools Protocol ──────────────────────────────────────────────────────
socket = new WebSocket(endpoint);
await new Promise((done, reject) => { socket.onopen = done; socket.onerror = () => reject(new Error("could not connect to Chrome")); }).catch((e) => finish(2, e.message));
let nextId = 1;
const pending = new Map();
const listeners = new Set();
socket.onmessage = (event) => {
  const msg = JSON.parse(event.data);
  if (msg.id && pending.has(msg.id)) {
    const { done, reject, method } = pending.get(msg.id);
    pending.delete(msg.id);
    msg.error ? reject(new Error(`${method}: ${msg.error.message}`)) : done(msg.result);
  } else if (msg.method) {
    for (const listener of listeners) listener(msg);
  }
};
function send(method, params = {}, sessionId) {
  const id = nextId++;
  socket.send(JSON.stringify({ id, method, params, sessionId }));
  return new Promise((done, reject) => pending.set(id, { done, reject, method }));
}

const clip = (text, max = 400) => { const s = String(text ?? "").replace(/\s+/g, " ").trim(); return s.length > max ? s.slice(0, max - 1) + "…" : s; };
const where = (frame) => frame && frame.url ? ` (${frame.url.split("/").pop() || frame.url}:${(frame.lineNumber ?? 0) + 1})` : "";

function describeRemote(arg) {
  if (!arg) return "";
  if (arg.type === "string") return arg.value;
  if (arg.value !== undefined) return JSON.stringify(arg.value);
  return arg.description ?? arg.type;
}

// Elements sticking out past the right edge, widest first: the usual cause of sideways scrolling on phones.
const OVERFLOW = `(() => {
  const vw = document.documentElement.clientWidth, over = document.documentElement.scrollWidth - vw;
  if (over <= 0) return { over: 0, culprits: [] };
  const out = [];
  for (const el of document.querySelectorAll("body *")) {
    const r = el.getBoundingClientRect();
    if (r.width === 0 || r.right <= vw + 1) continue;
    const parent = el.parentElement && el.parentElement.getBoundingClientRect();
    if (parent && parent.right > vw + 1) continue;
    const name = el.tagName.toLowerCase() + (el.id ? "#" + el.id : "") + (typeof el.className === "string" && el.className.trim() ? "." + el.className.trim().split(/\\s+/).slice(0, 2).join(".") : "");
    out.push({ element: name, right: Math.round(r.right), width: Math.round(r.width) });
  }
  out.sort((a, b) => b.right - a.right);
  return { over, culprits: out.slice(0, 5) };
})()`;

async function check(width) {
  const phone = width < 600;
  const height = opts.height || (phone ? 844 : 900);
  const { targetId } = await send("Target.createTarget", { url: "about:blank" });
  const { sessionId } = await send("Target.attachToTarget", { targetId, flatten: true });
  const s = (method, params) => send(method, params, sessionId);
  const result = { width, height, url, finalUrl: "", title: "", status: 0, loadMs: 0, console: [], exceptions: [], requests: [], overflow: null, screenshot: null, eval: undefined };
  let loaded = false;
  const requests = new Map();
  const listener = (msg) => {
    if (msg.sessionId !== sessionId) return;
    const p = msg.params;
    switch (msg.method) {
      case "Runtime.consoleAPICalled":
        if (p.type === "error" || p.type === "warning" || p.type === "assert")
          result.console.push({ level: p.type === "warning" ? "warning" : "error", text: clip(p.args.map(describeRemote).join(" ")) + where(p.stackTrace?.callFrames?.[0]) });
        break;
      case "Runtime.exceptionThrown": {
        const d = p.exceptionDetails;
        result.exceptions.push(clip(d.exception?.description?.split("\n")[0] ?? d.text) + where({ url: d.url, lineNumber: d.lineNumber }));
        break;
      }
      case "Log.entryAdded":
        if (p.entry.level === "error" && p.entry.source !== "console-api" && p.entry.source !== "network")
          result.console.push({ level: "error", text: clip(p.entry.text) + (p.entry.url ? ` (${p.entry.url})` : "") });
        break;
      case "Network.requestWillBeSent": requests.set(p.requestId, { url: p.request.url, type: p.type }); break;
      case "Network.responseReceived":
        // Redirects arrive as requestWillBeSent, so the first document response is the page itself.
        if (p.type === "Document" && !result.status) result.status = p.response.status;
        // Browsers ask for /favicon.ico on their own; a missing one isn't the page's fault.
        if (p.response.status >= 400 && !/\/favicon\.ico(\?|$)/.test(p.response.url)) result.requests.push({ url: p.response.url, status: p.response.status, type: p.type, error: p.response.statusText || "" });
        break;
      case "Network.loadingFailed": {
        const r = requests.get(p.requestId);
        if (!p.canceled) result.requests.push({ url: r?.url ?? "?", status: 0, type: p.type, error: p.blockedReason ? `blocked (${p.blockedReason})` : p.errorText });
        break;
      }
      case "Page.loadEventFired": loaded = true; break;
    }
  };
  listeners.add(listener);
  try {
    await Promise.all([s("Runtime.enable"), s("Log.enable"), s("Network.enable"), s("Page.enable")]);
    await s("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: phone ? 3 : 1, mobile: phone });
    if (phone) await s("Emulation.setTouchEmulationEnabled", { enabled: true, maxTouchPoints: 5 });
    if (opts.scheme) await s("Emulation.setEmulatedMedia", { features: [{ name: "prefers-color-scheme", value: opts.scheme }] });
    const started = Date.now();
    const nav = await s("Page.navigate", { url });
    if (nav.errorText) throw new Error(`could not load ${url}: ${nav.errorText}`);
    while (!loaded && Date.now() - started < opts.timeout) await sleep(50);
    result.loadMs = Date.now() - started;
    if (!loaded) result.console.push({ level: "error", text: `the load event did not fire within ${opts.timeout} ms` });
    await sleep(opts.wait);
    const info = await s("Runtime.evaluate", { expression: "({ title: document.title, url: location.href })", returnByValue: true });
    result.title = info.result.value?.title ?? "";
    result.finalUrl = info.result.value?.url ?? url;
    const overflow = await s("Runtime.evaluate", { expression: OVERFLOW, returnByValue: true });
    if (overflow.result.value?.over > 0) result.overflow = overflow.result.value;
    if (opts.eval) {
      const value = await s("Runtime.evaluate", { expression: opts.eval, returnByValue: true, awaitPromise: true });
      result.eval = value.exceptionDetails ? `threw: ${value.exceptionDetails.exception?.description ?? value.exceptionDetails.text}` : value.result.value ?? value.result.description;
    }
    if (opts.shots) {
      const shot = { format: "png" };
      if (opts.fullPage) {
        const metrics = await s("Page.getLayoutMetrics");
        const size = metrics.cssContentSize ?? metrics.contentSize;
        const full = Math.min(Math.ceil(size.height), 16000);
        await s("Emulation.setDeviceMetricsOverride", { width, height: Math.max(full, height), deviceScaleFactor: phone ? 3 : 1, mobile: phone });
        await sleep(200);
      }
      const { data } = await s("Page.captureScreenshot", shot);
      mkdirSync(opts.out, { recursive: true });
      result.screenshot = join(opts.out, `${phone ? "phone" : "desktop"}-${width}.png`);
      writeFileSync(result.screenshot, Buffer.from(data, "base64"));
    }
  } finally {
    listeners.delete(listener);
    await send("Target.closeTarget", { targetId }).catch(() => {});
  }
  return result;
}

if (!opts.out) {
  const now = new Date(), two = (n) => String(n).padStart(2, "0");
  const stamp = `${now.getFullYear()}${two(now.getMonth() + 1)}${two(now.getDate())}-${two(now.getHours())}${two(now.getMinutes())}${two(now.getSeconds())}`;
  opts.out = join(process.env.TMPDIR || tmpdir(), "pointbridge-captures", `web-${stamp}`);
}
opts.out = resolve(opts.out);

const results = [];
try {
  for (const width of opts.widths) results.push(await check(width));
} catch (e) {
  await finish(2, e.message);
}

const problems = (r) => r.console.filter((c) => c.level === "error").length + r.exceptions.length + r.requests.length + (r.overflow ? 1 : 0);
const total = results.reduce((n, r) => n + problems(r), 0);
if (opts.json) {
  console.log(JSON.stringify({ url, ok: total === 0, results }, null, 2));
} else {
  const lines = [];
  const first = results[0];
  lines.push(`${first.title ? `"${first.title}" ` : ""}${first.finalUrl || url}${first.status ? `  HTTP ${first.status}` : ""}`);
  for (const r of results) {
    lines.push("", `At ${r.width}×${r.height} (${r.width < 600 ? "phone" : "desktop"}), loaded in ${r.loadMs} ms:`);
    if (!problems(r) && !r.console.length) lines.push("  no errors, warnings, failed requests or overflow");
    for (const e of r.exceptions) lines.push(`  exception: ${e}`);
    for (const c of r.console) lines.push(`  console ${c.level}: ${c.text}`);
    for (const q of r.requests) lines.push(`  failed request: ${q.status ? `HTTP ${q.status}` : q.error} ${clip(q.url, 200)}`);
    if (r.overflow) {
      lines.push(`  overflows sideways by ${r.overflow.over}px; widest: ${r.overflow.culprits.map((c) => `${c.element} (right edge ${c.right}px)`).join(", ") || "unknown"}`);
    }
    if (r.eval !== undefined) lines.push(`  eval: ${typeof r.eval === "string" ? r.eval : JSON.stringify(r.eval)}`);
    if (r.screenshot) lines.push(`  screenshot: ${r.screenshot}`);
  }
  lines.push("", total === 0 ? "No problems found." : `${total} problem${total === 1 ? "" : "s"} found.`);
  console.log(lines.join("\n"));
}
await finish(total === 0 ? 0 : 1);
