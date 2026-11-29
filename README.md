# Pointbridge

Desktop app for running Claude Code, Codex, opencode and Qwen Code as headless agents on a project. Agents are grouped into bubbles, and a bubble can manage other bubbles. You send a request to the main bubble and it passes work down. The window has the chats, live activity, a code view and git change review.

## Running

Needs JDK 21+ and OpenGL 3.3, Linux only. No WebView.

```
sh run.sh
```

Or run `Main` from IntelliJ.

## Stack

- Desktop: Java 21 built with plain javac, no build tool. LWJGL 3.4.3 (GLFW, OpenGL, OpenAL, STB), JOML, and FlatLaf for dialogs. The jars are in `lib/`.
- Phone remote: Android 10+ app in `android/`, Kotlin and Jetpack Compose. It only connects over Tailscale, see [REMOTE.md](REMOTE.md).

## Features

- Save a team layout as a template (Team > Save Layout as Template) and start another project from it. Agents, roles, bubbles and controllers carry over, and the project name is filled in.
- While an agent works, its chat shows a live row with what it's doing and its latest steps. Each message gets a "Worked for ..." section with the agent's thinking, searches, file reads, edits and commands. Settings > Agent work in chats collapses, expands or hides these.
- The code editor has IntelliJ's live and postfix templates for Java and Kotlin (`sout`, `fori`, `psvm`, `expr.var`, `expr.for`, etc.) with tab stops. Inline suggestions come from a code model running locally in Ollama, Tab accepts (Settings > AI code completion).
- Alt+F12 swaps the Live panel for a terminal: your login shell in a real pty, with colors, full-screen programs, selection and scrollback. The phone can use the same sessions.
- The phone app has a Learn Java course in its Settings: lessons, quizzes, a placement check and 81 exercises. You write them in the phone's editor and they compile and get checked on the PC. AI hints and reviews are free and accept different approaches.

## Project data

Each project gets its own team, chats and attachments, stored outside the project in `~/.local/share/pointbridge/projects/` by default (changeable in Settings). Switch projects from the Project menu above the file tree. On first start an older `.pointbridge` folder is copied there.

## Docs

- [NATIVE.md](NATIVE.md): workspace, controls and how agent runs work
- [RENDERER.md](RENDERER.md): the renderer and what was ported from nilmod
- [REMOTE.md](REMOTE.md): the phone remote and its API
