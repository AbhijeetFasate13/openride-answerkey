# Guide 030 — Realtime Location (ANNOTATED)

> ⚠️ annotations added during validation (FAILURE_LOG F-030-01…04, growing).
> Original preserved in ORIGINAL_GUIDE_030.md (SHA256-pinned). Read that file for
> the clean spec; only deviations/hints appear here, section by section.
> This file is updated AS roadblocks are hit — not retrofitted at the end.

## §4 task 1 — concurrency-model spike

⚠️ **Validation note (harness hygiene)**
Build the spike as a STANDALONE module (`workspace/spike/`), not inside the Spring
app — the comparison must be uncontaminated by server-framework threading.
TCP echo suffices; the contract says "echo server", not "WebSocket echo".
Hint: sample RSS mid-hold while connections are open, never after teardown.
Data artifact: docs/spike/concurrency-spike.md → feeds ADR-008.

⚠️ **Validation note (F-030-01) — symmetric-deadlock masquerading as a server bug**
Observed: every echo run hung on BOTH server variants while nc + a one-shot probe
worked fine. Wire capture (`nc -l`) showed the client sent 99 bytes with NO '\n':
`new String(payloadBytes, 0, 99)` excluded the terminator living at index 99, and
the send loop never wrote one → both sides parked in readLine forever.
Hints: Hint 1 — when two independent servers hang identically, suspect the common
client first. Hint 2 — a 6-byte netcat probe separates protocol bugs from
transport bugs in seconds. Hint 3 — jcmd Thread.dump_to_file (JSON) shows parked
virtual threads that classic jstack hides.
Fix: include the newline in the payload string.

## §3 contracts / metrics names

⚠️ **Validation note (naming)**
Micrometer normalizes meter names to lowercase-dot notation. Registering
`location_frames_in_total` yields an actuator metric addressable as
`/actuator/metrics/location_frames_in_total` — but if you register dotted names,
underscores in curl paths 404 silently. Pick the contract's literal spelling,
register exactly that string, and curl exactly that string.

## §3 state rules / §4 task 3 — Redis writes & TTL

⚠️ **Validation note (F-030-02) — PEXPIRE takes MILLISECONDS**
Observed: frames counted in, writer timers recorded successful Redis writes, yet
`pos:<id>` keys were invisible. First root cause: config `realtime.ttl-seconds: 90`
was passed straight into `PEXPIRE` → keys expired after 90ms, faster than any read.
Hints: Hint 1 — when a write "succeeds" but data is unreadable, check TTL semantics
before checking the write itself. Hint 2 — `redis-cli ttl <key>` = -2 means the key
is already gone.
Fix: pass seconds×1000 into PEXPIRE (or use EXPIRE); assert the Lua return value
so stale-rejections can't hide behind "success".

## §3 prerequisites / environment reality check

⚠️ **Validation note (F-030-03) — DUAL REDIS split-brain**
This validator's laptop runs a NATIVE redis-server bound to 127.0.0.1:6379 while
Docker forwards compose-redis-1 on *:6379. Loopback wins: EVERYTHING connecting to
localhost:6379 (app, all ITs, drills — including guide 020 runs!) talks to the
native instance. Probes via `docker exec compose-redis-1 redis-cli` inspect the
WRONG instance — writes appear to vanish. Discovered with lsof (java↔6379
ESTABLISHED, docker wildcard LISTEN).
Lesson: before debugging cache/geo state, run `lsof -i :6379` and identify WHICH
redis you are actually talking to. Native redis left running (live consumers);
compose Postgres unaffected (5432 not shadowed).

## §4 task 2/4 — WS handler & flip path (test-side traps)

⚠️ **Validation note (bean wiring)**
Do NOT define the IngestQueue @Bean in the same @Configuration that injects the
WS handler: config→handler→queue→config is a creation cycle Spring refuses.
Split bean definitions into their own configuration class.

⚠️ **Validation note (F-030-04) — two status vocabularies**
Wire contract speaks ONLINE/OFFLINE; storage contract (guide 010 CHECK constraint)
speaks AVAILABLE/OFFLINE/ON_TRIP. A test polling drivers.status for "ONLINE" burns
its whole timeout window watching rows say "AVAILABLE". Map wire→storage tokens in
exactly ONE place (server already does; tests must too).

⚠️ **Validation note (ack cadence)**
"Acks coalesced ≤1/s" sets an upper bound, but tying the ack flush to the ping
interval (15s) makes worst-case latency 15s and your own ITs rightly fail.
Dedicated 1s ack-flush scheduler; dead-connection pings stay slow (15s) +
container idle-timeout backstop.

## §4 task 7/8 — load rig & ladder

⚠️ **Validation note (F-030-05) — the exact-8192 wall**
Every connect wave topped out at EXACTLY 8192 successful handshakes no matter
the retry strategy: Tomcat's default `server.tomcat.max-connections=8192`.
Earlier "9900 of 10000" readings were client pacing artifacts masking it.
Fix: `server.tomcat.max-connections: 20000` + `accept-count: 1000`.
Rig lesson: count SUCCESSFUL connections and top up in waves until N held —
attempt-counting rigs silently under-connect and blame the network.

⚠️ **Validation note (rig construction)**
java.net.http WS listeners need `onOpen → ws.request(1)` or receiving stalls;
per-connection driver ids must live WITH the connection record, not a parallel
map (a map miss sends `"d":"null"` frames that die as invalid — and produce a
confusing "0 acks" symptom). Ack counts are coalescing-bounded:
max acks/sec ≈ connections, not messages — don't assert acks == sent.

## §3 non-functional / §5 gates — nearby latency

⚠️ **Validation note (F-030-06) — the N+1 the gate caught**
Nearby p50 = 0.8ms but p99 = 31.8ms under concurrent ingest: controller did
GEOSEARCH then fetched each candidate's hash SEQUENTIALLY (≤50 HGETALLs per
request). Pipelined all candidate fetches into ONE roundtrip → p99 back in gate
(keep-alive client: p50 0.15ms, p99 ~10ms). Same class as F-010-06: the guide's
own gate catching an implementation flaw.
Measurement hygiene: fresh-TCP-per-curl inflates client-side p99 by connection
setup (~10–20ms tail); measure keep-alive or server-side timers before panicking.

⚠️ **Validation note (percentile config)**
`management.metrics.distribution.percentiles.<meter>` requires the meter name
AS REGISTERED (underscores stay underscores) and an unquoted YAML list — quoted
`"[0.5]"` fails property binding at BOOT TIME (app won't start).

