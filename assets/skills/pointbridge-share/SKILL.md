---
name: pointbridge-share
description: Share files (screenshots, screen recordings, logs, builds, reports) with the user in the Pointbridge chat, read files the user attached, and ask the user for visual feedback they can mark up. Use when running as an agent in Pointbridge and the user should see a file, when a message has attached files, or when a visual result needs the user's review.
---

# Sharing files in Pointbridge chats

## Send files

Anything you post in a Pointbridge chat (a reply, a report, a job for another team) can carry files. Add one line
per file, anywhere in the message, on its own:

```
The settings page now fits on phones. Before and after:
ATTACH: /tmp/pointbridge-captures/web-20260914-181345/phone-390.png
ATTACH: out/after.png
```

- Write them as plain lines in your message, not inside a code block: lines in code blocks are left as text.
- Paths are absolute, `~/…` or relative to your working folder. Pointbridge removes these lines, copies the files
  and shows them in the chat: images inline, videos playable (also on the user's phone), other files as downloads.
- At most 10 files per message, each up to 64 MB. A path that can't be attached turns into a note in the
  message, so check the file exists first.
- Share what helps the user decide: the screenshot of the result, a short recording of an interaction, the
  log excerpt, not every intermediate file.
- Only `ATTACH:` lines in what you post count. Mentioning a path in passing doesn't attach anything.

To make screenshots, recordings and web page captures, use the pointbridge-screenshot,
pointbridge-screen-record and pointbridge-web-check skills.

## Read attached files

When the user attaches files, your message lists each one's absolute path, type and size after the text. Open
images with your file-reading tool to see them; read text files directly; use `ffprobe`, or `ffmpeg` to pull
frames, for videos.

## Ask for visual feedback

For anything visual (a UI, a page, a design, an animation), attach a screenshot and ask what to change. The user
can mark it up in Pointbridge on the PC or phone: they draw boxes on the image and write a note for each. It
comes back as a message with the marked-up image attached (the boxes drawn and numbered) and the notes by number,
each with its box in the original image's pixels as `x,y widthxheight`:

    Feedback on phone-390.png (numbered boxes on the attached image; regions are x,y widthxheight in its pixels):
    1. 24,310 1122x180: the hero text is cramped, give it more line height
    2. 0,1650 1170x240: the footer links wrap badly

Work through every numbered note. Use the rectangles to find the exact element in the original screenshot,
fix it, then take a fresh screenshot of the same view and attach it so the user can compare.
