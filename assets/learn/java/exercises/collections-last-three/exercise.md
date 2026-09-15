---
title: The last three messages
lesson: collections-special
minutes: 5
needs: collections-basics, for-each, if-else, new-objects, program-structure, special-collections, static-methods
---
@@prompt
Finish `static List<String> lastThree(List<String> messages)` in `Main.java`: return the last three messages in order (or all of them when there are fewer). Use an `ArrayDeque` as a sliding window: add each message at the end and drop from the front when there are more than three (see *ArrayDeque: queues, stacks and sliding windows*).
You'll need enumMap, EnumSet, ArrayDeque and PriorityQueue, `addLast` and `pollFirst` (see *EnumMap and EnumSet* and *ArrayDeque: queues, stacks and sliding windows*).
@@checks
keeps the last three: only the newest three remain, oldest first
fewer than three: short lists come back whole
@@hint
The window only ever needs to hold three messages.
@@hint
`window.addLast(m)` then, while `window.size() > 3`, `window.pollFirst()`.
@@hint
`ArrayDeque<String> window = new ArrayDeque<>(); for (String m : messages) { window.addLast(m); if (window.size() > 3) window.pollFirst(); } return new ArrayList<>(window);`
@@explanation
An `ArrayDeque` adds and removes cheaply at both ends, which is exactly a sliding window: new items go in at the back, old ones leave from the front.
