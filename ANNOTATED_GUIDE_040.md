# ANNOTATED_GUIDE_040 — Geospatial Matching & Dispatch

Annotations are appended AT THE ROADBLOCK (not retrofitted), mirroring
ANNOTATED_GUIDE_010/020/030 format. ⚠️ = validation annotation. Failure IDs match
FAILURE_LOG.md verbatim; ambiguities A-4xx match PROTOCOL_NOTES_040.md.

---

## §1 Goal & forcing problem — annotations

⚠️ **A-401 (pre-registered, will bite at task 5):** the guide's S1 sets
`drivers.status='RESERVED'`, but guide 010's V1 migration CHECK-constrains
`drivers.status` to `OFFLINE/AVAILABLE/ON_TRIP`. A faithful learner hits a CHECK
violation through no fault of their own.

<details><summary>Hint 1</summary>
Re-read the schema contract from guide 010 before writing any UPDATE.
</details>

<details><summary>Hint 2</summary>
The `status` column has a CHECK constraint listing exactly three allowed values;
`RESERVED` is not one of them, so S1's UPDATE fails with SQLSTATE 23514.
</details>

<details><summary>Hint 3</summary>
Later specs may extend earlier ones: add a migration that widens the CHECK to
include RESERVED (and adds columns S2/S4 need: version, reserved_trip_id).
</details>

Last resort: answer key workspace/app/src/main/resources/db/migration/V3__matching.sql

---

## §2 Research topics — no annotations yet

## §3 Contracts — annotations

⚠️ **A-403:** there is no `trips` table after guide 020/030 — only `trip_requests`
from guide 010. The `/api/v1/trips` contract needs a new table with its own minimal
state set (MATCHING → ASSIGNED / EXPIRED). Relation to trip_requests unstated.

<details><summary>Hint 1</summary>
List every table you actually have. Which one holds "a ride being matched"?
</details>

<details><summary>Hint 2</summary>
trip_requests is a rider-side request log (REQUESTED/CANCELLED/EXPIRED) with no
driver linkage and no MATCHING state — it cannot represent an in-flight match.
</details>

<details><summary>Hint 3</summary>
Create trips(id, rider_id, pickup/dropoff, status, driver_id?, offered_driver_id?)
in the same migration as A-401's fix; keep trip_requests untouched (full FSM is
guide 050 territory).
</details>

Last resort: answer key workspace/app/src/main/resources/db/migration/V3__matching.sql

⚠️ **A-406:** acceptance gates assume 5,000 AVAILABLE drivers in hot state; the
guide-010 seeder creates 2,000 drivers, all OFFLINE, none present in Redis hot
state. Benchmarks need their own seeding path that does NOT change the contracted
seed counts.

<details><summary>Hint 1</summary>
Where do candidates come from — Postgres or Redis? What must be true in that store
for a driver to be a candidate?
</details>

<details><summary>Hint 2</summary>
Hot state lives in pos:&lt;id&gt; hashes + drivers:geo geo-set; seeded drivers have
neither. The seeder's contracted counts are a guide-010 contract you must not break.
</details>

<details><summary>Hint 3</summary>
Add a benchmark-only seeding path (config-gated or script) that writes fresh pos
hashes with avail=1 for N synthetic driver ids near the test pickup point.
</details>

Last resort: answer key workspace/scripts/seed-hot.sh

## §4 Build tasks — annotations

### Task 1 (H3)

⚠️ **F-040-01:** if you write a "known lat/lng → known cell" test from memory,
your remembered literal may simply be wrong (mine was).

<details><summary>Hint 1</summary>
A unit test is only as good as its oracle. Where did your expected cell index come
from?
</details>

<details><summary>Hint 2</summary>
Verify against an independent H3 binding (e.g., python h3 package) before pinning
any literal; both wrap the same C library but were written separately.
</details>

<details><summary>Hint 3</summary>
latLngToCell(37.775938728941755, -122.4395422914775, 9) = "892830829d7ffff"
(cross-verified). If your two bindings disagree, escalate — that's a real bug.
</details>

Last resort: answer key workspace/app/src/test/java/com/openride/matching/geo/CellGridTest.java

⚠️ **Environment note:** h3-java ≥4.1 renamed APIs (`GeoCoord`→`LatLng`,
edge length = `getHexagonEdgeLengthAvg(res, LengthUnit.m)`); JDK 25 prints a
"restricted method" WARNING on native load (harmless today).

