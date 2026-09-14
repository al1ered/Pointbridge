# Pointbridge Remote

The phone app (`android/`) controls a running Pointbridge over its tailnet. Pointbridge serves a small
HTTP API; the phone keeps one Server-Sent Events stream open for live state and sends commands with
POST. Everything the phone changes goes through the same code paths as the desktop UI, on the UI thread.

## Connecting

- **Network.** The server binds loopback (`127.0.0.1`, so an emulator reaches it at `10.0.2.2`) and every
  Tailscale address on the machine (interfaces carrying `100.64.0.0/10` or `fd7a:115c:a1e0::/48`
  addresses). It never binds a LAN or public interface. Tailscale addresses are re-checked every 5 s,
  so starting Tailscale after Pointbridge works. WireGuard encrypts the traffic, so the API is plain HTTP.
- **Port.** `47821` unless `port=` is set in `remote.properties` at the root of the data folder (see [Projects](#projects)).
- **Enabling.** Off until the user turns on phone access in the desktop's *Connect phone* dialog; the
  choice persists as `enabled=true`.
- **Token.** 24 random bytes, base64url without padding, stored as `token=` in
  that `remote.properties` (owner read/write only; one pairing for every project). *Reset pairing* issues a new one and
  disconnects every phone.
- **Pairing.** The dialog shows a QR code for
  `pointbridge://pair?host=<ip>[,<ip>...]&port=<port>&token=<token>&name=<hostname>`. Hosts are the
  Tailscale IPv4 addresses first, then the MagicDNS name when known. The phone tries them in order.
- **Auth.** Every request carries `Authorization: Bearer <token>`; tokens are compared in constant time.
  A missing or wrong token gets `401`. After 10 failures from one address within a minute, that address
  gets `429` for a minute.

## Conventions

- JSON bodies and responses, UTF-8. Timestamps are epoch milliseconds.
- Commands answer `200 {"ok":true,"message":"…"}` or `200 {"ok":false,"error":"…"}` when Pointbridge
  refuses (for example, editing the team during a run). `message`/`error` is the toast the desktop
  showed for that action, if any. Malformed requests get `400 {"ok":false,"error":"…"}`.
- `instance` is random per desktop launch. When it changes, the phone drops cached messages and
  sequence numbers.
- File paths are relative to the project folder, `/`-separated. Absolute paths, `..`, hidden paths (any
  segment starting with `.`, which keeps `.git` and any older `.pointbridge` folder out of reach) and
  paths that resolve outside the project (symlinks included) get `403`.

## Reads

### `GET /v1/hello`
`{"protocol":1,"instance":"…","name":"<hostname>","project":"<folder name>","path":"<absolute path>"}`

### `GET /v1/state`
The snapshot, the same object the `state` event carries:

```json
{
  "instance": "…",
  "project": {"name": "pointbridge", "path": "/home/…/pointbridge", "branch": "master"},
  "run": {"busy": false, "status": "Ready", "startedAt": 0, "isolated": true},
  "settings": {"theme": "pointbridge-dark", "backdrop": "gravity", "sounds": "normal",
               "reducedMotion": false, "isolateRuns": true, "discussionRounds": 1},
  "providers": [{"id": "claude", "label": "Claude Code", "icon": "claude", "modelHint": "Default (e.g. opus, sonnet)",
                 "models": [{"label": "Default", "value": ""}, {"label": "Opus", "value": "opus"}],
                 "efforts": [{"label": "Default", "value": ""}, {"label": "High", "value": "high"}]}],
  "team": {
    "rootId": "b1", "unsaved": false,
    "agents": [{"id": "lead", "name": "Project lead", "provider": "claude", "model": "", "role": "…",
                "parent": "", "effort": "high", "args": "--add-dir ../shared", "icon": "claude",
                "x": -14.0, "y": 0.0, "status": "Working", "doing": "Editing Foo.java"}],
    "bubbles": [{"id": "b1", "name": "Management", "parent": "", "parents": [], "lead": "lead", "members": ["lead", "planner"],
                 "x": 0.0, "y": 0.0}]
  },
  "chats": [{"key": "bubble:b1", "title": "Management", "group": true, "bubble": "b1", "agent": null,
             "count": 12, "lastSeq": 11, "epoch": 0, "team": null, "typing": ["planner"], "working": false,
             "last": {"seq": 11, "author": "planner", "authorName": "Planner", "kind": "TEXT", "at": 0, "text": "…"}}],
  "changes": {"state": "READY", "folder": "…", "branch": "…", "adds": 10, "dels": 2, "truncated": false,
              "message": null, "applyable": true, "count": 1,
              "files": [{"code": "M", "badge": "M", "path": "src/Foo.java", "from": null, "adds": 3, "dels": 1, "binary": false}]}
}
```

- `status` and `doing` are `null` when an agent is idle.
- `providers` lists every CLI an agent can run, in the desktop editor's order (claude, codex, opencode, qwen),
  with its model presets and effort levels, so the phone's agent editor mirrors the desktop's. The first
  model and the first effort are always *Default* with value `""` (the CLI's default). A provider with only
  that one effort (Qwen Code) has no effort setting. The model field accepts any text; presets are
  suggestions. `modelHint` is the model field's placeholder.
- `effort` is one of the provider's effort values (`""` for the default). `args` is the agent's extra
  command-line arguments as typed, shell-style (`""` for none).
- `parents` lists the bubbles that control a bubble, in order: any of them can hand it jobs (a shared team
  has several). The first is its main controller, which reporting lines follow; `parent` repeats it (or
  `""`) for older phones. The main bubble's list is empty. The graph never has loops.
- `icon` is the provider icon name from `Icons.provider(provider, model)` without the `providers/`
  prefix: claude, openai, gemini, qwen, mistral, grok, deepseek, opencode.
- `x`/`y` are world units (rounded to 0.5) as the desktop's physics has them right now. Bubble `x`/`y` is
  the anchor its members float around. Agents drift constantly, so movement between `state` events arrives
  as `positions` events.
- `chats` is in the desktop list's order: bubbles from the main bubble down, each followed by its
  members, lead first, each bubble once even when it is shared. `last` is `null` for an empty thread; its
  `text` is cut to 300 characters. `lastSeq` is -1 for an empty thread.
- **A bubble with one member has no group chat row**: its agent's row is that team's chat, and the rows
  follow the desktop exactly (the group row comes back when a second agent joins). Everything for such a
  team lands in the agent's chat: jobs, reports and typing the runner would put in `bubble:<id>`, and any
  group history saved before the bubble shrank, merged in time order. When a thread is rebuilt like this
  its sequence numbers restart and `epoch` goes up: reload that chat from `/v1/chat`.
- `team` is set on an agent's row when a message there is a request to a team: the agent is alone in its
  bubble and that bubble controls other bubbles (it's the bubble id). Otherwise it is `null` and the chat
  is a direct chat.
- `changes` is `null` until the Live panel has scanned. `applyable` is true when the last run worked in
  an isolated worktree, no run is active, and there are changes. `count` is the number of changed files;
  `files` holds the first 100 (`truncated` is set when there are more): fetch `/v1/changes` for the rest.

### `GET /v1/changes`
The `changes` object with up to 2000 files (or `null` before the first scan).

### `GET /v1/chat?key=<key>&before=<seq>&limit=<n>`
`{"key":"…","epoch":0,"messages":[{"seq":0,"author":"user","authorName":"You","kind":"TEXT","at":0,"text":"…","attachments":[…]}],"hasMore":false}`
A one-member bubble's `bubble:<id>` key reads its agent's chat, and `key` is then that agent's key. Newest last. `before` is exclusive and defaults to the end; `limit` defaults to 200, max 500. Authors
are `user`, `system`, an agent id, or `bubble:<id>`. `attachments` is left out when a message has none;
see [Attachments](#attachments). A message can have attachments and empty `text`. The snapshot's `last`
carries `attachments` too.

### `GET /v1/attachment?id=<id>`
The attachment's bytes with its content type and `Content-Disposition: inline; filename*=UTF-8''<name>`.
Honours a single `Range: bytes=…` (answering `206`) so videos can seek. Unknown ids get `404`.

### `GET /v1/attachment/thumb?id=<id>&size=<px>`
A JPEG whose longer side is at most `size` pixels (default 480, 64 to 1600), for `image` attachments and,
when `ffmpeg` is installed, the first frame of `video` ones. `404` when there is no thumbnail.

### `GET /v1/activity?limit=<n>&agent=<id>`
`{"rows":[{"seq":0,"agent":"ui","kind":"edit","detail":"…","path":"src/Foo.java","at":0}]}`
Newest last. `limit` defaults to 300. Kinds match the desktop: message, think, read, search, edit,
command, task, report, handoff, error.

### `GET /v1/output?limit=<n>&agent=<id>`
`{"lines":[{"seq":0,"agent":"ui","text":"…"}]}` Raw CLI output lines, newest last. `limit` defaults to
400; each line is cut to 2000 characters.

### `GET /v1/files?path=<dir>`
`{"path":"src","entries":[{"name":"Foo.java","dir":false,"size":1234}]}` Folders first, then
case-insensitive by name. Hidden entries (`.`-prefixed) and backups (`~`-suffixed) are skipped, as in
the project tree, and so are symlinks that lead outside the project. `path` defaults to the project root.

### `GET /v1/file?path=<file>`
```json
{"path": "src/Foo.java", "lang": "JAVA", "langName": "Java", "size": 1234, "binary": false, "image": false,
 "truncated": false, "lines": ["…"], "spans": [[0, 6, 1, 7, 10, 2]], "markers": [0, 1, 2]}
```
- `spans[i]` holds the syntax spans for `lines[i]` as flat `start, end, kind` triples from
  `Syntax.tokenize`, with the state carried across lines.
- `kind` indexes Syntax's kinds: 0 text, 1 keyword, 2 type, 3 function, 4 string, 5 number,
  6 comment, 7 constant, 8 annotation, 9 punctuation, 10 tag, 11 attribute, 12 property, 13 escape,
  14 heading, 15 link, 16 variable, 17 operator.
- `markers[i]` is the git gutter state from `CodeDiff`: 0 none, 1 added, 2 modified.
- Files over 2 MB or 20 000 lines are cut there, with `truncated` set.
- A file with a NUL byte in its first 8 KB is `binary` and has no lines. PNG, JPEG, GIF and WebP files
  are also `image`: fetch them from `/v1/raw`.
- `hash` is the SHA-256 (hex) of the file's bytes, for saving back (see [Editing](#editing)); `null` only for
  files over 64 MB. `eol` is `"\n"` or `"\r\n"` (what the file mostly uses). A file that ends with a line
  break has an empty last entry in `lines`, so joining `lines` with `eol` rebuilds the text; `finalNewline`
  says whether it ends with one. `editable` is false for binary, image and truncated files, files over 4 MB
  and files Pointbridge can't write.

### `GET /v1/raw?path=<file>`
The file's bytes with its content type. Only for `image` files up to 8 MB.

### `GET /v1/diff?path=<file>`
`{"path":"…","text":"<unified diff>"}` The file's diff in the scanned changes folder (`git diff HEAD`,
or the whole file as added for untracked files and repositories without commits). Only paths in the
scanned changes are served (`404` otherwise, including before the first scan). Cut at 400 KB.

### `GET /v1/events`
`text/event-stream`. Events:

| event | data |
|---|---|
| `state` | the snapshot. Sent on connect, then whenever something other than positions changes; checked at most 4 times a second |
| `positions` | `{"agents":{"lead":[-14.0,0.0]},"bubbles":{"b1":[0.0,0.0]}}` when only positions moved (same 4 Hz check) |
| `messages` | `{"key":"…","messages":[…]}` messages appended since the last event, same shape as `/v1/chat` |
| `activity` | `{"rows":[…]}` new activity rows |
| `output` | `{"lines":[…]}` new output lines, at most 400 per event |
| `run` | `{"busy":false,"status":"Done","startedAt":0,"endedAt":0}` sent when a run starts or ends, for notifications |

Every 15 s the server sends a `: ping` comment. The phone reconnects with backoff when the stream drops
and reloads `/v1/state` on reconnect.

## Commands (`POST`)

| path | body | does |
|---|---|---|
| `/v1/chat/send` | `{"key","text","attachments"?:["id",…]}` | as the desktop composer: a bubble key requests that team; an agent key is a direct chat, or a request to its team when the row has `team` (a one-member bubble's key does the same as its agent's key). `text` may be empty when there are attachments (at most 10, ids from `/v1/attachments`). Refused while a run is active |
| `/v1/attachments` | the file's raw bytes | uploads a file for a later send (not JSON: see [Attachments](#attachments)). Answers `data:` the attachment |
| `/v1/feedback` | `{"key","attachment","marks":[{"x","y","w","h","note"}],"text"?}` | *Send feedback*: draws the numbered marks onto a copy of the image, stores it as a new attachment and sends it to `key` like `/v1/chat/send`, with the notes written out under `text`. Marks are in the image's pixels; at least one, at most 50. Answers `data:` the new attachment |
| `/v1/capture` | `{"url","width"?,"height"?,"full"?}` | screenshots a web page on the PC with headless Chrome (`width`×`height` CSS pixels, default 1440×900; `full` captures the whole page height) into a new attachment. Only http and https pages (an address without a scheme gets `https://`, or `http://` for localhost and IP addresses). Answers `data:` the attachment, or `ok:false` when the address isn't one, no Chrome is installed or the page fails to load |
| `/v1/capture/screen` | `{}` | screenshots the PC's screen (`grim` on Wayland) into a new attachment. Answers `data:` the attachment |
| `/v1/run/stop` | `{}` | stops the run |
| `/v1/team/save` | `{}` | saves the team and bubbles |
| `/v1/agent/add` | `{"bubble"?, "name", "provider", "model"?, "role"?, "effort"?, "args"?}` | adds an agent: into `bubble`, or into a new bubble under the main one when absent. Placed beside the bubble. Answers `data: {"id"}` |
| `/v1/agent/update` | `{"id","name","provider","model"?,"role"?,"effort"?,"args"?}` | like the agent editor's Save. Leaving out `effort` or `args` keeps the agent's current value; an effort the new provider doesn't offer is then cleared |
| `/v1/agent/remove` | `{"id"}` | like *Remove agent* |
| `/v1/agent/lead` | `{"id","lead"?:true\|false}` | the *Team lead* switch: `true` (the default) makes the agent its team's lead; `false` hands the lead to the next member. No change (and no `message`) when it already is or isn't the lead; refused for an agent alone in its team |
| `/v1/agent/drop` | `{"ids":[…], "bubble"?:"…", "x", "y"}` | a canvas drop, mirroring `CanvasView.releaseAgents`: into `bubble` when given, else a new bubble at `x,y` (a bubble's whole membership just moves) |
| `/v1/bubble/move` | `{"id","x","y"}` | moves a bubble's anchor, as dragging it does |
| `/v1/bubble/rename` | `{"id","name"}` | |
| `/v1/bubble/parent` | `{"id","parent":null\|"…"}` | `parent:"x"` makes x the only controller; `parent:null` is *Detach from all controllers* |
| `/v1/bubble/parents` | `{"id","parents":["…"]}` | *Controlled by…*: replaces the controllers, in order (duplicates dropped; `[]` detaches). Refused as a whole, with the desktop's reason as `error`, when an id is unknown, the bubble is listed as its own controller, the bubble is the main bubble, or a controller already reports to the bubble (a loop). `message` is the desktop's toast: “A” now has power over “B”, “B” now takes jobs from “A” and “C”, or “B” no longer reports to a bubble |
| `/v1/bubble/main` | `{"id"}` | *Make main bubble* |
| `/v1/bubble/group` | `{"ids":[…],"name"}` | *Group selection into bubble* |
| `/v1/changes/apply` | `{}` | *Apply to project* for an isolated run (no confirm step; the phone asks first) |
| `/v1/settings` | any of the `settings` keys | applies and saves each, as the Settings dialog does |

`provider` must be an id from `providers` and `effort` one of that provider's effort values, else `400`.
`args` must split shell-style (no unclosed quote or trailing backslash), else `400` with the reason.

Remote edits play the same sounds on the desktop as the equivalent clicks.

## Attachments

Files in chats: photos and screenshots, screen recordings, marked-up feedback, any other file.

- **Object.** `{"id","name","type","kind","size","w","h"}`. `id` matches `[A-Za-z0-9_-]{1,64}`; `name` is the
  file name shown (and the name agents see); `type` is the MIME type; `kind` is `image` (PNG, JPEG, GIF,
  WebP), `video` (MP4, WebM, MOV, MKV) or `file`; `size` is bytes; `w`/`h` are pixels for images (and videos
  when known), else `0`.
- **Upload.** `POST /v1/attachments` with the raw bytes as the body, the MIME type as `Content-Type` and
  the file name, percent-encoded UTF-8, as `X-Filename`. At most 64 MB (`413` beyond). An upload that no
  message uses within a day is deleted.
- **Storage.** `attachments/<id>/<name>` in the project's workspace in the data folder, never in the project.
  Attachments are only ever served by id, never by path. A chat message's line in the workspace's `chats/`
  stores its attachment objects; older lines without them load as
  before.
- **Agents read them.** A message with attachments reaches agents as its text followed by the absolute
  path, type and size of each file; every provider is started so it may read that folder.
- **Agents share files.** An agent adds files to what it posts (a chat reply, a report, a job) with a line
  `ATTACH: <path>` per file, absolute or relative to its working folder. Pointbridge removes those lines,
  copies each file that exists (at most 64 MB, at most 10 per message) into the store and attaches it; a
  path that can't be attached becomes a note in the message instead.

## Screen

The phone can watch the laptop's screen live and drive its mouse and keyboard.

- **Opt-in.** Off until the user turns on *Let the phone see and control this laptop* in the desktop's
  *Connect phone* dialog; it persists as `screen=true`. While off, every endpoint below answers `403`.
  *Reset pairing* keeps the switch but, like everything else, needs the new token.
- **Capture.** Pointbridge's own capture, not OBS: the desktop portal's screen cast (PipeWire), the
  cursor drawn into the picture, encoded with GStreamer. The cast is read from shared memory when the
  compositor offers it, else from DMA-BUF buffers imported with OpenGL (niri offers only those; the
  multi-plane CCS layouts are skipped), scaled on the GPU. The encoder is VA-API on the integrated GPU when
  present, else NVENC, else x264. Frames go to the encoder at a steady rate, the newest one repeated while the
  screen is still (such compositors only send a frame when something changes). The helper remembers the
  source that last worked, and moves one that crashed to the end. It never renders through PRIME offload.
  The portal asks once, at the laptop, when the user clicks *Set up screen sharing* in the same dialog;
  the permission is kept (a restore token in `~/.local/state/pointbridge/`, owner-only, shared by every
  project), so later sessions start unattended. It never touches OBS or its settings.
- **Indicator.** While a phone watches, the desktop shows a *… is watching* pill with *Stop*
  (*… has control* once input has arrived). *Stop* ends every stream and turns the switch off, so a phone
  can't simply reconnect.
- **Notifications.** Phones are told apart by address and named from Tailscale (`tailscale whois`). A phone's
  session lasts while it has a stream or input open and for 60 s after, so retries and reconnects stay one
  session. Each session posts one desktop notification, a phone at most one every 30 minutes. The
  notification and the pill offer *Trust*: a trusted phone never notifies again (the pill still shows it).
  Trusted phones are kept in `remote.properties` as `trusted.<address>=<name>` and listed in *Connect phone*
  with *Forget*. *Reset pairing* forgets them all.
- **Lock screen.** Input works while the laptop is locked, so the phone can unlock it.

### Snapshot
The snapshot gains `"screen": {"enabled": false, "ready": false, "live": false, "viewers": 0,
"control": false, "width": 3840, "height": 2400, "pointerSpeed": "normal", "reason": null}`. `enabled` is the switch; `ready` means
set up and the tools are installed; `live` that a stream is running; `control` that input arrived in the
last 10 s; `width`/`height` the captured screen in pixels (0 before the first setup); `reason` says why it
isn't ready (for the phone to show), else `null`; `pointerSpeed` is the desktop's *Pointer speed*
setting (`slow`, `normal` or `fast`).

### `GET /v1/screen/stream`
`200 video/h264`, chunked: a raw H.264 Annex-B elementary stream (Baseline or Main, no B-frames), one access
unit per frame, each starting with an access unit delimiter. Every client's stream begins with SPS, PPS
and an IDR, whatever point the capture is at. IDRs every second, about 30 fps, longer side at most 1920
px (`max` from 320 to 1920 asks for a smaller stream while it is the only viewer), about 6 Mbps. Headers
`X-Screen-Width`/`X-Screen-Height` repeat the captured size. The capture starts with the first viewer
and stops 20 s after the last one leaves. `503 {"ok":false,"error":"…"}` when it can't start (not set up,
portal refused, GStreamer missing). A slow client whose backlog passes 2 s of video is skipped ahead to
the next IDR rather than falling behind.

### `POST /v1/screen/input`
The body is newline-delimited JSON, one event per line, read as it arrives: keep the request open and
flush a line per event. Answers `{"ok":true,"applied":12,"skipped":0}` when the body ends (lines that aren't
JSON count as skipped). Events:

| event | does |
|---|---|
| `{"t":"stick","x":0.4,"y":-1,"speed":1}` | joystick deflection, each −1..1 (y down). The pointer glides at a speed that grows with the deflection to the power 2.5, up to the *Pointer speed* setting's top speed (Slow 450, Normal 900, Fast 1800 px/s, before the desktop's pointer acceleration), times the optional `speed` factor (0.25–4, default 1, for a slider on the phone). It's integrated on the laptop at its refresh rate, so it moves smoothly whatever the network does. It stops 300 ms after the last `stick` event, so resend it every 100 ms while held; `x:0,y:0` stops at once |
| `{"t":"move","dx":12.5,"dy":-3}` | relative pointer movement in screen pixels (fractions carry over). Like the stick, it goes through the laptop's pointer acceleration, so distances are approximate |
| `{"t":"to","x":0.5,"y":0.25}` | puts the pointer at that fraction of the captured screen (tap to place) |
| `{"t":"wheel","dx":0,"dy":1.5}` | scrolls by wheel notches, fractions allowed (sent as high-resolution wheel events). `dy>0` scrolls the content down, as rolling a wheel toward you does; `dx>0` scrolls right |
| `{"t":"button","b":"left","down":true}` | `left`, `right` or `middle`, pressed or released |
| `{"t":"key","key":"KEY_A","mods":["ctrl"]}` | holds the modifiers (`ctrl`, `shift`, `alt`, `super`), presses and releases the key, releases the modifiers. `key` is a Linux input key name (`KEY_ENTER`, `KEY_ESC`, `KEY_F5`, `KEY_LEFT`, `KEY_SPACE`, …); the character it types follows the laptop's keyboard layout |
| `{"t":"key","key":"KEY_LEFTMETA","down":true}` | with `down` present, only presses (`true`) or releases (`false`) the key, for holding a key while others are pressed |
| `{"t":"text","text":"firefox"}` | types the text key by key as a US keyboard would (shift for capitals and symbols); characters it can't type are skipped. At most 1000 characters per event |
| `{"t":"release"}` | releases every button and key and stops the stick |

Everything held is released when the request ends, the phone's stream closes, or the switch is turned
off. An unknown event or key name is skipped. `403` while the switch is off; `503` when input can't be
injected (no access to `/dev/uinput`).

### `POST /v1/screen/stop`
`{}`: ends the stream for every viewer.

## Builds

Build configurations run the project's build tool on the PC (Gradle first: the project's `gradlew`), with
live output, parsed problems and a result the phone is notified about.

### Snapshot
The snapshot gains `"build": {"tool": "gradle", "jdk": "/usr/lib/jvm/java-21-openjdk", "configs": [{"id": "deploy",
"name": "Deploy", "command": "./gradlew deploy", "custom": false}], "running": null, "last": null}`. `tool` is `null` when no
build tool was found (configs can still be custom commands). `custom` marks shortcuts the user saved (removable);
the others are detected from the project. `prefix` is what typed Gradle tasks run with, `"./gradlew"` (or `"gradle"`
without a wrapper), or `null` outside a Gradle project: see *Typed commands*. `running` is `{"config", "name",
"startedAt"}` while a build runs; `last` is `{"config", "name", "ok", "exit", "startedAt", "endedAt",
"problems", "stopped"}` for the latest finished one (`stopped` when it was stopped, which is never `ok`).

### `GET /v1/build/output?limit=<n>`
`{"lines":[{"seq":0,"text":"> Task :compileJava","err":false}]}` for the current or latest build, newest
last. `limit` defaults to 500; lines are cut to 2000 characters. `seq` keeps counting across builds (a new build's
output replaces the old, starting above the last `seq`). The build's stdout and stderr are one stream so they stay in
order; `err` marks lines that report a failure (compiler errors, `FAILURE:`, `BUILD FAILED`). The first line is the
command with its `JAVA_HOME`, the last says how it ended.

### `GET /v1/build/problems`
`{"problems":[{"severity":"error","path":"src/main/java/Foo.java","line":12,"col":5,"message":"…"}]}`
from the latest build: compiler errors and warnings with project-relative paths (`path` is `null` for
problems without a file, like Gradle's *What went wrong*).

### Events
`build` on `/v1/events`: `{"lines":[…]}` new output lines, and `{"done":{"config","name","ok","exit",
"endedAt","problems","stopped"}}` once when a build finishes. A one-off command's `config` is `"once"` and its `name` is the
command. The configurations follow the open project (see Projects).

### Typed commands
A `command` sent to `/v1/build/run` or `/v1/build/config/add` is resolved before it runs or is saved; phones show
the same preview. The input is trimmed; blank, multi-line or over 2000 characters is refused.

1. When `prefix` is `null` (not a Gradle project), it runs as typed, with `sh -c` in the project folder.
2. A first word of `./gradlew` or `gradlew` runs the wrapper: the command becomes `./gradlew` plus the rest.
3. Otherwise, if the line has shell syntax (`&&`, `||`, `|`, `;`, `<`, `>`, a backtick or `$(`), its first word
   contains `/`, or its first word is one of `gradle sh bash zsh env sudo time cd echo printf cat ls rm cp mv mkdir
   touch chmod find grep sed awk curl wget tar unzip sleep kill pkill java javac git make mvn npm npx pnpm yarn node
   python python3 cargo go docker adb true false`, it runs as typed, with `sh -c`.
4. Anything else is Gradle tasks and arguments: `prefix` + a space + the input. `clean build --info` becomes
   `./gradlew clean build --info`; `test` is the Gradle task.

A Gradle command (rules 2 and 4 without shell syntax) runs the wrapper directly with its arguments split
shell-style (quotes group words; an unclosed quote is refused) and `--console=plain` added. The resolved command is
what a one-off build's `name` and a saved shortcut's `command` show. Gradle's JDK choice applies to every
command in a Gradle or Maven project.

### Commands (`POST`)

| path | body | does |
|---|---|---|
| `/v1/build/run` | `{"config":"id"}` or `{"command":"./gradlew clean build"}` | starts that configuration, or a one-off command run in the project folder like a custom configuration (the same JDK choice for Gradle). Refused while another build runs |
| `/v1/build/stop` | `{}` | stops the running build (its whole process tree) |
| `/v1/build/config/add` | `{"name","command"}` | saves a shortcut for this project (any command, e.g. `runClient --args="--username Dev"`), stored resolved (see *Typed commands*) and chosen for Run on the desktop. Answers `data: {"id"}`. `400` when `name` or `command` is blank; refused when the name is taken by any configuration (case-insensitive), is over 80 characters, or the command can't be resolved |
| `/v1/build/config/remove` | `{"id"}` | removes a saved shortcut. Refused for detected configurations |

## Projects

Every project is its own workspace: its team, chats, attachments, build configurations, open tabs, Live
history and run history belong to it, and switching projects swaps all of that. Phone pairing, screen
sharing and app settings (theme, sounds, motion) are global.

- **Data folder.** Workspaces live under a data folder the user picks on the desktop (default
  `~/.local/share/pointbridge/projects/`), one folder per project named after it, never inside the project
  itself. Global state (`remote.properties`, the project index, settings) sits at the data folder's root.
- **Index.** Projects the user has opened, plus project folders found directly under `~/Projects`,
  `~/IdeaProjects`, `~/dev`, `~/src` and `~/code` (a folder with `.git`, a Gradle or Maven build,
  `package.json`, `Cargo.toml` or `go.mod`). A found folder gets a workspace the first time it's opened.
  The desktop's *Project* menu lists the same index.
- The snapshot's `project` gains `"id"`: stable for a project, different for every other. When it
  changes, the phone drops cached chats, activity, output and build output, like an `instance` change.
- The snapshot gains `"projects": [{"id", "path": "/home/…/nilmod", "name": "nilmod", "current": false,
  "opened": 0, "tool": "gradle"}]`: the open project first, then by last opened (`opened`, 0 for never),
  then by name. `id` is `null` for found folders never opened. `tool` is the build tool found (`gradle`,
  `maven`, `npm`, `cargo`, `go`) or `null`.

| path | body | does |
|---|---|---|
| `/v1/project/open` | `{"path"}` | saves the current workspace and opens that project's (creating it the first time). `path` must be in the index or an existing directory under the home folder with no hidden folder (a name starting with `.`) on the way (it's then added). Refused while a team run or a build is active, or while the desktop's code view has unsaved edits |

## Editing

The phone edits project files; saves go through the desktop, which reloads any code view showing the file.

| path | body | does |
|---|---|---|
| `/v1/file/save` | `{"path","text","hash","force"?}` | writes `text` (UTF-8, exactly as sent; a byte order mark the file had is kept) if the file still has `hash`, atomically, keeping its permissions. Answers `data: {"hash"}` with the new hash and `message` the desktop's toast. When the file changed on the PC since `hash`: `ok:false` with `data: {"conflict": true, "hash": "<current>"}` (send `force:true` to overwrite; `hash` may then be left out). Refused when the desktop has the file open with unsaved changes, and for binary files. At most 4 MB. The path rules are those of the reads |
| `/v1/file/create` | `{"path","text"?}` | creates a new file (and missing folders) under the same path rules. Refused when it exists. Answers `data: {"hash"}` |
| `/v1/complete` | `{"path","text","line","col","lang"?}` | completion at a 0-based `line`/`col` of the unsaved `text` (at most 1 MB). The file doesn't have to exist yet. `lang` overrides the language told from the file name (a `lang` name from `/v1/file`, e.g. `KOTLIN`). Answers `data: {"prefix":"get","items":[{"label":"getName()","insert":"getName()","kind":"method","detail":"String  Player","import":null,"caret":null}]}` |

`/v1/complete` items, best first, at most 50:
- `kind` is `keyword`, `class`, `interface`, `enum`, `method`, `field`, `variable`, `constant`, `property`,
  `function`, `module`, `snippet` or `word`.
- `prefix` is the identifier part before the cursor that `insert` replaces. `detail` is a short type or
  container hint (or `null`).
- `import` is set when accepting the item should also add that import (Java and Kotlin), or `null`.
- `caret` is where the caret goes within `insert` after accepting (inside the parentheses of a call that
  takes arguments), or `null` for its end. When a `(` already follows the cursor, a call's `insert` is just
  its name.
- Sources, best first: locals and parameters declared before the cursor; members of the enclosing type
  and its supertypes; the file's own declarations; the project's declarations for the file's language
  (Java, Kotlin and Groovy see each other; JavaScript/TypeScript; Python); JDK classes (Java, Kotlin,
  Groovy); the language's keywords; other words in `text`. After a `.`, the receiver's members come first
  when its type can be told from the text (a local, a parameter, a field, a class name, `this`, `super`,
  or a call whose return type is known, through JDK types too); for a receiver it can't place (a library
  type) it offers what the file already uses on that receiver. Private members only show inside their
  type. The project index covers `src`, `buildSrc`, subprojects' `src` and the build scripts for Gradle
  and Maven projects, the whole folder otherwise (minus build output), and refreshes in the background.
