---
title: Executors and CompletableFuture
minutes: 14
exercises: threads-square-in-pool, threads-batch, threads-fallback
teaches: executors
---
Creating raw threads for every task is wasteful and hard to manage. An **ExecutorService** keeps a pool of threads and runs tasks you submit.

```java
ExecutorService pool = Executors.newFixedThreadPool(4);
try {
    Future<Integer> size = pool.submit(() -> computeSize());   // a Callable returns a value
    int result = size.get();                                   // waits; rethrows failures wrapped in ExecutionException
} finally {
    pool.shutdown();                                           // always shut pools down
}
```

Since Java 21, `Executors.newVirtualThreadPerTaskExecutor()` gives each task a cheap **virtual thread** — great for tasks that mostly wait (network, files). Executors are `AutoCloseable` too: `try (var pool = Executors.newFixedThreadPool(4)) { ... }` waits for tasks and shuts down.

### Order of results
Submit all tasks first, keep the `Future`s in a list, then `get()` them in order. The tasks run in parallel; the results come back in the order you asked.

### CompletableFuture
For chains of asynchronous steps:

```java
CompletableFuture.supplyAsync(() -> fetchSkin(name))
        .thenApply(Skin::decode)
        .completeOnTimeout(Skin.DEFAULT, 2, TimeUnit.SECONDS)
        .exceptionally(error -> Skin.DEFAULT)
        .thenAccept(skin -> client.execute(() -> apply(skin)));   // back to the main thread
```

- `thenApply` transforms, `thenCompose` chains another future, `thenCombine` joins two.
- `completeOnTimeout` supplies a value if it takes too long; `orTimeout` fails instead.
- `exceptionally` recovers from a failure.

### Shutting down
`executor.shutdown()` lets queued tasks finish; `executor.shutdownNow()` interrupts running ones and drops the queue. Time limits take a `TimeUnit`: `future.get(50, TimeUnit.MILLISECONDS)` waits at most 50 ms, and `Thread.currentThread().interrupt()` restores the interrupt flag after catching `InterruptedException`.

:::quiz future-get
What does `future.get()` do when the task threw a `RuntimeException`?
- [ ] Returns null
- [x] Throws `ExecutionException` with the original exception as its cause
- [ ] Rethrows the RuntimeException unchanged
> `Future.get` wraps task failures in `ExecutionException`. Unwrap `getCause()` to see what really happened.
:::
