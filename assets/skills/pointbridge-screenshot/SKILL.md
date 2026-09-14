---
name: pointbridge-screenshot
description: Take a screenshot of this PC's screen, one monitor, a single app window (even one hidden on another workspace) or a region, to look at a UI yourself or share it with the user in the Pointbridge chat. Use when asked for a screenshot or screen capture, to check how a desktop app or window looks right now, or to show the user a visual result.
---

# Screenshots

`{{SKILL_DIR}}/scripts/screenshot.sh` captures on Wayland (grim, plus niri for windows) and prints the PNG's path on
stdout. Everything else goes to stderr.
Run the script by its full path as written here, not through a variable, `cd` or `sh -c`: that exact form is
pre-approved for Pointbridge agents, so it runs without a permission prompt.

```sh
{{SKILL_DIR}}/scripts/screenshot.sh                                  # every monitor
{{SKILL_DIR}}/scripts/screenshot.sh --window pointbridge --width 1920   # one window by app id or title, scaled to at most 1920 px wide
{{SKILL_DIR}}/scripts/screenshot.sh --pointbridge --fullscreen       # the Pointbridge window, made fullscreen for the shot, then restored
{{SKILL_DIR}}/scripts/screenshot.sh --focused                        # the focused window
{{SKILL_DIR}}/scripts/screenshot.sh --output eDP-2                   # one monitor
{{SKILL_DIR}}/scripts/screenshot.sh --region "0,0 1280x800"          # a rectangle in logical pixels
{{SKILL_DIR}}/scripts/screenshot.sh --list                           # window ids, app ids, titles and monitor names
{{SKILL_DIR}}/scripts/screenshot.sh --out shots/home.png             # choose the file (default: $TMPDIR/pointbridge-captures/)
```

- **Capturing Pointbridge itself:** use `--pointbridge --fullscreen`. The user wants its window fullscreen in
  screenshots; the script restores the layout afterwards.
- **Windows** are captured from their own contents, so a window behind others or on another workspace still
  comes out whole. Window shots briefly use the clipboard; the script puts back what was copied.
- `--select` lets a person drag a rectangle, so only use it when the user is at the PC and asked for it.
- The user may be away and following on their phone: screen captures show whatever is on screen, so don't
  capture unrelated windows (chats, browsers) unless asked. Prefer `--window` over the whole screen.
- Check what you captured before sharing it: open the PNG with your file-reading tool.

## Sharing it

Put the printed path into your chat message as a plain line of its own, outside any code block, like
`ATTACH: /tmp/pointbridge-captures/screenshot-20260914-181200.png` (see the pointbridge-share skill).
