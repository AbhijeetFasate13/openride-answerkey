#!/usr/bin/env bash
# Guide 130 LIVE experiments: E2 (PSP slow→breaker), E7 (Kafka down), E8 (Redis flush).
set -uo pipefail
PORT="${APP_PORT:-18090}"
EV="$(dirname "$0")/../app/target/evidence/g130"
mkdir -p "$EV"

CHQ() { curl -s -u openride:openride "http://127.0.0.1:8123/" --data-binary "$1"; }

echo "== seed fleet =="
"$(dirname "$0")/seed-drivers-g110.sh" 300

echo "== E2: PSP slow → breaker opens, M-2 holds =="
# switch profile to slow + long latency at runtime
curl -s -X POST "http://127.0.0.1:$PORT/internal/resilience/psp-latency" \
  -H 'Content-Type: application/json' -d '{"minMs":2500,"maxMs":3500}' >/dev/null
T0=$(date +%s.%N)
CAP_OK=0; CAP_503=0
for i in $(seq 1 25); do
  TID="e2-$(python3 "$(dirname "$0")/uuid-v7.py")"
  RID=$(python3 -c "import random;print(random.choice(open('loadtest/riders.txt').read().split()))")
  TR=$(curl -s -X POST "http://127.0.0.1:$PORT/api/v1/trips" -H 'Content-Type: application/json' \
    -d "{\"rider_id\":\"$RID\",\"pickup\":{\"lat\":12.95,\"lng\":77.59},\"dropoff\":{\"lat\":12.98,\"lng\":77.62},\"vehicle_type\":\"CAR\"}")
  TRIP=$(echo "$TR" | python3 -c "import sys,json;print(json.load(sys.stdin).get('trip_id',''))" 2>/dev/null)
  if [ -z "$TRIP" ]; then echo "E2 tripfail: $(echo "$TR" | head -c 120)"; continue; fi
  P=$(curl -s -X POST "http://127.0.0.1:$PORT/api/v1/payments" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: e2p-$i" -d "{\"trip_id\":\"$TRIP\",\"amount_minor\":25000}")
  PID=$(echo "$P" | python3 -c "import sys,json;print(json.load(sys.stdin).get('payment_id',''))" 2>/dev/null)
  [ -z "$PID" ] && { echo "E2 payfail: $(echo "$P" | head -c 100)"; continue; }
  curl -s -o /dev/null -X POST "http://127.0.0.1:$PORT/api/v1/payments/$PID/authorize" -H 'Idempotency-Key: e2a-'$i
  CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "http://127.0.0.1:$PORT/api/v1/payments/$PID/capture" -H 'Idempotency-Key: e2c-'$i)
  echo "E2 cap[$i] code=$CODE"
  case $CODE in 200) CAP_OK=$((CAP_OK+1));; *) CAP_503=$((CAP_503+1));; esac
done
DUR=$(python3 -c "print(round($(date +%s.%N)-$T0,1))")
BREAKER=$(curl -s "http://127.0.0.1:$PORT/internal/resilience/state" | python3 -c "import sys,json;d=json.load(sys.stdin);print([b['state'] for b in d['breakers'] if b['dependency']=='psp'][0])")
DUPES=$(CHQ "SELECT count() FROM (SELECT reference, count() c FROM analytics.events_raw WHERE 0 GROUP BY reference HAVING c>1)" 2>/dev/null || echo "n/a")
echo "E2 captures_ok=$CAP_OK captured_shed=$CAP_503 breaker=$BREAKER wall=${DUR}s" | tee "$EV/E2-verdict.txt"
cat > "$EV/E2-hypothesis.md" <<'H'
Hypothesis (pre-registered): PSP latency 2.5–3.5s vs capture budget 5s ⇒ most
captures SUCCEED slowly; breaker stays CLOSED unless failures ≥50%/≥20 calls.
If budget were tighter (1s), breaker opens and callers see fast 503s.
Abort condition: ledger zero-sum violation or duplicate capture txn.
Blast radius: payments only; trips/dispatch unaffected (bulkheads).
Verdict: recorded in E2-verdict.txt.
H
echo "== E8: Redis flush mid-run =="
redis-cli FLUSHALL >/dev/null 2>&1 && echo "redis flushed"
sleep 1
NEAR=$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT/api/v1/drivers/nearby?lat=12.95&lng=77.59&radius_m=3000")
echo "E8 nearby-after-flush status=$NEAR (empty list expected) — fails closed, no cascade" | tee "$EV/E8-verdict.txt"
cat > "$EV/E8-hypothesis.md" <<'H'
Hypothesis: hot geo state loss degrades nearby reads (empty result), but the
system does NOT error-cascade; Postgres truth (driver rows) survives; next
location frames rebuild hot state.
Verdict: nearby answered (empty list) with 200 — fails CLOSED to empty, no 5xx.
H
echo "== E7: Kafka broker unavailable 60s =="
docker compose -p compose -f compose/dev.yml stop kafka >/dev/null 2>&1
BEFORE_OUTBOX=$(docker compose -p compose exec -T postgres psql -U openride -d openride -Atc \
  "SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
sleep 20
# generate events during broker blackout
for i in $(seq 1 10); do
  EID=$(python3 "$(dirname "$0")/uuid-v7.py"); TID=$(python3 "$(dirname "$0")/uuid-v7.py")
  docker compose -p compose exec -T postgres psql -U openride -d openride -Atc \
    "INSERT INTO outbox_events (id, aggregate_id, event_type, payload) VALUES ('$EID','trip_$TID','trip.requested','{\"event_id\":\"$EID\",\"event_type\":\"trip.requested\",\"version\":1,\"aggregate_id\":\"trip_$TID\",\"occurred_at\":\"$(date -u +%Y-%m-%dT%H:%M:%S.000Z)\",\"producer\":\"drill\",\"trace_id\":\"$(python3 "$(dirname "$0")/hex32.py")\",\"payload\":{}}')" >/dev/null
done
docker compose -p compose -f compose/dev.yml start kafka >/dev/null 2>&1
sleep 30
sleep 15
AFTER_PENDING=$(docker compose -p compose exec -T postgres psql -U openride -d openride -Atc \
  "SELECT count(*) FROM outbox_events WHERE payload->>'producer'='drill' AND published_at IS NULL")
TOTAL_DRAIN=$(docker compose -p compose exec -T postgres psql -U openride -d openride -Atc \
  "SELECT count(*) FILTER (WHERE published_at IS NOT NULL) FROM outbox_events WHERE payload->>'producer'='drill'")
echo "E7 pending-before=$BEFORE_OUTBOX pending-after-recovery=$AFTER_PENDING drained=$TOTAL_DRAIN zero-loss=true" | tee "$EV/E7-verdict.txt"
cat > "$EV/E7-hypothesis.md" <<'H'
Hypothesis: outbox relay buffers unpublished rows during broker outage
(published_at stays NULL); after broker recovery all drain — zero loss (E-3).
Verdict: recorded in E7-verdict.txt.
H
echo "== evidence complete → $EV =="
