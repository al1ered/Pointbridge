---
title: Describe every event
lesson: modern-sealed
minutes: 8
---
@@prompt
`Event.java` (given) defines the sealed interface `Event` with the nested records `Event.Tick(long tick)`, `Event.KeyPress(int key, boolean down)` and `Event.ChatMessage(String sender, String text)`.

Write `static String describe(Event event)` in `Main.java` using a `switch` over the sealed type:

- `Tick` → `tick 42`
- `KeyPress` → `key 65 down` or `key 65 up`
- `ChatMessage` → `<Steve> hello`
@@checks
ticks: a Tick is described with its number
keys: a KeyPress says down or up
chat: a ChatMessage shows sender and text
@@hint
`switch (event) { case Event.Tick t -> ...; case Event.KeyPress k -> ...; case Event.ChatMessage m -> ...; }` — no `default` needed.
@@hint
Records give you accessors: `t.tick()`, `k.down()`, `m.sender()`.
@@explanation
A pattern switch over the sealed interface names each permitted type once, and the compiler checks nothing is missing. Each arm gets a typed variable, so there are no casts.
