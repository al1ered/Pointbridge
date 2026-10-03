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
  refuses (for example, editing an agent that is working). `message`/`error` is the toast the desktop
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
  "run": {"busy": false, "status": "Ready", "startedAt": 0, "isolated": true,
          "jobs": [{"id": "j3", "key": "agent:ui", "title": "Round the panel corners", "team": false, "startedAt": 0, "working": ["ui"], "queued": []}]},
  "settings": {"theme": "pointbridge-dark", "backdrop": "gravity", "sounds": "normal",
               "reducedMotion": false, "isolateRuns": true, "discussionRounds": 1, "budget": false,
               "effortFromDifficulty": false},
  "limits": {"fiveHourPct": 62, "sevenDayPct": 18, "resetsAt": 0},
  "caps": ["stopModes", "limits", "questions"],
  "providers": [{"id": "claude", "label": "Claude Code", "icon": "claude", "modelHint": "Default (e.g. opus, sonnet)",
                 "models": [{"label": "Default", "value": ""}, {"label": "Opus", "value": "opus"}],
                 "efforts": [{"label": "Default", "value": ""}, {"label": "High", "value": "high"}]}],
  "team": {
    "rootId": "b1", "unsaved": false,
    "agents": [{"id": "lead", "name": "Project lead", "provider": "claude", "model": "", "role": "…",
                "parent": "", "effort": "high", "args": "--add-dir ../shared", "routes": false, "native": false, "warning": null, "icon": "claude",
                "x": -14.0, "y": 0.0, "status": "Working", "doing": "Editing Foo.java"}],
    "bubbles": [{"id": "b1", "name": "Management", "parent": "", "parents": [], "talk": [], "lead": "lead", "members": ["lead", "planner"],
                 "x": 0.0, "y": 0.0},
                {"id": "b2", "name": "Ui", "parent": "b1", "parents": ["b1"], "talk": ["b1"], "lead": "uilead", "members": ["uilead", "ui1"],
                 "x": 0.0, "y": 0.0}],
    "peers": [["b2", "b4"]]
  },
  "processes": [{"id": "9f2c1d0a7b3e4f55", "key": "agent:bd1", "agent": "bd1", "purpose": "consult", "label": "Answering UiDesigner1's question", "startedAt": 0}],
  "asks": [{"id": 12, "from": "ui1", "fromBubble": "b2", "to": "bd1", "toBubble": "b4", "by": "bd1",
            "question": "Which endpoint returns the chunk list?", "state": "answering", "startedAt": 0, "process": "9f2c1d0a7b3e4f55",
            "kind": "agent", "header": null, "options": [], "multi": false, "detail": null, "deadlineAt": 0, "answer": null},
           {"id": 13, "from": "ui1", "fromBubble": "b2", "to": "you", "toBubble": null, "by": null,
            "question": "Which should I do?", "state": "waiting", "startedAt": 0, "process": null,
            "kind": "question", "header": "Overwrite?", "multi": false, "detail": null, "deadlineAt": 0, "answer": null,
            "options": [{"label": "Keep both", "description": null}, {"label": "Replace the old one", "description": null}]}],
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
  suggestions. `modelHint` is the model field's placeholder. opencode's presets gain its own free `opencode/*`
  models (Nemotron and the rest) a moment after launch, once `opencode models` has answered, after the built-in ones
  (Big Pickle first); the snapshot is sent again then.
- `effort` is one of the provider's effort values (`""` for the default). `args` is the agent's extra
  command-line arguments as typed, shell-style (`""` for none). `routes` is the *Routes requests* switch: it only
  takes effect for the main bubble's first member (see [Jobs](#jobs)), and the desktop only offers it there.
- `parents` lists the bubbles that control a bubble, in order: any of them can hand it jobs (a shared team
  has several). The first is its main controller, which reporting lines follow; `parent` repeats it (or
  `""`) for older phones. The main bubble's list is empty. The graph never has loops.
