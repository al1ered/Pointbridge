# Pointbridge

A native Java desktop app for AI coworking: arrange headless Claude Code, Codex, opencode and Qwen Code agents into bubbles that form management layers, send a request to the main bubble, and watch the agents discuss, delegate and edit the project — with chats, live activity, a code view and git change review in one window.

Start with `sh run.sh` or run `Main` in IntelliJ. Requires JDK 21+ and OpenGL 3.3. No WebView. The optional phone remote serves a small API over Tailscale only ([REMOTE.md](REMOTE.md)).

Save a team layout as a template (*Team → Save Layout as Template…*) and start any other project from it: agents, roles, bubbles and their controllers come along, with the project's name filled in.

Chats show what agents did: while an agent works its chat has a live row (what it's doing now and its latest steps), and each message gets a *Worked for …* disclosure with its thinking, searches, file reads, edits and commands. Settings → *Agent work in chats* collapses, expands or hides them.

The code editor has IntelliJ's live and postfix templates for Java and Kotlin (`sout`, `fori`, `psvm`, `expr.var`, `expr.for`…) with tab stops, and grey AI suggestions from a code model running locally in Ollama (Tab accepts; Settings → *AI code completion*).

A terminal opens in place of the Live panel (Alt F12): your login shell in real pseudo-terminals, with colours, full-screen programs, selection and scrollback, and the phone can use the same sessions.

The phone app can teach you Java: a *Learn Java* course in its Settings with lessons, quizzes, a placement check and 81 exercises you write in the phone's editor, compiled and checked on your PC, with free AI hints and reviews that accept different approaches.

Each project gets its own team, chats and attachments, kept in a data folder outside the project (`~/.local/share/pointbridge/projects/` by default, changeable in Settings). Switch projects from the *Project* menu above the file tree. The first start copies an older `.pointbridge` folder there.

See [NATIVE.md](NATIVE.md) for the workspace, controls and how agent runs work, and [RENDERER.md](RENDERER.md) for the renderer and what was ported from nilmod.
