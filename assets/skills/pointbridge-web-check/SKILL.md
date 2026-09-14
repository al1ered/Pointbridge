---
name: pointbridge-web-check
description: Load a web page or local HTML file in headless Chrome at phone and desktop widths, report console errors, uncaught exceptions, failed requests and horizontal overflow, and save screenshots. Use after changing a website, web app, landing page or HTML/CSS, to verify it renders and runs without errors, to see it on a phone-sized screen, or to share how it looks with the user.
---

# Web page checks

`{{SKILL_DIR}}/scripts/web-check.mjs` (Node 22+, Chrome or Chromium) opens the page once per width and prints a
report. Exit status 0 means no problems, 1 means problems were found, 2 means the page couldn't be checked.
Run the script by its full path as written here, not through a variable, `cd` or `sh -c`: that exact form is
pre-approved for Pointbridge agents, so it runs without a permission prompt.

```sh
{{SKILL_DIR}}/scripts/web-check.mjs http://localhost:5173                  # phone (390 px) and desktop (1440 px), screenshots of each
{{SKILL_DIR}}/scripts/web-check.mjs index.html --full-page                 # a local file; whole-page screenshots
{{SKILL_DIR}}/scripts/web-check.mjs localhost:3000/pricing --widths 360,768,1280 --color-scheme dark
{{SKILL_DIR}}/scripts/web-check.mjs http://localhost:8080 --eval "document.querySelectorAll('.card').length"
{{SKILL_DIR}}/scripts/web-check.mjs http://localhost:8080 --json --no-screenshots   # machine-readable, no images
```

The report lists, per width:
- **exceptions** thrown and **console errors and warnings**, with file and line,
- **failed requests**: HTTP 4xx/5xx and network errors (a missing favicon is ignored),
- **overflow**: when the page scrolls sideways, by how much and which elements stick out (the usual phone
  layout bug),
- the **screenshot** path (`--out DIR` to choose the folder).

## A good loop

1. Start the dev server in the background if the project has one, and wait until it answers.
2. Run the check. Fix every exception, error, failed request and overflow it reports, then run it again.
3. Look at the screenshots yourself (open the PNGs): errors don't catch a broken layout, clipped text or
   poor contrast.
4. When the result is visual, share the screenshots so the user can judge and mark them up: one plain line per
   file in your message, outside any code block, like
   `ATTACH: /tmp/pointbridge-captures/web-20260914-181345/phone-390.png`.

Set `POINTBRIDGE_CHROME_FLAGS=--no-sandbox` only if Chrome refuses to start inside a restricted sandbox, and
`CHROME=/path/to/chrome` if it isn't found.