### Task 3 (scoring)

⚠️ **F-040-02:** quantizing ratings to a 0.05 grid with `Math.floor(x/0.05)` is a
floating-point trap.

<details><summary>Hint 1</summary>
What is 4.55/0.05 in IEEE754? Print it before flooring.
</details>

<details><summary>Hint 2</summary>
90.99999999999999 floors to 90 — boundary ratings silently land in the previous
bucket and tiebreaks change behind your back.
</details>

<details><summary>Hint 3</summary>
Floor with an epsilon: `Math.floor(rating/0.05 + 1e-9)*0.05`, and unit-test the
exact boundaries 4.55 and 5.00.
</details>

Last resort: answer key workspace/app/src/main/java/com/openride/matching/domain/Scorer.java

⚠️ **F-040-03:** a "tie-break" test built from approximately symmetric points does
NOT test the tiebreak — it tests rounding noise.

<details><summary>Hint 1</summary>
Mirror ±δ across LATITUDE around the pickup and print both distances. Equal?
Bit-for-bit?
</details>

<details><summary>Hint 2</summary>
Haversine's cos(pickupLat)·cos(candidateLat) term makes latitude-mirrored points
unequal in floating point; which side wins flips with rounding. One of my two
tests passed by pure luck until a rerun exposed it.
</details>

<details><summary>Hint 3</summary>
Mirror across LONGITUDE instead (same lat, lng±δ): every formula term becomes
bitwise identical, forcing a true distance tie so rating/id decide.
</details>

Last resort: answer key workspace/app/src/test/java/com/openride/matching/domain/ScorerTest.java

### Tasks 5–7 (strategies + contention harness)

⚠️ **A-401/A-402/A-403 resolution (V3 migration):** RESERVED joins the driver
status CHECK vocabulary; `drivers.version` + `drivers.reserved_trip_id` added;
new `trips` table with minimal MATCHING/ASSIGNED/EXPIRED states. On accept the
driver transitions RESERVED→ON_TRIP via `confirmAssignment` — releasing there
instead would re-open a busy driver (double-assignment hole).

⚠️ **F-040-04:** re-declaring `@SpringBootTest` on a subclass SILENTLY REPLACES
the inherited annotation — including `webEnvironment`, which then defaults to
MOCK.

<details><summary>Hint 1</summary>
Your strategy contexts boot-fail with `Attribute 'ServerContainer' not found in
ServletContext` while older IT classes pass. Which annotation did you repeat?
</details>

<details><summary>Hint 2</summary>
Plain @SpringBootTest ⇒ webEnvironment=MOCK ⇒ no real Tomcat ⇒ WsSci never runs
⇒ no ServerContainer attribute. MOCK still counts as a SERVLET web app, so the
g030-era @ConditionalOnWebApplication(SERVELT) guard does NOT protect wsContainer.
</details>

<details><summary>Hint 3</summary>
Either inherit the base annotation (add only properties via a nested class's own
annotation WITH explicit webEnvironment=RANDOM_PORT) or don't extend at all.
Bisect trail that found it: property ✗ autowires ✗ package ✗ rebuild ✗
@EnableScheduling ✗ · annotation inheritance ✓.
</details>

Last resort: answer key workspace/app/src/test/java/com/openride/matching/reservation/ContentionHarnessIT.java

⚠️ **F-040-05:** contention harnesses have their own resource budget. 100 riders
on a 16-connection pool measures HIKARI QUEUEING (~150ms loser latency); raising
pools past the shared Testcontainers Postgres' max_connections=100 kills the next
context with `sorry, too many clients already`.

<details><summary>Hint 1</summary>
Is the >100ms rejection spent INSIDE reserve() or waiting for a connection?
Log elapsed inside the attempt.
</details>

<details><summary>Hint 2</summary>
Hikari queueing pollutes the gate; but all four strategy contexts share ONE
static PostgreSQLContainer whose default max_connections is 100 — oversized pools
in earlier contexts starve later ones at Flyway init.
</details>

<details><summary>Hint 3</summary>
Start the container with `postgres -c max_connections=400`; size pools so
contexts × pool stays under it (64 each here).
</details>

