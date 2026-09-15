---
title: An event bus with priorities and cancellation
lesson: project-events
minutes: 20
needs: access-modifiers, boolean-logic, break-continue, class-tokens, classes-objects, collections-basics, comparators, compound-assignment, final-fields, for-each, functional-interfaces, generic-methods, if-else, instanceof-pattern, lambda-basics, new-objects, primitive-types, records, threads, unknown-wildcard, wildcards
---
@@prompt
`Cancellable.java` (given) declares `boolean isCancelled()` and `void cancel()`.

Write `EventBus` in `EventBus.java`:

- `<E> Runnable subscribe(Class<E> type, int priority, Consumer<? super E> handler)` — returns a `Runnable` that unsubscribes this handler (calling it again does nothing).
- `<E> E post(E event)` — calls every handler whose `type` the event is an instance of (so superclasses and interfaces match), **highest priority first**, equal priorities in subscription order. If the event is `Cancellable` and gets cancelled, the remaining handlers are skipped. Returns the event.
- Subscribing or unsubscribing during a `post` only affects later posts.

You'll need `thenComparingLong` (see *Helpers for the bus*).
@@checks
delivers by type: handlers receive events of their type and subtypes only
priority order: higher priority runs first and ties keep subscription order
cancellation stops delivery: a cancelled event skips later handlers
unsubscribe: the returned Runnable removes the handler
changes during post: subscribing or unsubscribing inside a handler waits for the next post
@@hint
Store small records `(Class<?> type, int priority, long order, Consumer<Object> handler)` in a list; cast the handler with `@SuppressWarnings("unchecked")`.
@@hint
In `post`, copy and filter with `type.isInstance(event)`, sort by priority descending then order ascending, and check `event instanceof Cancellable c && c.isCancelled()` before each call.
@@explanation
Filtering with `isInstance` gives hierarchy-aware delivery for free, a stable sort gives predictable ordering, and iterating over a snapshot keeps posts immune to handlers that change subscriptions. Checking cancellation before each handler lets any handler stop the rest.
