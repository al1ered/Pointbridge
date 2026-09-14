---
name: pointbridge-screen-record
description: Record this PC's screen as a video with OBS, unattended, then turn it into a small MP4 to share with the user in the Pointbridge chat. Use when asked for a screen recording, a video or clip of an app, an animation or a bug happening, or to show motion that a screenshot can't.
---

# Screen recordings

`{{SKILL_DIR}}/scripts/record.sh` drives OBS without any dialogs and makes a shareable copy with ffmpeg. Only one
recording runs at a time on the PC; the script enforces that with a lock.
Run the script by its full path as written here, not through a variable, `cd` or `sh -c`: that exact form is
pre-approved for Pointbridge agents, so it runs without a permission prompt.

```sh
{{SKILL_DIR}}/scripts/record.sh start                    # starts recording the whole screen; stops by itself after 600 s (--max SECONDS)
# ... do the thing to record: launch the app, click through, wait for the animation ...
{{SKILL_DIR}}/scripts/record.sh stop                     # prints the path of an MP4 (1920 px wide, H.264, no audio, fast start)
{{SKILL_DIR}}/scripts/record.sh stop --trim 2-14         # keep seconds 2 to 14 (also 1:05-1:30, "5-", "-0:20")
{{SKILL_DIR}}/scripts/record.sh stop --width 1280 --fps 30   # smaller still
{{SKILL_DIR}}/scripts/record.sh status                   # is a recording running, for how long
{{SKILL_DIR}}/scripts/record.sh encode ~/clip.mkv --trim 3-   # shareable copy of any existing video
```

- When OBS is closed, `start` launches it just for the recording and `stop` quits it again. When OBS is already
  open (Pointbridge may be streaming the screen to the user's phone through it), the recording starts and stops
  inside that OBS through its WebSocket server and OBS keeps running. `{{SKILL_DIR}}/scripts/obs-ws.mjs
  <RequestType> [json]` sends any other obs-websocket request, like `GetRecordStatus`.
- `start` refuses when another recording is running, when the open OBS is already recording something else, or
  when the open OBS has its WebSocket server turned off. Say so instead of forcing it: never quit or restart an
  OBS you didn't start, and never stop a recording you didn't start.
- OBS records the full screen at native resolution, so arrange what should be seen first: put the window you
  are recording fullscreen (`niri msg action fullscreen-window --id <id>`, ids from
  `niri msg windows`) and restore it afterwards.
- Keep recordings short and always run `stop`, even after a failure, so the lock is released and the big raw
  file is cleaned up (`--keep-raw` keeps it).
- Check the result before sharing: `ffprobe -v error -show_entries format=duration,size -of compact FILE`, or
  pull a frame with `ffmpeg -ss 1 -i FILE -frames:v 1 frame.png` and look at it.
- Shared files are limited to 64 MB. At 1920 px a minute is usually a few MB.

## Sharing it

Put the printed path into your chat message as a plain line of its own, outside any code block, like
`ATTACH: /tmp/pointbridge-captures/recording-20260914-181051.mp4`. The user can play it in the chat on the
desktop and on their phone.
