---
title: A signal with listeners
lesson: project-events
minutes: 5
needs: access-modifiers, classes-objects, collections-basics, final-fields, for-each, functional-interfaces, new-objects, threads
---
@@prompt
Finish `Signal.java`, the smallest possible event bus:

- `void subscribe(Runnable listener)` adds a listener.
- `void fire()` runs every listener once, in the order they subscribed.
@@checks
fires listeners in order: every listener runs once per fire, in subscription order
@@hint
Keep the listeners in the `List` you already have.
@@hint
`fire` loops over the list and calls `run()` on each.
@@hint
`listeners.add(listener);` and `for (Runnable l : listeners) l.run();`
@@explanation
A bus is a list of callbacks: subscribing adds one, posting calls them in a predictable order. The capstone adds event types and priorities on top of exactly this.
