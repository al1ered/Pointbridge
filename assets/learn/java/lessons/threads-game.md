---
title: Game threads: handing work to the main thread
minutes: 14
exercises: threads-drain-queue, threads-main-queue
teaches: thread-handoff
---
Minecraft's client runs game logic and rendering on one **main (render) thread**. Almost nothing in `client.world` or `client.player` is thread-safe, so the rule is simple: **only touch game state on the main thread**.

But work often *starts* elsewhere: a network thread receives a packet, an async task finishes loading a file, a websocket gets a message. The fix is to **hand the work over**:

```java
// on a network or worker thread
client.execute(() -> player.sendMessage(text));   // runs later, on the main thread
```

Under the hood that's a **thread-safe queue** the main thread drains once per tick or frame:

```java
private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();

public void execute(Runnable task) { tasks.add(task); }   // any thread

public void runPending() {                               // main thread, each tick
    Runnable task;
    while ((task = tasks.poll()) != null) task.run();
}
```

### Details that matter
- Tasks added **while draining** should usually run next tick, not in the same loop — otherwise a task that re-schedules itself spins forever. Drain only the tasks that were queued when draining started.
- A task that throws must not stop the other tasks from running; log it and continue.
- Know which thread you're on: store the main `Thread` at startup and compare with `Thread.currentThread()`.

### Reporting errors from a queue
A task that throws shouldn't stop the queue. Catch per task and print to the error stream, `System.err.println("task failed: " + e)`, then carry on with the next one.

:::modding
`MinecraftClient.execute`, `isOnThread()` and the render thread checks you see in crash reports ("Rendersystem called from wrong thread") are exactly this pattern. Packet mixins that modify the world must hop to the main thread first.
:::

:::quiz game-thread
A packet handler on the network thread wants to remove an entity from `client.world`. What should it do?
- [ ] Remove it directly; entity lists are synchronized
- [x] Schedule the removal with `client.execute(...)` so it runs on the main thread
- [ ] Wrap the removal in `synchronized (client)`
> The world isn't thread-safe and the main thread doesn't lock it. Hand the change to the main thread's queue.
:::
