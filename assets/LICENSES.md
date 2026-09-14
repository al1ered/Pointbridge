# Third-party assets

All files below are redistributed unmodified from the listed upstream releases.

## UI icons: `icons/ui/*.svg`

- **Source:** Lucide, npm package `lucide-static` **1.45.0**
  (`https://cdn.jsdelivr.net/npm/lucide-static@1.45.0/icons/<name>.svg`), project https://lucide.dev /
  https://github.com/lucide-icons/lucide
- **License:** ISC. Icons derived from Feather are also MIT, Copyright (c) 2013-present Cole Bemis. In this subset
  that covers arrow-up, check, chevron-down, chevron-right, circle-alert (formerly alert-circle), circle-help
  (formerly help-circle), maximize, plus, square, terminal, trash-2, x, zoom-in and zoom-out.
- **Files:** activity, arrow-up, bot, braces, check, chevron-down, chevron-right, circle-alert, circle-check,
  circle-help, clipboard-paste, cog, copy, copy-plus, crown, eraser, file, file-code, file-text, file-video, folder, folder-git-2,
  folder-open, git-branch, globe, hammer, history, image, keyboard, layers, loader-circle, maximize, message-square, monitor, network, paperclip, pencil, play,
  plus, save, scan, settings, smartphone, sparkles, square, terminal, trash-2, triangle-alert, ungroup, user-plus, users, x, zoom-in, zoom-out. Every name resolved as requested, with
  no substitutions. Icons use `stroke="currentColor"`.

```
ISC License

Copyright (c) 2026 Lucide Icons and Contributors

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.

The MIT License (MIT) (for the icons derived from Feather)

Copyright (c) 2013-present Cole Bemis

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Provider marks: `icons/providers/*.svg`

- **Source:** LobeHub Icons, npm package `@lobehub/icons-static-svg` **1.95.0**
  (`https://cdn.jsdelivr.net/npm/@lobehub/icons-static-svg@1.95.0/icons/<name>.svg`), project
  https://github.com/lobehub/lobe-icons
- **License:** MIT (the SVG artwork packaging). See the trademark notice below.
- **Files (local name ← upstream file):**
  `claude.svg` ← `claude-color.svg`; `openai.svg` ← `openai.svg` (monochrome, `fill="currentColor"`);
  `gemini.svg` ← `gemini-color.svg`; `deepseek.svg` ← `deepseek-color.svg`; `qwen.svg` ← `qwen-color.svg`;
  `opencode.svg` ← `opencode.svg` (monochrome, `currentColor`); `anthropic.svg` ← `anthropic.svg` (`currentColor`);
  `mistral.svg` ← `mistral-color.svg`; `grok.svg` ← `grok.svg` (`currentColor`).

**Trademark notice:** Claude and Anthropic, OpenAI, Gemini, DeepSeek, Qwen, opencode, Mistral and Grok names and
logos are trademarks of their respective owners. Pointbridge is not affiliated with or endorsed by them. The marks are
used only to identify which provider an agent runs on.

```
MIT License

Copyright (c) 2023 LobeHub

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Fonts: `fonts/`

### Inter: `Inter-Regular.ttf`, `Inter-Medium.ttf`, `Inter-SemiBold.ttf`

- **Source:** official release **v4.1**, https://github.com/rsms/inter/releases/download/v4.1/Inter-4.1.zip
  (static TTFs from `extras/ttf/`)
- **License:** SIL Open Font License 1.1, Copyright (c) 2016 The Inter Project Authors. Full text in
  `fonts/Inter-OFL.txt` (the release's `LICENSE.txt`).

### JetBrains Mono: `JetBrainsMono-Regular.ttf`

- **Source:** official release **v2.304**,
  https://github.com/JetBrains/JetBrainsMono/releases/download/v2.304/JetBrainsMono-2.304.zip (`fonts/ttf/`)
- **License:** SIL Open Font License 1.1, Copyright 2020 The JetBrains Mono Project Authors. Full text in
  `fonts/JetBrainsMono-OFL.txt` (the release's `OFL.txt`).

| File | SHA-256 |
| --- | --- |
| Inter-Regular.ttf | `40d692fce188e4471e2b3cba937be967878f631ad3ebbbdcd587687c7ebe0c82` |
| Inter-Medium.ttf | `97ad806f526e41546d46365bb3a393145f75b7b1568913db74549ad8b8dba872` |
| Inter-SemiBold.ttf | `78a843fade9d4612a5567302fb595b56976eb5fcebf4fea5a5912d638bafcde3` |
| JetBrainsMono-Regular.ttf | `a0bf60ef0f83c5ed4d7a75d45838548b1f6873372dfac88f71804491898d138f` |

## UI sounds: `sounds/*.ogg`

- **Source:** copied unmodified from the user's nilmod project, `src/main/resources/assets/nil/sounds/`. Pointbridge
  names them by what they do. nilmod's `sounds.json` plays `disable/disable.ogg` for its *enable* event and
  `enable/enable.ogg` for *disable*, so `click.ogg` is the sound nilmod plays when a module is enabled.
- **License:** not documented. nilmod does not record where these sound files came from or under what terms, so
  their upstream provenance and licensing are unknown. Check before distributing Pointbridge beyond personal use.

| Pointbridge file | nilmod source | nilmod event | Pointbridge use |
|---|---|---|---|
| `click.ogg` | `disable/disable.ogg` | `enable` (module on) | clicking a button, row, option or agent (pitch and speed varied 0.86–1.16× per click); also agents attaching to a bubble, played at pitch 0.95 and a lower level |
| `open.ogg` | `util/open.ogg` | `swipe_in` (settings expand) | a menu, the bubble card or a dialog opening |
| `close.ogg` | `util/close.ogg` | `swipe_out` (settings collapse) | a menu, the bubble card or a dialog closing |
| `notification.ogg` | `menu/mine.ogg` | `notification` | toasts, played well below the click's level |

