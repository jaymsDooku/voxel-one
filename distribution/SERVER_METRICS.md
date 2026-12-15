# Multiplayer server telemetry

Call `MultiplayerServer.metricsSnapshot()` from a diagnostic thread. Each call returns
immutable, per-server counters since construction and current gauges. Sampling never
takes the world monitor or a socket lock. Fields can advance independently during
a sample. Compare totals at a quiet frame boundary. No client identifiers, payloads
or rejection text are exported.

* `received` counts decoded frames (including subsequently denied requests).
  `sent` counts successful flushes per recipient. Bytes include protocol tags,
  handshake fields and modified UTF lengths, measured between data streams and
  buffering. TLS, read-ahead, save data and intermediate payload encoding are
  excluded. Failed frames and the bytes consumed or accepted before failure are
  separate. Failed output bytes do not imply delivery.
* `reservedSessions` includes authenticated players still loading. The
  `activeSessions` subset has completed the client READY handshake. Backlog
  aggregates event queues across peers. Queue depth and oldest queue age exclude
  the event being written. Write age covers the welcome and snapshot transfer or a queued event from dequeue through flush.
  Oldest pending age includes both and uses the original enqueue time.
* `rejected` counts explicit server decisions, including one overflow per
  disconnected peer. City throttling is explicit. The city simulation returns
  free-form messages, so its gameplay outcomes are not classified by parsing text.
* Timing uses monotonic nanoseconds. Each operation separates monitor acquisition
  from work under the monitor. Completed totals include failed attempts. Live
  timings show the oldest outstanding attempt in each phase. Commands exclude
  asynchronous history queries. Checkpoints include world and city persistence
  for periodic saves and shutdown. Shutdown already holds the monitor on entry
  to persistence.
* GC is JVM-wide. Counts and elapsed milliseconds are sums of supported collector
  MXBean counters relative to construction and can include other servers.
