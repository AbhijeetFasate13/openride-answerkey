# Concurrency-model spike — measured data (guide 030 §4 task 1)

Date: 2026-08-23 · Machine: Apple Silicon laptop (co-located client+server)
Workload: 1,000 concurrent TCP echo connections, 100-byte frames,
request-response per connection (no pipelining), 10 s measurement window
(after 2 s settle), 64 virtual-thread client workers round-robining conns.
Servers: `spike/VtEchoServer` (thread-per-connection, blocking IO on virtual
threads) vs `spike/NettyEchoServer` (Reactor Netty event loop, default sizing).
Method: RSS sampled mid-hold via `ps -o rss=`; delta over pre-connect baseline;
RTT from client-side send→echo-receive (`System.nanoTime`); full harness in
`workspace/spike/` (run-spike.sh). F-030-01 documents the harness deadlock that
preceded these numbers.

## Results

| Metric | Virtual threads | Reactor Netty |
|---|---|---|
| RSS delta for 1k conns | **174 MB (~174 KB/conn)** | **73 MB (~73 KB/conn)** |
| JVM threads during run | 36 (carriers + housekeeping) | 28 (event loops + housekeeping) |
| Echo RTT p50 | 360 µs | 333 µs |
| Echo RTT p99 | 848 µs | 943 µs |
| Aggregate throughput | ~160k msg/s | ~175k msg/s |

Extrapolated to the 10k-conn contract: VT ≈ 1.7 GB RSS, Netty ≈ 0.7 GB — both
feasible on this hardware; latency statistically indistinguishable at this scale.

Feeds ADR-008.
