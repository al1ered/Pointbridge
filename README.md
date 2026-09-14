# Pointbridge

A native Java desktop app for AI coworking: arrange headless Claude Code, Codex, opencode and Qwen Code agents into bubbles that form management layers, send a request to the main bubble, and watch the agents discuss, delegate and edit the project — with chats, live activity, a code view and git change review in one window.

Start with `sh run.sh` or run `Main` in IntelliJ. Requires JDK 21+ and OpenGL 3.3. No WebView. The optional phone remote serves a small API over Tailscale only ([REMOTE.md](REMOTE.md)).

Each project gets its own team, chats and attachments, kept in a data folder outside the project (`~/.local/share/pointbridge/projects/` by default, changeable in Settings). Switch projects from the *Project* menu above the file tree. The first start copies an older `.pointbridge` folder there.

See [NATIVE.md](NATIVE.md) for the workspace, controls and how agent runs work, and [RENDERER.md](RENDERER.md) for the renderer and what was ported from nilmod.
