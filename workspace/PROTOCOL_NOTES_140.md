# PROTOCOL NOTES — Guide 140 Scale Campaign

Original pinned (see .sha256). Environment declarations:

- **A-1401 laptop harness ceiling is the EXPECTED pass path** per guide §1
  ("harness ceiling is a pass condition"). Generator and SUT share one machine
  ⇒ generator CPU contention documented as threat-to-validity #1.
- **A-1402 durations compressed:** bursts of 60s per target (25k/50k/100k) +
  300s soak @5k instead of 30min×3+4h. Scripts parameterized; full-duration
  campaign needs multi-host generation (guide's own out-of-scope note).
- **A-1403 PREDICTION (pre-registered before measurement):** first saturation
  between 25k–50k will be the location-ingest writer→Redis pipeline (single
  Lua-scripted writer serializing geo updates), NOT the HTTP edge (virtual
  threads scale) and NOT Postgres (journeys are only 10% of mix). Graded by
  the campaign below.