Last resort: answer key workspace/app/src/test/java/com/openride/common/AbstractIntegrationTest.java

### Task 8 (benchmark)

⚠️ **F-040-07:** your S3 numbers will look AMAZING and be completely fake if
round resets don't clear leases.

<details><summary>Hint 1</summary>
72,000 reserves/s with ZERO DB winners — what did the benchmark actually
measure? What does SET NX do when the key already exists?
</details>

<details><summary>Hint 2</summary>
Leases live PX 15000; a round takes ~2ms. After warmup round one, every
"attempt" is just failing SET NX instantly. Reset must delete reserve:* keys.
</details>

<details><summary>Hint 3</summary>
Add an outcome invariant per round: RESERVED count == min(riders, drivers).
A benchmark without an outcome check publishes confident nonsense.
</details>

Last resort: answer key workspace/app/src/test/java/com/openride/matching/reservation/ReservationBenchmark.java

### Tasks 9–10 (offer loop + drills)

⚠️ **F-040-06:** `Stream.toList()` is immutable — popping candidates from the
scored queue throws UnsupportedOperationException on first advance.

Last resort: answer key workspace/app/src/main/java/com/openride/matching/domain/TripMatchService.java

⚠️ **Drill semantics note:** "lease expires → driver returns to AVAILABLE" is
literally true only for crashes BETWEEN lease acquire and DB confirm (the row
never left AVAILABLE; TTL bounds the leak). A crash AFTER confirm leaves a
RESERVED row whose repair belongs to the offer-timeout sweep while alive and to
startup reconciliation after JVM death — documented in scripts/drills-g040.sh.

## §3 Non-functional gates — annotations

⚠️ **F-040-08 / F-040-12:** at contracted scale (500 concurrent), defaults from
earlier guides collapse: Hikari pool 16 → connection-queueing death spiral;
Lettuce WITHOUT a pool opens a fresh TCP connection per pipelined read →
ephemeral-port exhaustion (`BindException` storms).

<details><summary>Hint 1</summary>
47% HTTP failures with `HikariPool - Connection not available (total=16,
active=16, waiting=467)`? That's not matching logic, that's queueing math.
</details>

<details><summary>Hint 2</summary>
Each create needs ~4 sequential DB round-trips; 500 concurrent ÷ 80 connections
× 4 ops ≈ seconds of queueing. And BindException on OUTBOUND connects = OS
ephemeral port exhaustion — who dials thousands of times per second?
</details>

<details><summary>Hint 3</summary>
Pool sized so 500-in-flight × ops-per-request fits (80 here, PG max_connections
headroom respected); enable spring.data.redis.lettuce.pool (+commons-pool2) so
pipelines borrow instead of dial.
</details>

Last resort: answer key workspace/app/src/main/resources/application.yml

⚠️ **F-040-10 — THE lesson of this guide:** hot state and Postgres are two
stores that WILL disagree unless every reservation transition writes both.
Reserve → avail=0; release/timeout → avail=1. Without this, candidate lists
fill with phantom-available drivers, every create burns its whole CAS budget
on taken drivers, and match success collapses to ~1% at contract scale while
every unit test stays green.

<details><summary>Hint 1</summary>
Sequential probes match fine; under load everything returns EXPIRED-no-offer.
What does generate() believe about drivers that are actually reserved?
</details>

<details><summary>Hint 2</summary>
The nearest N candidates get reserved FIRST (scoring order); they still say
avail=1 in Redis, so every later request re-scans them and loses CAS after
CAS until its candidate budget is spent.
</details>

<details><summary>Hint 3</summary>
Flip pos-hash avail on win/release inside TripMatchService (markHot). The read
path then tells the truth without any join back to Postgres.
</details>

Last resort: answer key workspace/app/src/main/java/com/openride/matching/domain/TripMatchService.java

⚠️ **Harness realism cluster (F-040-09/11/13):** hot state is ALIVE data —
TTL ≤120s + freshness ≤60s mean static seeds die mid-run; refreshers must
preserve avail (HSETNX, not HSET) or they resurrect reserved drivers; accepted
matches consume supply permanently, so closed-loop load needs a recycle model
(trip completion is guide 050).

Last resort: answer key workspace/scripts/{seed-hot,hot-refresh,recycle-drivers}.sh

*(incremental — see git history of this file)*
