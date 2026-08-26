# ADR-043 — Scale prediction & verdict (graded by reality)

Prediction (pre-registered, A-1403): first saturation 25k→50k would be the
location-ingest writer→Redis pipeline (serialized Lua geo updates).

Verdict: **WRONG — the harness saturated first.** A single local k6 caps at
≈2k complex iterations/s; the app never approached the predicted wall.
Graded honestly: prediction refuted by an even earlier constraint. Lesson:
generator capacity is part of the system under test.

Decision: multi-host generation is a hard prerequisite for any future claim
above ~2k mixed RPS on this hardware (guide-140 out-of-scope note stands).
