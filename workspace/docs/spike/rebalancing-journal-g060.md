# Journal — guide 060 (event backbone)

## What surprised me about rebalancing behavior

1. **The kill is the easy part.** Consumer A died mid-stream and the group
   re-assigned its partitions to B within seconds — but "stabilized" only
   means *assignment*, not *progress*: B resumes from A's LAST COMMITTED
   offset, which can be thousands of events behind under load. Rebalance
   pauses are really *redelivery storms* wearing a calm name.

2. **Generation churn during startup.** The first drill boot showed
   SyncGroup failing with RebalanceInProgressException against generation 6→7
   while members were still joining — a group can rebalance itself several
   times before processing a single record when instances boot seconds apart.
   Nothing is wrong; it just looks alarming in logs.

3. **Lag is broker-side truth, not consumer-side.** The gauge that finally
   made the lag gate deterministic reads committed-vs-end offsets from the
   BROKER, so it works even with the local listener disabled. My first
   attempt raced the drain because I assumed the metric needed an active
   consumer.

4. **Poison pills are the real rebalance killer.** The FSM drills never hit
   this; one malformed event_id turned "at-least-once redelivery" into
   "infinite retry of the same offset" — the partition stops forever while
   the group looks perfectly healthy. Error taxonomy (unretryable parse vs
   transient failure) matters more than any tuning knob.

5. **Dedup makes rebalances boring — on purpose.** Zero-loss after a SIGKILL
   required zero cleverness at recovery time: B just replays from committed
   offsets and the notifications PK absorbs whatever arrives twice.
