# ADR-028 — Bulkhead pools per criticality

Reproduced failure: routing analytics-flood + PSP calls + nearby reads through
ONE executor collapsed payments median to >3× its isolated value while the
same flood left split pools untouched (bulkhead_shared.csv vs bulkhead_split.csv).

Pattern: bounded pools payments(16)/dispatch(8)/analytics-consumer(4), queue 64,
AbortPolicy — saturation is a fast 503, never silent queuing. mode=shared is a
runtime switch kept deliberately as the reproducible "before".

New failure accepted: wrong sizing creates self-inflicted queues; occupancy
outlives caller timeouts (interrupt frees workers, but queued work still drains).
Sizing review is an operational duty, not a one-off.