- `talk` lists the controllers in `parents` whose connection also lets the two bubbles' agents ask each other for
  help (the connection's mode is *Hierarchy + communication*); it is always a subset of `parents` (empty for none).
  `team.peers` lists *Communication* connections: unordered pairs of bubble ids, each pair once, which hand no jobs
  and are not part of the hierarchy (they may join any two bubbles, including the main bubble and a bubble's own
  controllers). A pair is either in `peers` or linked through `parents`, never both. So each pair of bubbles has at most
  one connection, whose mode is: *Hierarchy* (in `parents`, not in `talk`), *Hierarchy + communication* (in `parents`
  and `talk`), or *Communication* (in `peers`). Communication never makes loops count: the "no loops" rule applies to
  `parents` only. Older desktops send neither field: treat both as empty.
- `warning` is a sentence the agent editor shows under Effort, or `null`: "Ultracode needs Claude Code's Workflow tool,
  but these arguments deny it. Remove "Workflow" from permissions.deny in --settings." or "Haiku can't run ultracode;
  Claude Code falls back to its normal effort." It doesn't block saving.
- `asks` lists open questions, oldest first — between agents (see [Asking for help](#jobs)) and **to the user**.
  `from` asked `to`; `by` is the agent answering (another member of `to`'s bubble after a usage-limit hand-off).
  `fromBubble` and `toBubble` name the connection the question travels on. `question` is cut to 300 characters.
  `state` is `waiting` (queued for a process slot or behind another question to that agent) or `answering` (its consult
  turn runs: `process` is that turn's id, in `by`'s chat; `null` while waiting).
- **Questions for the user.** `kind` is `agent` (a teammate answers, as before) or `question` (the user does). For a
  user's question `to` is the reserved id `"you"`, `toBubble` and `by` are `null`, `process` is `null`, and:
  `header` is a short chip label (≤ 24 characters) or `null`; `options` are the answers offered, `[]` for free text
  (2–6 entries, each `{"label","description"}`, `description` currently always `null`); `multi` says whether several may
  be chosen (always `false` today); `detail` is longer background or `null`; `deadlineAt` is when it gives up (epoch
  millis) — show it as a countdown; `answer` is what it was answered with once it ends, cut to 300 characters.
  The question belongs to the chat its asking agent is working in: match `from` against a running entry of `processes`
  and use that entry's `key`, falling back to the agent's own chat. Nobody answering never costs a job: at the deadline
  the agent is told "No answer from the user in 30 minutes — use your best judgement and say what you assumed." and
  carries on. A turn may have only one question open with the user at a time. Older desktops send none of these fields; treat a missing `kind` as `agent`.
- `limits` is how much of the Claude plan's windows the account has used, as the CLIs last reported it, and when the
  five-hour window resets (`0` when unknown). The whole object is **absent** until a CLI has said, so draw nothing then,
  and either percentage is **absent on its own** when that window wasn't reported — don't read a missing one as `0`,
  which is the most reassuring possible wrong answer. A window past its cap reads `100`. Amber from 75%, red from 90%.
- `caps` lists what this desktop understands beyond 0.9.9, so one phone can talk to both: `stopModes` (`/v1/run/stop`
  never kills unless asked, and answers `message`/`acted`), `limits`, `questions` (`asks` carry the fields above and
  `/v1/ask/answer` exists), `claudeMode` (the project can be a list of Claude Code sessions), `claudeTerminals` (a
  session can be a terminal, opened with `/v1/session/terminal`) and `sessionViews` (`settings.sessionView` says whether
  sessions are chats or terminals — see [Claude mode](#claude-mode)). An older desktop sends no `caps` at all: treat it as `[]`.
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
command, task, workflow, ask, report, handoff, error.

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
| `ask` | `{"id": 12, "state": "answered", "from": "ui1", "fromBubble": "b2", "to": "bd1", "toBubble": "b4", "by": "bd1", "kind": "agent", "answer": null, "endedAt": 0}` sent once when a question ends; `state` is `answered`, `failed` or `stopped`. `kind` is `agent` or `question` (put to the user); `answer` is what a user's question was answered with, cut to 300 characters, else `null`. The snapshot's `asks` changes at the same time (a `state` event follows). Phones use it for the answer's return animation on the link |

Every 15 s the server sends a `: ping` comment. The phone reconnects with backoff when the stream drops
and reloads `/v1/state` on reconnect.

## Commands (`POST`)

| path | body | does |
|---|---|---|
| `/v1/chat/send` | `{"key","text","attachments"?:["id",…]}` | as the desktop composer: a bubble key requests that team; an agent key is a direct chat, or a request to its team when the row has `team` (a one-member bubble's key does the same as its agent's key). `text` may be empty when there are attachments (at most 10, ids from `/v1/attachments`), and holds up to 1,000,000 characters (20,000 before 0.11.2), so a pasted chunk of reference code goes through whole; a longer one is refused with 400 rather than cut, and the request body may be up to 4 MB. Never refused because something is running (see [Jobs](#jobs)); answers `data: {"queued","delivered"}`: `delivered` is `"running"` when the message went into a turn working in that chat right now (`queued` is then false), `"queued"` when it waits for a busy agent's next turn, `null` when it started a turn of its own; `queued` is true in the second case, for older phones |
| `/v1/attachments` | the file's raw bytes | uploads a file for a later send (not JSON: see [Attachments](#attachments)). Answers `data:` the attachment |
| `/v1/feedback` | `{"key","attachment","marks":[{"x","y","w","h","note"}],"text"?}` | *Send feedback*: draws the numbered marks onto a copy of the image, stores it as a new attachment and sends it to `key` like `/v1/chat/send`, with the notes written out under `text`. Marks are in the image's pixels; at least one, at most 50. Answers `data:` the new attachment |
| `/v1/capture` | `{"url","width"?,"height"?,"full"?}` | screenshots a web page on the PC with headless Chrome (`width`×`height` CSS pixels, default 1440×900; `full` captures the whole page height) into a new attachment. Only http and https pages (an address without a scheme gets `https://`, or `http://` for localhost and IP addresses). Answers `data:` the attachment, or `ok:false` when the address isn't one, no Chrome is installed or the page fails to load |
| `/v1/capture/screen` | `{}` | screenshots the PC's screen (`grim` on Wayland) into a new attachment. Answers `data:` the attachment |
| `/v1/run/stop` | `{"job"?,"agent"?,"key"?,"mode"?}` | **Stop, in every shape, means interrupt**: the turns end now, every agent keeps its session, and the job starts nothing further (see [Jobs](#jobs)). `job`: that job (`ok:false` `That job isn't running.` otherwise). `agent`: that agent's turn only — its job carries on, and turns waiting for it go ahead (`ok:false` when it isn't running a turn). `key`: what works in that chat; when no job works there but the chat's own agent is running a turn for a team job, that turn alone. With none of the three: every job. Only `mode: "kill"` force stops (the CLIs are ended outright; the sessions are still kept). Any other `mode` is `400`. Answers `{"ok":true,"acted":<how many>,"message":"…"}` — `Interrupted the job — send a message to continue.`, `Interrupted 2 jobs — send a message to continue.`, `Interrupted <Agent>'s turn.`, `Force stopped the job.`, `Force stopped everything.`, `Force stopped <Agent>'s turn.`, or `Nothing is running.` / `Nothing is running here.` with `acted: 0`. **An empty body no longer kills**: 0.9.9 and older treat `{}` as force-stop-everything, so send `{"mode":"interrupt"}` explicitly unless `caps` contains `stopModes` |
| `/v1/team/save` | `{}` | saves the team and bubbles |
| `/v1/agent/add` | `{"bubble"?, "name", "provider", "model"?, "role"?, "effort"?, "args"?, "routes"?, "native"?}` | adds an agent: into `bubble`, or into a new bubble under the main one when absent. Placed beside the bubble. Answers `data: {"id"}` |
| `/v1/agent/update` | `{"id","name","provider","model"?,"role"?,"effort"?,"args"?,"routes"?,"native"?}` | like the agent editor's Save. Leaving out `effort`, `args`, `routes` or `native` keeps the agent's current value; an effort the new provider doesn't offer is then cleared. Refused while the agent is working or has work waiting |
| `/v1/agent/remove` | `{"id"}` | like *Remove agent* |
| `/v1/agent/lead` | `{"id","lead"?:true\|false}` | the *Team lead* switch: `true` (the default) makes the agent its team's lead; `false` hands the lead to the next member. No change (and no `message`) when it already is or isn't the lead; refused for an agent alone in its team |
| `/v1/agent/drop` | `{"ids":[…], "bubble"?:"…", "x", "y"}` | a canvas drop, mirroring `CanvasView.releaseAgents`: into `bubble` when given, else a new bubble at `x,y` (a bubble's whole membership just moves) |
| `/v1/bubble/move` | `{"id","x","y"}` | moves a bubble's anchor, as dragging it does |
| `/v1/bubble/rename` | `{"id","name"}` | |
| `/v1/bubble/parent` | `{"id","parent":null\|"…"}` | `parent:"x"` makes x the only controller; `parent:null` is *Detach from all controllers*. Its toast gains the same communication suffix as `/v1/bubble/parents` |
| `/v1/bubble/parents` | `{"id","parents":["…"]}` | replaces the controllers, in order (duplicates dropped; `[]` detaches from all). Kept controllers keep their communication (`talk`); a removed controller's connection goes entirely (its communication too); `peers` are untouched. Refused as a whole, with the desktop's reason as `error`, when an id is unknown, the bubble is listed as its own controller, the bubble is the main bubble, or a controller already reports to the bubble (a loop). `message` is the desktop's toast: “A” now has power over “B”, “B” now takes jobs from “A” and “C”, or “B” no longer reports to a bubble, with ", and they can no longer ask each other for help" (one) or "; “A” and “C” can no longer ask it for help" (several) appended when communication was lost, and "; its Communication connections stay" appended to a `[]` detach that leaves *Communication* connections behind (they are never part of what a detach removes) |
| `/v1/bubble/link` | `{"a","b","mode":"hierarchy"\|"both"\|"talk"\|null}` | sets the one connection between two bubbles, replacing whatever connected them (either direction): `hierarchy` and `both` make `a` control `b` (`b`'s controllers gain `a` at the end, or keep its place when it already was one; `both` also sets communication); `talk` makes a *Communication* connection; `null` removes the connection. Refused as a whole with the desktop's reason as `error`: `There's no bubble “x”.`, `A bubble can't connect to itself.`, `The main bubble takes requests from you. Make another bubble main first.`, `That would create a loop: “A” already reports to “B”.`; the old connection then stays. Any other `mode` (or none) is `400`. `message` is the desktop's toast, e.g. `“Lead” now has power over “Ui”, and their agents can ask each other for help`, `“Ui” and “Render” can now ask each other for help`, `“Lead” and “Ui” can no longer ask each other for help; “Lead” still has power over “Ui”`, `“Ui” no longer reports to “Lead”, and they can no longer ask each other for help`; no `message` when nothing changed |
| `/v1/bubble/connections` | `{"id","connections":[{"id","mode":"hierarchy"\|"both"\|"talk","controls":"them"\|"this"}]}` | the *Connections* dialog's Save: the complete set of `id`'s connections (bubbles left out are disconnected from it; connections between other bubbles are untouched). `controls` says who has power for `hierarchy`/`both` (`them`: the listed bubble controls `id`; `this`: `id` controls it) and is ignored for `talk`. Entries with `controls:"them"` give `id`'s controllers in order, the first being its main controller; `id` is appended to the controllers of `this` bubbles that didn't have it. At most 60 entries; each bubble once; `400` for a bad `mode` or `controls`, a missing `controls` on hierarchy/both, or a repeated id. Refused as a whole with the same reasons as `/v1/bubble/link` (checked in order, so two entries that would loop together are refused too). `message`: one change's toast as above, or `Updated “B”'s connections: <first two>; and <n> more` |
| `/v1/ask/stop` | `{"id": 12}` | stops an open question: for one between agents its consult turn is ended and the asker is told “#12 was stopped by you.”; for one put to the user it is answered at once with the timeout answer, so the agent carries on. `ok:false` with `There's no open question #12.` when it isn't open |
| `/v1/ask/answer` | `{"id": 12, "option": "Keep both"}`, `{"id": 12, "options": ["A","B"]}` or `{"id": 12, "text": "free text"}` | answers a question an agent put to the user (`kind` other than `agent`). Use `option`/`options` when the ask offers `options` (`options` only when `multi`), `text` when it offers none. Answers `{"ok":true,"message":"Answered #12."}`; `ok:false` with the reason when it can't be taken — `There's no open question #12.` (it closed meanwhile), `“X” isn't one of the options: A, B.`, `Choose one of: A, B.`, `That question takes one answer.` (one label only unless `multi`), or `The answer is empty.`. `400` when neither an option nor text is given |
| `/v1/bubble/main` | `{"id"}` | *Make main bubble*. Promoting a bubble removes its controllers (and their communication); the old main bubble then reports to it, keeping communication if their connection had it, and a *Communication* connection between the two becomes *Hierarchy + communication* |
| `/v1/bubble/group` | `{"ids":[…],"name"}` | *Group selection into bubble* |
| `/v1/changes/apply` | `{}` | *Apply to project* for an isolated run (no confirm step; the phone asks first) |
| `/v1/settings` | any of the `settings` keys | applies and saves each, as the Settings dialog does. `{"budget": true}` is **Budget mode**: every Claude turn then runs as `sonnet` instead of `opus` and thinks at most at `xhigh` instead of `ultracode`/`max`, for as long as it is on. Nothing is written to the team, so turning it off restores the full layout at once. `{"effortFromDifficulty": true}` additionally lets the router's verdict cap a turn's thinking (a request it calls trivial or small at `high`, medium at `xhigh`); **off by default**, because the router is guessing about someone else's work, and the turn says so with a `warn` step when it fires |

`provider` must be an id from `providers` and `effort` one of that provider's effort values, else `400`.
`args` must split shell-style (no unclosed quote or trailing backslash), else `400` with the reason.

Remote edits play the same sounds on the desktop as the equivalent clicks.

## Jobs

Several requests run at once. A request to a bubble is its own job; a message to an agent's direct chat is answered in
that agent's next turn.

- **One turn per agent.** An agent runs one turn at a time; later turns wait in line for it, first come first served.
  Messages to a direct chat that arrive while its turn waits are answered together in that turn. A message to a busy
  agent gets a system note in its chat saying it goes out as soon as the agent is free.
- **In parallel.** Jobs a lead hands out run at the same time unless the plan says one waits for another
  (`TASK <target> AFTER <target>`); a job that waited gets the earlier jobs' reports. At most 4 CLI processes run at
  once, 3 per provider. Two agents may edit the same files at the same time when the plan or the user sends them
  work there; nothing locks files.
- **Fewer turns.** Members meet only when the request asks for it (discuss, meeting, brainstorm…) or the lead answers
  `MEETING`, up to `discussionRounds` rounds. A plan with one job passes that job's report up instead of a report turn.
  Meetings, plans, reports and routing run at most at `medium` effort; `ultracode` only applies to work and chat turns.
  An agent's next turn in the same job continues its Claude Code or opencode session.
- **Routing.** When the main bubble's first member has `routes` on, a request to the main chat first gets a short
  routing turn; the user's message then goes, unchanged and as the user's, to the chosen agent's direct chat (trivial to
  medium work) or to the chosen team (large work), and the main chat gets a note such as “Sent to BackendDev1 (small:
  reuses the freeze code).” holding the routing turn. An unusable answer is retried once, then the main bubble plans.
  The routed work also shows in the chat the request came in: every turn of the forwarded job gets a copy there (its own
  process id, `key` that chat, the same steps and results as they arrive, live in `processes` and `process` events), and
  what the job posts in its own chat (the agent's reply, a team's notes and report, a failure or stop note) is posted
  there too, holding the copies. The chosen agent's or team's own chat keeps the originals. That chat counts as working
  in the job, so `/v1/run/stop {"key"}` for it stops the forwarded work. The routing prompt names who took the last
  request routed in that chat, so a follow-up about the same work goes back to them.
- **Like a CLI in a terminal.** A message sent to a chat where an agent is running a chat or work turn right now (its
  direct chat, or the chat a routed request came in) goes into that turn: Claude Code reads it at its next step
  (`claude -p --input-format stream-json`), Codex through its app server's `turn/steer`. The chat gets the user's message
  and a system note “Delivered to <agent> while it works.”; the reply covers it. Other CLIs (opencode, Qwen Code), and
  agents busy in another chat, take it as their next turn instead. Those CLI processes stay open between turns (closed
  after 10 idle minutes, at most 3 idle at once, and when Pointbridge quits); a later turn resumes the session.
- **Stopping.** Three words, used everywhere:
  - **Stop** — the turns running here end now, the CLIs are *asked* to stop, every session is kept, the chat says what
    happened, and the next message continues. This is what every plain Stop button does, on the desktop and the phone.
  - **Force stop** — the CLIs are ended outright (Shift-click on the desktop, long-press on the phone, `mode:"kill"`).
    The sessions are still kept; only the step that was in flight is lost.
  - **Stop everything** — Force stop applied to every job (the Team menu, closing the window, quitting). Quitting also
    forgets which session each chat was on, so the next launch starts every agent fresh.

  Stop's scope follows where it was pressed:

  | pressed | hits |
  |---|---|
  | the composer in a bubble or group chat, or in the chat a routed request came in | every turn working in that chat; the job holds (no later plan steps) |
  | the composer in an agent's own chat, while it works for a team job | that agent's turn only; the job carries on |
  | a job row in the Live panel, or on the phone | that job |
  | the canvas agent menu's *Interrupt X* | that agent's turn |

  An interrupted turn's process is marked `interrupted`, turns waiting for their agent don't start, and the chat says
  “Interrupted by you. Send a message to continue.” holding the interrupted turns (for one agent, “Interrupted
  <agent>'s turn.”). A force stop says “Force stopped by you. Send a message to continue where it stopped.” The next
  message in that chat continues the same session and tells the agent it was cut short — after an interrupt **and**
  after a force stop, because every turn reports its session the moment its CLI says it rather than at the end. A
  message that was waiting for a stopped turn still gets its turn.

  What each CLI does when it is stopped:

  | turn | Stop does | session kept |
  |---|---|---|
  | Claude live chat/work | `interrupt` control request in place, the process stays warm | yes |
  | Claude live with a workflow | best-effort `stop_task` per task, then the interrupt; the turn ends as soon as the model goes quiet (≤ 2.5 s) or at the 12 s fuse | yes (a cold resume after the fuse) |
  | Claude one-shot (planning, meetings, reports, routing) | its input is closed, then SIGTERM, then SIGKILL after 2.5 s | yes |
  | a consult (one agent answering another) | SIGTERM, then SIGKILL after 1.5 s; Stop and Force stop do the same thing here | n/a — a consult is a throwaway turn, nothing resumes it |
  | Codex through its app server | in place | yes |
  | Codex `exec` one-shot | the same gentle stop | **no** — `exec` has no resume |
  | opencode | the same gentle stop | yes (`--session`) |
  | Qwen Code | the same gentle stop | **no** |
- **Workflows.** A Claude Code agent on `ultracode` may run workflows (Claude Code's Workflow tool) in its chat and work
  turns. The turn keeps running until every workflow it started has finished and the agent has answered after them; what
  it says meanwhile (such as “Launched a workflow…”, or a reply to a message delivered while it waits) is posted to the
  chat at once, and the message the turn ends in holds the process. The process gets a `workflow` step whose `output` is
  the workflow's phases and agents with tokens and tool calls, replaced as it progresses. Interrupting ends the turn and
  its workflows; the agent keeps its session. A waiting turn counts as working (it holds its process slot), and its live
  CLI is never closed for being idle. One-shot Claude processes stop a workflow still running 60 minutes after the model
  went quiet.
- **Asking for help.** A connection between two bubbles set to *Hierarchy + communication* or *Communication* lets any
  agent in either bubble ask any agent in the other while it works (chat and work turns; asking a bubble asks its lead).
  Asking isn't transitive and doesn't reach teammates in the same bubble; *Hierarchy* alone allows none. The agent runs a
  small tool Pointbridge writes for it; the answer comes from the asked agent in a separate read-only turn with purpose
  `consult` (never ultracode, at most `high` effort, no workflows, a fresh session, at most 10 minutes) that runs next to
  whatever that agent is doing, in its chat, and ends under a system note “Answered UiDesigner1's question #12 (41s): …”.
  The asker's process gets an `ask` step whose output is the answer. Limits: 6 questions per turn (2 waiting at once),
  20 per job, 3 consult turns at once, one per asked agent at a time. While an agent waits for an answer its process
  slot is lent to others. Stopping or interrupting either side's turn, job or agent stops the question and tells the
  other side; so does `/v1/ask/stop`. Permission follows the canvas as it is now: removing a connection refuses new
  questions at once. The run's summary line counts answered questions. A consult thinks at most at `medium` effort, and
  at most 2 run at once.
- **Asking the user.** The same tool takes the reserved target `you`, which needs no connection and no teammate, so any
  agent can use it: `ask you "Which should I do?" --options "Keep both|Replace the old one" --header "Overwrite?"`, or
  without `--options` for an answer in the user's own words (`- <<'EOF' … EOF` for a long question, as before). It
  appears in `asks` with `kind: "question"` (see [`/v1/state`](#get-v1state)), on the desktop as a card above the
  composer of the chat the agent is working in (its options answer with a click or the keys 1–6; a free-text question is
  answered by sending a message in that chat), and on the phone wherever that chat is shown. `/v1/ask/answer` takes the
  answer. At most 3 per turn, counted apart from the 6 questions to teammates. If nobody answers within 30 minutes the
  agent is told to carry on and say what it assumed, so a sleeping user never costs a job; the agent's tool waits 20
  minutes and then prints the `--wait <number>` hint like any other question.
- **Direct chats continue their session.** An agent's next turn in its direct chat, after a reply or an interrupt,
  continues the CLI session of its last one there (Claude Code, opencode, Codex through its app server), with only the
  new messages as its prompt; a CLI that can't continue it gets the recent conversation as before.
- **Team edits** go on while jobs run: each job works from the team as it was when it started. Editing or removing an
  agent that is working or has work waiting is refused, and so is replacing the whole team from a template.
- `run.busy` is true while any job runs; `run.status` is “Running”, “Running 2 jobs”, or how the last job ended.
  `run.jobs` lists the jobs, oldest first: `key` is the chat it belongs to, `working` the agents running its turns and
  `queued` those it waits for.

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
and an IDR, whatever point the capture is at. IDRs every second. Without parameters: about 30 fps, longer side
at most 1920 px, about 6 Mbps. Query parameters, all optional:

| parameter | values |
|---|---|
| `quality` | `low` (longer side 1280 px, 2 Mb/s), `medium` (1920 px, 5 Mb/s) or `high` (2560 px, 10 Mb/s); never larger than the screen |
| `fps` | frames a second, 5 to 60 (default 30); a still screen repeats its last frame at this rate |
| `max` | the longer side in pixels, 320 to 2560; overrides the preset's |
| `bitrate` | kbit/s, 500 to 20000; overrides the preset's |

The capture is shared: different parameters restart it only while this phone is the only viewer (a second phone
gets the stream as it is). Headers `X-Screen-Width`/`X-Screen-Height` repeat the captured size, and
`X-Stream-Max`, `X-Stream-Fps`, `X-Stream-Bitrate` say what this stream actually is. Older PCs ignore the
parameters and stream their default. The capture starts with the first viewer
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
| `{"t":"to","x":0.5,"y":0.25}` | puts the pointer at that fraction of the captured screen (tap to place). The absolute pointer spans every output; on niri with several outputs Pointbridge moves the fraction into the captured one (the output whose mode is the captured size) |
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
| `/v1/complete/inline` | `{"path","text","line","col","lang"?,"maxLines"?}` or the learn form below | the desktop's AI ghost-text completion at the cursor: the PC's local Ollama model, the same prompt and trimming as the desktop editor, `maxLines` 1 to 8 (default the PC's *AI suggestion length*). Answers `data: {"text":"…","model":"qwen2.5-coder:3b-base"}` with the text to insert at the cursor (`""` when there's nothing worth suggesting), or `ok:false` when *AI code completion* is off on the PC or Ollama doesn't answer. Until the answer is ready the response sends spaces (JSON whitespace) every 100 ms: read the body to the end and parse it. Closing the connection stops the model at once, so a phone cancels by aborting the request. Gives up after 15 s with `""` |

**Learn exercises** (`/v1/complete` and `/v1/complete/inline`): send `"context":"learn"`, `"path"` the file's bare name
(`Main.java`) and `"files":[{"name","code"}]` with the exercise's files (the one being edited may be among them; `text` is
used for it). The world is then just those files, the JDK and templates: nothing from the open project, which also means
no project path rules apply. At most 20 files.

`/v1/complete` items, best first, at most 50 (templates that rank lower still follow at the end):
- `kind` is `keyword`, `class`, `interface`, `enum`, `method`, `field`, `variable`, `constant`, `property`,
  `function`, `module`, `snippet`, `template` or `word`.
- **Templates** (Java and Kotlin, as in the desktop editor; see NATIVE.md, Templates): a live template's
  `label` is its abbreviation (`sout`, `fori`, `psvm`…) and a postfix template's its key after an
  expression and a dot (`var`, `if`, `for`…); `detail` describes it. `insert` is the whole text filled in
  with its defaults (it may span lines, indented like the caret's line), `caret` is where the template's end
  marker is, and `replace` says how many characters before the cursor accepting replaces: the abbreviation,
  or for a postfix template the expression, the dot and what follows it. Other items have no `replace`.
  `import` is set when the template needs one (`opt` adds `java.util.Optional`).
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

## Terminal

Shell sessions on the PC, shared by the desktop's Terminal panel (it opens in place of the Live panel) and
the phone. Pointbridge runs the terminal emulator on the PC; clients get the rendered screen, not raw bytes.

- **Opt-in.** The desktop's own Terminal panel always works. The phone's endpoints below answer `403` until
  the user turns on *Let the phone use terminals on this laptop* in the desktop's *Connect phone* dialog; it
  persists as `terminal=true` in `remote.properties`. Turning it off closes every phone stream (sessions
  keep running for the desktop). *Reset pairing* keeps the switch but needs the new token.
- **Sessions.** Each session is the user's login shell (the one in the password database, else `$SHELL`, else
  `/bin/bash`, started with `-l`) in a
  pseudo-terminal, started in the current project folder unless `cwd` says otherwise, with
  `TERM=xterm-256color`, `COLORTERM=truecolor` and `POINTBRIDGE_TERMINAL=1`. Sessions belong to the PC, not
  to a project and not to the running Pointbridge: switching projects keeps them, and **nothing closes one
  automatically** — there is no idle timeout and no eviction. A session ends only when its shell exits (it
  then stays listed with `running:false` and `exit` until closed) or when someone closes it
  (`/v1/terminal/close`, or the desktop's ×). At most 8 sessions; 5000 lines of scrollback each.
- **Across a desktop restart.** Quitting Pointbridge no longer hangs shells up: each one runs in a detached
  helper, and the next start reattaches and replays enough output to redraw. **What this means for the
  phone:** session ids now outlive a desktop restart, and after one the snapshot may already list sessions
  the phone never opened — a phone that assumed a restart clears the list, or that an id is only valid for
  one desktop run, must stop assuming both. `created` is when the *shell* started, not when the desktop
  attached, so it can predate the desktop's own start. While the desktop is down the endpoints are simply
  unreachable (the server is part of the desktop); when it comes back, `GET /v1/terminal/stream?id=<id>`
  with an id from before the restart works again and opens with a fresh `screen` event. Ids are unique per
  shell (`t<base36>`), never reused, so a stale id gives `404` rather than someone else's shell. A shell
  whose desktop never came back keeps running; it reappears whenever a Pointbridge starts on that machine.
- **Emulation.** An xterm subset: UTF-8, C0 controls, CSI cursor movement and erase, insert/delete
  line and character, scroll regions, SGR (bold, dim, italic, underline, inverse, strikethrough; 16, 256
  and 24-bit colours), the alternate screen (`?1049`, `?47`, `?1047`), application cursor keys (`?1`),
  bracketed paste (`?2004`), cursor visibility (`?25`), autowrap (`?7`), DECSTBM, DECSC/DECRC, OSC 0/2
  titles, OSC 7 working directory, BEL. Unknown sequences are consumed and ignored. Double-width
  characters take two cells.
- **Size.** A session has one size, and it follows the client that most recently opened, resized or typed
  into it (like tmux's `latest`). The other client draws the grid at that size.

### Snapshot
The snapshot gains `"terminals": {"enabled": false, "sessions": [{"id": "t1", "title": "nilmod: gradle",
"cwd": "/home/…/nilmod", "cols": 120, "rows": 32, "running": true, "exit": null, "created": 0}]}`.
`enabled` is the phone switch; `sessions` is empty while it is off. `title` is the last OSC title, else
the working folder's name and the shell's (`nilmod: fish`). `cwd` comes from OSC 7 when the shell reports it, else
the shell's current folder, else the folder the session started in. The snapshot is re-sent (at most 4 times a second, as usual) when a
session opens, closes, exits, resizes or changes title.

### `GET /v1/terminal/stream?id=<id>`
`text/event-stream` for one session. Events:

| event | data |
|---|---|
| `screen` | the whole screen: `{"cols","rows","cursor":{"x","y","visible"},"alt":false,"title":"…","scrollback":1234,"lines":[line,…]}`. Sent on connect and after every resize, `rows` lines top to bottom |
| `lines` | changes since the last event: `{"cursor":{…},"title":"…","scrollback":1240,"lines":{"3":line,"4":line}}` with the changed rows by index (`title` and `scrollback` only when they changed). Batched at most 30 times a second |
| `bell` | `{}` |
| `exit` | `{"code":0}` (`null` when killed by a signal) |

A `line` is an array of runs `["text", fg, bg, flags]`, covering the row's cells left to right; trailing
blank cells with default colours may be left out.
- `text` has one character per cell, except a run with the `wide` flag: exactly one double-width
  character taking two cells.
- `fg`/`bg`: `-1` is the default colour, `0`–`255` the xterm palette (clients map `0`–`15` to their
  theme's terminal colours, `16`–`255` to the standard xterm cube and greys), `16777216 + 0xRRGGBB`
  a 24-bit colour.
- `flags` is a bit set: `1` bold, `2` dim, `4` italic, `8` underline, `16` inverse (the colours
  are sent as they are; the client swaps fg and bg when drawing, defaults included), `32` strikethrough, `64` wide, `128` invisible.

Every 15 s the server sends a `: ping` comment. `404` for an unknown session.

### `GET /v1/terminal/scrollback?id=<id>&before=<n>&limit=<n>`
`{"total":1240,"lines":[line,…]}`: scrollback lines, oldest first, ending just before line `before`
(scrollback indexes count from 0 at the oldest kept line; `before` defaults to `total`). `limit` at
most 500 (default 200).

### Commands (`POST`)

| path | body | does |
|---|---|---|
| `/v1/terminal/open` | `{"cols","rows","cwd"?,"command"?}` | starts a session `cols`×`rows` (clamped to 10–500 × 4–200). `cwd` is a folder under the home folder (absolute, or relative to the project); default the project folder. `command`, when given, runs as `$SHELL -lc <command>` instead of an interactive shell. Answers `data: {"id"}`. Refused at 8 sessions |
| `/v1/terminal/input` | `{"id","text"?,"key"?,"mods"?,"paste"?}` | `text`: UTF-8 sent to the shell as typed (control characters included). With `paste:true` it is wrapped in bracketed-paste markers when the program asked for them, and newlines become `\r`. `key`: one of `enter`, `tab`, `backspace`, `escape`, `up`, `down`, `left`, `right`, `home`, `end`, `pageup`, `pagedown`, `insert`, `delete`, `f1`–`f12`, or a single character, encoded the way xterm would for the session's modes with `mods` (`ctrl`, `alt`, `shift`); e.g. `{"key":"c","mods":["ctrl"]}` sends `0x03`, `up` sends `ESC [ A` or `ESC O A` in application cursor mode. Makes this client the size owner. At most 64 KB of `text` |
| `/v1/terminal/resize` | `{"id","cols","rows"}` | resizes the session (same clamps) and makes this client the size owner |
| `/v1/terminal/close` | `{"id"}` | hangs up the shell (`SIGHUP`, then `SIGKILL` after 2 s) and removes the session. This and the shell exiting are the only things that end a session: quitting the desktop does not |

## Templates

Saved team layouts that work in any project: every agent's name, provider, model, effort, extra arguments and
role, the bubbles with their members (lead first), controllers and main bubble, and where everything sat.

- **Storage.** One JSON file per template in `templates/` at the root of the data folder (see
  [Projects](#projects)), shared by every project. Files written by other versions load: missing fields take
  defaults, unknown fields are ignored, an unknown provider becomes `claude` and an effort it doesn't offer
  is cleared. At most 100 templates; names are 1–60 characters and unique, ignoring case.
- **Placeholders.** When saving with `placeholders` (the default), the project's folder name in agent
  names, roles and bubble names (as a whole word, any case) is stored as `{project}`, and applying writes
  the open project's name there.
- **Applying.** Agents and bubbles always get new ids. `replace` makes the template the whole team (the
  current agents' and bubbles' chats are closed, as removing them would). `add` places its bubbles right of
  the team, its main bubble under the team's main bubble, numbering agent and bubble names that are taken
  ("Planner 2"). Either is refused while a run is active, and when the team would pass 30 agents. Like any
  team edit, the team is then unsaved until *Save team*.

### Snapshot
The snapshot gains `"templates": [{"id": "3f9a1c20b7d4", "name": "Nilmod team", "agents": 12, "bubbles": 6,
"created": 0}]`, newest first. `created` is when the template was first saved (0 when unknown).

### Commands (`POST`)

| path | body | does |
|---|---|---|
| `/v1/template/save` | `{"name","overwrite"?,"placeholders"?}` | saves the current team as a template. When another template has the name (ignoring case) and `overwrite` isn't `true`: `ok:false` with `data: {"exists": true, "id"}`; with `overwrite` that template is replaced and keeps its id. `placeholders` defaults to `true`. Answers `data:` the template's snapshot entry |
| `/v1/template/apply` | `{"id","mode"}` | `mode` is `replace` or `add` (else `400`). Answers `data: {"agents": [ids], "bubbles": [ids], "main": "<id>"}`: the agents and bubbles it created and the template's main bubble |
| `/v1/template/rename` | `{"id","name"}` | refused when another template has the name |
| `/v1/template/delete` | `{"id"}` | deletes the template's file |

A blank or over-long `name` gets `400`. An unknown `id` is refused (`ok:false`).

## Agent process

What an agent did during each turn (its thinking, searches, file reads, edits, commands with their output, errors),
shown inside the chats: live while the turn runs, then under the message the turn ended in. It is the Live panel's
Activity for that turn, with the same wording, plus the full text behind each row.

- **Turns.** Every agent turn (a chat reply, a meeting contribution, a plan, a job, a report) is one process. While it
  runs it belongs to the chat it works for; when it ends it hangs under a message in that chat:
  - a reply, meeting message or report holds its author's turn;
  - the note "*Bubble* assigned *n* jobs" (or "No assignments came back…") holds the lead's planning turns (a plan
    that had to be restated makes two);
  - "*Name* failed: …", "… hit its usage limit — handing the turn to …" and "… no teammate could take over …" hold the
    turn that failed or was handed off;
  - "Interrupted by you. Send a message to continue." (or "Force stopped by you. Send a message to continue where it
    stopped." for `mode:"kill"`) holds the turns that were cut short (a note is posted in each chat that had one);
  - a consult turn hangs under the system note “Answered …”, “Couldn't answer …” or “Stopped answering …” in the
    answering agent's chat.
  Rows that come after a turn but belong to it (the "Assigned … to …" rows after a plan, the report row after a job, a
  hand-off) are added to that turn, so a message's process can still grow a little after the message appears.
- **Thinking.** Pointbridge asks each CLI for its thinking where it can: Claude Code with `--thinking-display summarized`
  (summaries), Codex with `-c model_reasoning_summary="auto"` (short summaries; a value in the agent's extra arguments or
  `config.toml` wins), opencode with `--thinking`. Qwen Code sends thinking blocks when its model does.
- **Kept.** At most 400 steps per turn (more are counted as `dropped`), at most 16 000 characters per step's text,
  4 000 of a command's output (its end) and 64 000 characters of text and output per turn. Each chat keeps the steps of
  its newest 200 turns; older turns keep their summary (`kept: false`).

### Process object
A summary, carried by messages and events:

```json
{"id": "9f2c1d0a7b3e4f55", "agent": "ui", "key": "bubble:b2", "purpose": "work", "label": "Starting on the job",
 "startedAt": 0, "endedAt": 0, "status": "done", "steps": 14, "dropped": 0, "kept": true,
 "counts": {"command": 2, "edit": 3, "read": 6, "search": 2, "think": 1}}
```

- `agent` is the agent id; `key` the chat the turn worked for, as the runner named it (read messages by the key they
  arrive under). `purpose` is `chat`, `discuss`, `decide`, `work`, `report`, `route` or `consult`; `label` what the agent was told it was
  doing when the turn started ("Deciding who does what").
- `status` is `running`, `done`, `failed`, `stopped`, `handedOff` or `interrupted` (older phones may show that as done). `endedAt` is `0` while running.
- `steps` counts the steps kept, `dropped` those that weren't; `counts` counts steps by kind (dropped ones included).
  `kept` is false when the steps are no longer stored.

### Step object

```json
{"i": 3, "kind": "command", "at": 0, "title": "./gradlew build", "text": "./gradlew build\n  --info",
 "path": null, "output": "BUILD SUCCESSFUL in 4s", "exit": 0, "failed": false}
```

- `i` is the step's index in its turn, from 0; a step sent again (its result arrived) keeps its index: replace it.
- `kind` is the Live row's kind: `think`, `message`, `read`, `search`, `edit`, `command`, `task`, `workflow`, `ask`,
  `report`, `handoff` or `error`. Web searches and page fetches are `search` steps whose `title` starts with `Web search:`
  or `Fetched `. Unknown kinds should keep falling back to a generic icon.
  - `ask`: an agent asking another: `title` “Asked BackendDev1: <question>”, “Listed who you can ask” or “Waited for
    #12”; `text` the full command; `output` the reply.
  - `workflow`: a Claude Code workflow: `title` “Workflow <name>”, `text` its script path; `output` the phases, agents
    and totals, last line “Workflow <name>: <description> — running|completed|failed|stopped · <tokens> · <tool calls> ·
    <duration>”, replaced as it progresses; `failed` when the workflow failed.
- `title` is the Live row's text (one line, at most 200 characters for thinking and messages, 240 for commands).
- `text`, when present, is the whole of what the title shortens: the full thinking or message, the full command, a
  subagent's brief, the full error. Absent when the title says it all.
- `path` is the file or folder of a read, search or edit, relative to the folder the run worked in when inside it,
  else absolute (open it the way Activity rows are opened); absent otherwise.
- `output` is a tool's result text when the CLI reports one (command output, search results; the end of it when long);
  `exit` a command's exit code when known; `failed` true when the tool reported an error or the exit code isn't 0.
  Absent fields are `null`/`false`. A step's result may arrive after the step itself (see events).

### Messages
Message objects (from `/v1/chat` and the `messages` event) gain `"processes": [process, …]` (summaries, no steps) when
they hold turns, usually one. Absent otherwise.

### Snapshot
- `settings` gains `"processView": "collapsed"`: how the desktop shows turns under messages (`collapsed`, `expanded`
  or `hidden`); phones may follow it. Set it with `/v1/settings` `{"processView": "expanded"}` (else `400`).
- `settings` carries `"sessionView": "chat"`: how the project's Claude sessions are shown — `chat` (talk to them at
  `agent:<id>`) or `terminal` (open them with `/v1/session/terminal`). Set it with `/v1/settings`
  `{"sessionView": "terminal"}` (else `400`); every session follows, and `/v1/chat/send` to a session is refused while
  terminals are on, because the message would start a second conversation beside the one on screen.
- `settings` also carries `"sessionChrome": true`: whether a Claude session's terminal is drawn with Pointbridge's
  chrome around it — the resume picker, the CLI's commands as a menu, interrupt and the permission-mode key — or as the
  bare screen. Set it with `/v1/settings` `{"sessionChrome": false}`. A phone that draws its own wrapper over the
  terminal endpoints should follow it.
- The snapshot gains `"processes": [{"id", "key", "agent", "purpose", "label", "startedAt"}]`: the turns running now,
  `key` being the chat whose messages they'll end under (a one-agent team's group key is already its agent's). On
  connect, load each with `/v1/chat/process`, then follow the events.

### `GET /v1/chat/process?key=<key>&id=<id>`
`{"key": "agent:ui", "process": process, "steps": [step, …]}`: one turn with every kept step, running or finished (a
finished turn's steps are read from disk). `key` is the chat that holds (or will hold) it and speeds the lookup; `id`
is required (`400` without). `404` for an unknown turn. `steps` is empty when they're no longer kept.

### Events
On `/v1/events`:

| event | data |
|---|---|
| `process` | `{"key": "agent:ui", "process": process, "steps": [step, …]}` whenever a turn changed since the last event: it started, got steps or results, or ended. `steps` holds only the steps that are new or changed since the previous `process` event for that turn (none when only the summary changed, such as its end). At most 40 steps per event; a burst is split over several events in order. Checked with the other events, at most 4 times a second |

A turn's first event may arrive before or after the snapshot lists it; a phone that missed events (a reconnect) reloads
running turns with `/v1/chat/process`. When a message holding a turn arrives, the turn stops being live in that chat;
its later `process` events (a report row, its end) still update the summary under that message.

## Learn

A Java course on the phone: lessons, quizzes and exercises the user writes in the phone's code editor, checked by
compiling and running them on the PC. Content lives in `assets/learn/java/` in the desktop app, so it can grow
without a new APK. Progress is kept in the data folder (`learn/progress.json`, global, not per project).

### Content
- `GET /v1/learn/course` → `{"id":"java","title":"Java","version":"…","units":[{"id","title","summary","level":"basics|core|advanced|modding","lessons":[{"id","title","minutes","exercises":["id",…]}]}],"placement":{"id","title","questions":n}}`.
  `version` changes whenever content changes; the phone may cache everything under it.
- `GET /v1/learn/lesson?id=` → `{"id","title","minutes","blocks":[…],"exercises":["id",…]}`. Blocks, in order:
  `{"type":"text","md":"…"}` (a small Markdown subset: paragraphs, `**bold**`, `*italic*`, inline code, bullet lists, numbered lists (`1. `), `###` headings),
  `{"type":"code","lang":"java","code":"…","caption"?:"…"}` (`lang` is `java` or `text`),
  `{"type":"note","tone":"tip|warn|modding","md":"…"}`,
  `{"type":"quiz","id","question":"…md…","options":["…"],"answer":0,"why":"…md…"}` (one correct option).
- `GET /v1/learn/exercise?id=` → `{"id","title","lesson","minutes","prompt":"…md…","files":[{"name":"Main.java","code":"…starter…","editable":true}],"checks":[{"name":"…","description":"…","category":"behavior"}],"hints":["…md…"],"hasSolution":true}`.
  A check's `category` is `behavior` (results and edge cases), `format` (layout, whitespace, message wording) or
  `structure` (a shape or approach the task asks for, such as "no allocation" or "uses threads"). Most checks are
  `behavior`. Checks judge what the code does, not how it's written, so different correct approaches pass.
  Hidden test code is never sent. `GET /v1/learn/solution?id=` → `{"files":[{"name","code"}],"explanation":"…md…"}`
  (the phone asks for it only after the user chooses to reveal it).
- `GET /v1/learn/placement` → `{"questions":[{"id","unit","question","options","answer","why"}]}`: answers go into
  progress; units whose questions were all right are marked `skipped` (the user can still open them).

### Running code
- `POST /v1/learn/run` `{"exercise":"id","files":[{"name","code"}]}` compiles the files with the PC's JDK (21 or newer,
  found the same way builds find one) in a fresh temporary folder together with the exercise's hidden tests, and runs
  them with a 10 s wall-clock limit, `-Xmx256m`, no Pointbridge environment variables and the temp folder as working
  directory. Answers `data: {"compiled":true,"diagnostics":[{"file","line","col","severity":"error|warning","message"}],
  "checks":[{"name","passed":true,"message":null,"error":false,"category":"behavior"}],"stdout":"…","stderr":"…","timedOut":false,
  "crashed":false,"passed":true,"ms":312}`.
  - `diagnostics` only ever name the student's files (never the hidden checks). `compiled:false` means no check ran
    (each says so). When the code compiles but lacks something the checks need (a method, a class), every check fails
    with a message saying what's missing.
  - A check's `error` is true when the student's code threw during it (the message names the exception and the line,
    e.g. `Your code threw ArithmeticException: / by zero (Main.java:3)`), when the checks couldn't use the code, or when
    the program stopped before or during it (10 s limit, `System.exit`, out of memory).
  - `crashed` is true when a check errored or the program exited abnormally (not counting `timedOut`).
  - `stdout`/`stderr` are cut to 64 KB. Every run is saved to progress (an attempt, the latest code, and `passed` when it passed).
- `POST /v1/learn/playground` `{"files":[{"name","code"}],"stdin"?:"…"}` compiles and runs `Main` with the same
  limits, no checks: `data: {"compiled","diagnostics","stdout","stderr","timedOut","exitCode","ms"}`.
- At most one run, playground or review at a time per phone; a second one while one is going answers `ok:false`.

### Hints
- `POST /v1/learn/hint` `{"exercise":"id","files":[…],"result"?:{last run data}}` asks a free fast model (opencode
  Big Pickle, the same CLI agents use, in a scratch folder, 45 s limit) for one short hint about the user's current
  code: what's wrong or what to try next, never the full solution. Answers `data: {"hint":"…md…"}`, or `ok:false`
  when opencode isn't available (the phone then shows the exercise's written hints only).

### AI review
- `POST /v1/learn/verify` `{"exercise":"id","files":[…],"thorough"?:false}` re-runs the checks on the PC, then asks a
  model (opencode in a scratch folder: Big Pickle, or `opencode/nemotron-3-ultra-free` with `thorough:true`; 60 s
  limit, one retry when the answer isn't usable JSON) to review the approach, with the task, the reference solution as
  a guide, the files and the check results. Answers
  `data: {"verdict":"correct|incorrect|unsure","summary":"…","feedback":"…md…","accepted":true,"via":"checks|ai|null","overridable":["check name",…],"run":{run data}}`.
  - `overridable` lists the failed checks the model was allowed to judge: failed `format` and `structure` checks that
    didn't error.
  - `accepted` is true when the run passed by itself (`via:"checks"`, the review is feedback only), or when all of
    these hold (`via:"ai"`): it compiled, didn't time out or crash, no check errored, **every failed check is
    overridable**, and the model said `correct` and that the failures are about approach only. A failed `behavior`
    check is never accepted, whatever the model says.
  - `ok:false` when the code doesn't compile, runs past 10 s, opencode is missing, or no usable answer came back.
  - One review or run at a time per phone, as for runs. Reviews are saved to progress (`feedback`, `verdict`, and
    `passed`/`via` when accepted).

### Progress
- `GET /v1/learn/progress` → `{"started":0,"lessons":{"id":{"read":true,"at":0}},"quizzes":{"id":{"correct":true}},
  "exercises":{"id":{"passed":true,"via":"checks|ai","attempts":3,"at":0,"files":[{"name","code"}],"feedback":"…","verdict":"correct","hints":{"shown":2,"ai":["…md…"]}}},
  "units":{"id":"skipped|done"},"streak":{"days":4,"last":"2026-09-15"},"placementDone":false}`.
  - An exercise's `files` holds the latest code, from a run, a review or a draft, and `at` is when that code was saved
    (drafts update it too), so the phone can tell whether its local draft is newer.
  - `passed` never goes back to false; `via` says how it passed (`checks` wins over `ai`); `feedback` and `verdict` are
    the last review's, absent before any review; `attempts` counts runs and reviews, not drafts.
  - A unit becomes `done` when every exercise in its lessons has passed.
  - `hints` (absent until a hint was revealed): `shown` is how many of the exercise's written hints were revealed, and
    `ai` the AI hints it got, oldest first, the last 10. `/v1/learn/hint` adds its answer to `ai` itself.
- `POST /v1/learn/progress` merges any of: `{"lesson":{"id","read":true}}`, `{"quiz":{"id","correct"}}`,
  `{"draft":{"exercise","files"}}` (saves unfinished code), `{"placement":{"answers":{"questionId":optionIndex}}}`,
  `{"hints":{"exercise","shown"?:n,"ai"?:["…"]}}` (`shown` is clamped to the written hints and never goes down; `ai`
  replaces the list only when it isn't shorter), `{"reset":true}`. Answers the updated progress.

## Native Claude mode

An agent with `native: true` (Claude Code only) is not wrapped: its chat is a Claude Code session of its own, the one a
terminal in the project folder would give. Pointbridge sends no system prompt, role, rules or ask block, and adds no
permission mode or tool lists, so the CLI applies the user's `CLAUDE.md` and memory, skills, plugins, MCP servers, hooks,
output style and slash commands. `--strict-mcp-config` and Pointbridge's own `--settings` keys (`advisorModel`,
`workflowKeywordTriggerEnabled`, `workflowSizeGuideline` and a `Workflow` deny) are dropped from the agent's extra
arguments; everything else the user wrote, `--dangerously-skip-permissions` included, still applies. The one flag
Pointbridge adds is `--permission-prompt-tool stdio` on the live session, which is what lets the CLI put a permission
question to the user at all (without it anything that would ask is refused on the spot).

`native` is read and written by `/v1/agent/add` and `/v1/agent/update` like any other agent field, and it only means
anything when `provider` is `claude`.

- **Sessions.** One session per chat, continued across restarts (`chats/sessions.properties`), so the CLI's prompt cache
  carries the conversation instead of it being rebuilt. Measured on three trivial follow-ups: one native session cost
  $0.028 in total, three wrapped one-shot turns $0.053.
- **Turns.** A native agent takes chat and work turns only. A job a lead assigns arrives in its chat as the task text with
  one line saying who asked. Planning, meetings, reports, routing and consults still use Pointbridge's prompts, since those
  speak its TASK and report protocol; put a native agent alone in its bubble to keep it out of them.
- **Settings.** `settings.nativeDefault` (in `/v1/settings`) makes new Claude agents native.

### Snapshot
An agent that has run a native turn gains `session` in the state snapshot (it changes with the state like any other
field, so a client that diffs state sees a new session without a separate event):

```json
{"session": {"id": "9f3…", "model": "claude-opus-5", "permissionMode": "default", "outputStyle": "default",
             "memory": true,
             "commands": [{"name": "context", "description": "Show context usage", "hint": ""}],
             "skills": ["pointbridge-screenshot"], "mcp": []}}
```

`commands` is what that session reports (the CLI answers Pointbridge's `initialize` request, which costs no tokens): show
them as a `/` menu in the composer of that agent's chat. A typed `/command` is sent through as written — the CLI runs it
and answers in the chat; local ones like `/context` or `/usage` use no tokens. The card the desktop posts once per session
("… is a Claude Code session of its own: …") arrives as an ordinary system message.

### Permissions and plans
In native mode the CLI asks before it acts, as a terminal does. Each request arrives as the question card that already
exists (`asks` in the snapshot, the `ask` event, answered with `/v1/ask/answer`), with:

- `header` the tool's name (`Bash`, `Write`, …) and the text "Run …?" plus the command or the file;
- options **Allow**, **Always in this chat**, **Deny**. "Always in this chat" allows that tool for the rest of the chat
  without asking again.
- A plan (`ExitPlanMode`) comes with header **Plan ready**, the plan as the text, and options **Start building** and
  **Keep planning**.
- Nobody answering within the usual question deadline refuses the call, and the agent is told so and carries on.

An agent with `--dangerously-skip-permissions` in its extra arguments never asks, exactly as in a terminal — which is
what a native agent working unattended on team jobs wants, since an unanswered card refuses the tool and the job comes
back with nothing done.

## Claude mode

A project is in one of two modes, and the snapshot says which:

```json
{"mode": "claude", "caps": ["stopModes", "limits", "questions", "claudeMode", "claudeTerminals"]}
```

- **`"team"`** — everything above: agents, bubbles, jobs, plans, reports, consults.
- **`"claude"`** — no coworking. The project is a list of **Claude Code sessions**, each `claude` running in a folder,
  and each shown either as a chat (`agent:<id>`, `/v1/chat/send`) or as its terminal (the terminal endpoints) — see
  `view` below. The canvas is still there and the sessions are its bubbles; what is gone is routing, planning and any
  job with several agents in it.

A desktop that says `claudeTerminals` in `caps` runs sessions this way. On one that doesn't, a session is a wrapped chat
at `agent:<id>` as it was in 0.11 — see [Native Claude mode](#native-claude-mode) — so a phone should check the
capability before it opens a terminal instead of a chat. Sessions still appear in `team.agents` (each alone in its own
bubble) so an older client keeps working, but a client that knows the mode should hide the team surfaces (bubbles,
connections, jobs, templates, *Apply to project*) when `mode` is `"claude"`.

Because a session is the CLI itself, nothing of Pointbridge's reaches it: no system prompt, no skills, no `--model` or
`--effort`, no permission mode. Permission prompts, plan mode, `/` commands, `/compact`, `/resume`, hooks, MCP and memory
all happen inside the terminal, so `asks`, `run` and the usage meter say nothing about these sessions.

### Sessions in the snapshot

```json
{"sessions": [
  {"id": "0b1e…", "name": "Claude", "dir": "", "folder": "/home/me/pointbridge",
   "command": "claude --dangerously-skip-permissions", "terminal": "3", "running": true,
   "model": "", "effort": "", "args": "", "createdAt": 1758700000000, "cli": "3f9c2b7e-…",
   "status": null, "doing": null}],
 "closedSessions": [
  {"id": "7ac4…", "name": "Docs", "dir": "/home/me/Projects/renderer/docs",
   "folder": "/home/me/Projects/renderer/docs", "command": "claude --dangerously-skip-permissions",
   "model": "haiku", "effort": "", "args": "",
   "createdAt": 1758600000000, "closedAt": 1758790000000, "cli": "9b21d4a0-…"}]}
```

- `id` is also the agent id, so the chat key is `agent:<id>`, `/v1/chat?key=agent:<id>` reads it, `/v1/chat/send` writes
  to it, and the session's `session` object (slash commands included) is on that agent in `team.agents`.
- `dir` is what the user chose: `""` means *follow the project*. `folder` is the absolute folder the session actually runs
  in, resolved for display.
- How a session is SHOWN is a project setting, not a field here: `settings.sessionView` is `"chat"` (Pointbridge's chat
  at `agent:<id>`, driven by `/v1/chat/send`) or `"terminal"` (Claude Code's own screen, through the terminal
  endpoints). Set it with `/v1/settings`; every session follows and the conversations carry over. A desktop that says
  `sessionViews` in `caps` has both.
- `permission` is what it may do without asking — `""` (ask first, the CLI's default), `"acceptEdits"`, `"plan"` or
  `"bypassPermissions"` — Claude Code's own Shift+Tab cycle. Set it with `/v1/session/permission`; it goes on the
  command line of whichever view runs the session. A desktop that says `sessionPermissions` in `caps` has it.
- `command` is what the session runs, as written — `claude --dangerously-skip-permissions` unless the user changed it.
  It is run by a login shell in `folder`, with nothing added.
- `terminal` is the id of the terminal it runs in (use it with the terminal endpoints), or `null` when it isn't running;
  `running` says whether that terminal's shell is alive. Open a session with `/v1/session/terminal`, which starts it if
  it has to and answers the id.
- `model`, `effort` and `args` are what older Pointbridges put on the command line; they are still sent so an old client
  reads, but the command is what runs. A project saved before terminals has them folded into `command`.
- `status`/`doing` are the fields agents have. In Claude mode they come off the session's own terminal: `doing` is
  Claude Code's status line as it prints it ("Cerebrating… 7s"), and `status` is `Working`, `Waiting` (it has asked a
  question) or absent when it is idle. Four times a second, and only when that terminal's screen changed.
- `cli` is the Claude Code conversation the session's **next** message continues (`claude --resume <cli>`), or `null` when
  it will start a fresh one. It changes by itself as turns run; treat it as a label, not something to act on.
- The list is present in both modes (a project keeps its sessions while it is in Team mode, and its team while it is in
  Claude mode); it is empty until the project has been in Claude mode once.
- **`closedSessions`** are sessions the user closed. Closing keeps everything — the record, the chat at `agent:<id>` and
  the `cli` conversation — so a closed session can be reopened and carry on. Same fields as `sessions` plus `closedAt`
  (epoch millis), without `status`/`doing`; most recently closed first, at most 50, saved with the project. An older
  desktop doesn't send the field at all: treat a **missing** `closedSessions` as "this desktop can't close and keep",
  and a missing `cli` on a session as "unknown", not as `null`. The closed list is not in `team.agents`, so a client that
  only reads agents sees a closed session disappear, which is what it did before.

### Commands (`POST`)

| path | body | does |
|---|---|---|
| `/v1/mode` | `{"mode":"claude"\|"team"}` | switches the project's mode. The mode being left is saved first and the other is re-read from disk, so the team and the sessions can never overwrite each other. `ok:false` with `Something is running. Stop it or wait for it to finish before switching modes.` while a turn is running; `400` for any other `mode` |
| `/v1/session/new` | `{"name"?,"dir"?}` | a new session. `dir` is a folder on the PC (absolute; `""` or absent follows the project) and must exist and be readable, else `ok:false` with `“…” isn't a folder.` / `“…” can't be read.`. A repeated name gets a number. Answers `data: "<id>"` |
| `/v1/session/update` | `{"id","name"?,"dir"?,"command"?,"model"?,"effort"?,"args"?}` | changes only the fields given. A `dir` that isn't a readable folder is refused before anything is applied; it is also refused while that session is working (`… is working. Stop it first.`), and `args` must split shell-style, else `400`. `command` of `""` puts `claude --dangerously-skip-permissions` back; it applies the next time the session starts |
| `/v1/session/permission` | `{"id","mode"}` | what the session may do without asking: `""`, `"acceptEdits"`, `"plan"` or `"bypassPermissions"`; `400` for anything else. A chat turn takes it on its next message; a terminal takes it the next time it starts |
| `/v1/session/terminal` | `{"id"}` | the terminal the session runs in, started in its folder if it isn't running. Answers `data: {"id": "<terminal id>"}` for the terminal endpoints (`/v1/terminal/stream`, `/v1/terminal/input`, …). `ok:false` when the folder is gone or the terminal limit is reached |
| `/v1/session/restart` | `{"id","cli"?}` | runs the session's command again in a new terminal: the old one is closed and the new id comes back in `data`. With `cli` (a conversation id from `/v1/session/conversations`) it starts as `<command> --resume <cli>`, which is what a terminal would type |
| `/v1/session/close` | `{"id"}` | closes a session and *keeps* it. It leaves `sessions`, joins `closedSessions` with `closedAt`, and its chat at `agent:<id>` and its `cli` conversation are kept, not deleted — nothing is lost and `/v1/session/reopen` brings it all back. **Its terminal keeps running**, so reopening finds the conversation where it was. Refused while it is working (`… is working. Stop it first.`) |
| `/v1/session/reopen` | `{"id"}` | puts a closed session back in `sessions` with the same `id`, so its chat returns and the next message continues its `cli` conversation. `ok:false` with `There's no such closed session.` when the id isn't in `closedSessions` (an open id included) |
| `/v1/session/delete` | `{"id"}` | deletes a **closed** session for good: the record, the chat at `agent:<id>`, the remembered `cli` conversation, and its terminal. Claude Code's own record of that conversation is untouched. Not undoable — ask first. `ok:false` with `There's no such closed session.` for an open or unknown id, so an open session must be closed before it can be deleted |
| `/v1/session/attach` | `{"id","cli"}` | *(chat sessions; on a `claudeTerminals` desktop use `/v1/session/restart` with `cli`)* makes an **open** session continue the conversation `cli` (an id from `/v1/session/conversations`) from its next message, and posts a system line in its chat saying so. Refused while it is working; `ok:false` with `That isn't a conversation id.` for a blank `cli`, `There's no such session.` for an unknown one. Pointbridge doesn't check that the conversation exists — if the CLI can't resume it, the turn says so in the chat and starts a fresh one |

`/v1/session/new` is refused with `This project isn't in Claude mode.` outside Claude mode; the others work in both, so a
phone can tidy sessions without switching — a session edited while the desktop shows the team changes only the session
list, never the team on the canvas.

### `GET /v1/session/conversations?id=<session id>`

The conversations Claude Code already has for that session's folder — ones started in Pointbridge and ones started in a
plain terminal — so the user can pick one for `/v1/session/attach`. Works for an open or a closed session. Read-only:
Pointbridge reads the CLI's own store (`~/.claude/projects/<folder>/<conversation id>.jsonl`) and never writes there.

```json
{"id": "0b1e…", "folder": "/home/me/pointbridge", "cli": "3f9c2b7e-…",
 "store": "/home/me/.claude/projects/-home-me-pointbridge",
 "conversations": [
   {"id": "9b21d4a0-…", "first": "fix the snow shader", "startedAt": 1758600000000, "when": 1758790000000,
    "messages": 217, "more": false, "bytes": 1802341, "current": false}]}
```

- Newest first (by when the file last changed), at most 50.
- `first` is the user's opening message, flattened to one line and cut at 400 characters (`""` when the conversation has
  no user message yet; a slash command appears as `/effort ultracode`). `startedAt` is its timestamp, falling back to
  `when`.
- `messages` counts user and assistant lines; `more` is `true` when the file was longer than 16 MB and only its start was
  read, so the count is "at least" and should be shown as `217+`.
- `current` marks the one this session already continues (the same as the session's `cli`).
- `404` with `There's no such session.` for an unknown id; an empty `conversations` list just means the CLI has never run
  there. The read can take a moment on a big store — it is done off the UI thread, so nothing else blocks.

### `GET /v1/folders?path=<absolute path>`
The folder picker for `dir`: the readable subfolders of `path` (the home folder when absent), so a phone can walk the PC's
filesystem down and up. Folder names only — nothing is read out of them and files are not listed.

```json
{"path": "/home/me/Projects", "parent": "/home/me", "project": "/home/me/pointbridge", "home": "/home/me",
 "entries": [{"name": "pointbridge", "path": "/home/me/Projects/pointbridge"}]}
```

Unlike `/v1/files`, this is not limited to the project: a session may run in any folder the user can read. `400` when the
path isn't a folder, `403` when it can't be read.

### What a phone must implement

1. Read `mode` from the snapshot and show the session list instead of the canvas when it is `"claude"`.
2. Session list from `sessions`: name, `folder`, `model` (or “CLI default”), and `status`/`doing` while it works. Tapping
   one opens the chat at `agent:<id>`.
3. New session (name + `/v1/folders` picker), rename, change folder, model/effort/extra arguments, close — the commands
   above.
4. A **Closed** list under the open sessions, from `closedSessions`: name, `folder`, `model`, `closedAt` and whether it
   has a `cli` to carry on. *Reopen* (`/v1/session/reopen`) puts it back and opens its chat, which still holds what was
   said. *Delete for good* (`/v1/session/delete`) behind a confirm that says the chat goes with it — it is the only
   destructive action here, and closing must never look like one. Hide the whole list when the desktop doesn't send
   `closedSessions`.
5. Optionally, *Continue an existing conversation…* on an open session: `/v1/session/conversations` for the list (first
   message, `when`, `messages`) and `/v1/session/attach` for the chosen one. The chat then shows a system line naming the
   conversation; its earlier turns are in the CLI, not in `/v1/chat`.
6. The chat itself is the existing chat surface: `/v1/chat/send` with the text **verbatim** (never prefixed, never
   reworded, `/`-commands sent as typed), the `session.commands` list as a `/` menu, permission and plan cards through
   `asks` and `/v1/ask/answer`, Stop through `/v1/run/stop` with `{"key":"agent:<id>","mode":"interrupt"}` (`"kill"` force
   stops).
7. A mode switch in the project's own settings, through `/v1/mode`.

Nothing else in this document changes: the same events, the same chat, the same attachments, the same terminal — except
that terminals now outlive a desktop restart (see *Terminal*, **Across a desktop restart**).
