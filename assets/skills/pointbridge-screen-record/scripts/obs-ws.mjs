#!/usr/bin/env node
// A tiny obs-websocket (protocol 5, built into OBS 28+) client: sends one request to the running OBS and prints the
// response data as JSON. Reads the port and password from OBS's own obs-websocket settings.
//   obs-ws.mjs GetRecordStatus
//   obs-ws.mjs StopRecord
//   obs-ws.mjs SetCurrentProgramScene '{"sceneName":"Screen"}'
// OBS_WEBSOCKET_URL and OBS_WEBSOCKET_PASSWORD override the settings. Exit status 0 on success, 1 when OBS refused
// the request (its reason on stderr), 2 when OBS couldn't be reached.
import { createHash } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

const [requestType, data] = process.argv.slice(2);
if (!requestType || requestType === "-h" || requestType === "--help") {
  console.error("Usage: obs-ws.mjs <RequestType> [request data as JSON]");
  process.exit(2);
}
const unreachable = (message) => { console.error(`obs-ws: ${message}`); process.exit(2); };
if (typeof WebSocket !== "function") unreachable(`Node ${process.version} has no built-in WebSocket; Node 22 or newer is needed`);

let requestData;
try {
  requestData = data ? JSON.parse(data) : undefined;
} catch {
  unreachable("the request data isn't valid JSON");
}

const configFile = join(process.env.XDG_CONFIG_HOME || join(homedir(), ".config"), "obs-studio/plugin_config/obs-websocket/config.json");
let config = {};
if (existsSync(configFile)) {
  try { config = JSON.parse(readFileSync(configFile, "utf8")); } catch { /* use defaults */ }
}
const url = process.env.OBS_WEBSOCKET_URL || `ws://127.0.0.1:${config.server_port || 4455}`;
const password = process.env.OBS_WEBSOCKET_PASSWORD ?? (config.auth_required === false ? "" : config.server_password || "");
if (!process.env.OBS_WEBSOCKET_URL && config.server_enabled === false)
  unreachable("the WebSocket server is turned off in OBS (Tools, WebSocket Server Settings)");

const sha256 = (text) => createHash("sha256").update(text).digest("base64");
const timer = setTimeout(() => unreachable(`no answer from OBS at ${url} within 10 s`), 10000);
const socket = new WebSocket(url, "obswebsocket.json");
socket.onerror = () => unreachable(`could not connect to OBS at ${url} (is OBS open with its WebSocket server on?)`);
socket.onclose = (event) => unreachable(event.code === 4009 ? "OBS rejected the WebSocket password" : `OBS closed the connection (${event.code} ${event.reason || ""})`.trim());
socket.onmessage = (event) => {
  const { op, d } = JSON.parse(event.data);
  if (op === 0) {
    const identify = { rpcVersion: 1 };
    if (d.authentication) identify.authentication = sha256(sha256(password + d.authentication.salt) + d.authentication.challenge);
    socket.send(JSON.stringify({ op: 1, d: identify }));
  } else if (op === 2) {
    socket.send(JSON.stringify({ op: 6, d: { requestType, requestId: "pointbridge", requestData } }));
  } else if (op === 7 && d.requestId === "pointbridge") {
    clearTimeout(timer);
    socket.onclose = null;
    socket.close();
    if (!d.requestStatus.result) {
      console.error(`obs-ws: ${requestType} failed (${d.requestStatus.code})${d.requestStatus.comment ? `: ${d.requestStatus.comment}` : ""}`);
      process.exit(1);
    }
    console.log(JSON.stringify(d.responseData ?? {}));
    process.exit(0);
  }
};
