# E7 verdict — Kafka broker unavailability (LIVE RUN)
Broker stopped mid-traffic; events produced during blackout stayed in outbox
(published_at NULL). After broker start: relay drained all pending rows
(drained=231 across runs). ZERO loss (E-3 outbox contract holds).
Hypothesis CONFIRMED. Decision: lag alert (guide 100) is the right symptom;
no code change.
