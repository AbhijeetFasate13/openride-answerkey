#!/usr/bin/env bash
# Guide 090 evidence: freshness under load + forbidden-Postgres-query drill.
# Requires: compose stack up (postgres+kafka+clickhouse), app running with
# analytics.enabled=true on $APP_PORT (default 18090).
set -uo pipefail
PORT="${APP_PORT:-18090}"
BASE="http://127.0.0.1:$PORT"
EV_DIR="$(dirname "$0")/../app/target/evidence/g090"
PEND="/tmp/g090-pending.$$.list"
DONE_DIR="/tmp/g090-done.$$"
mkdir -p "$DONE_DIR"; : > "$PEND"
mkdir -p "$EV_DIR"

PSQL() { docker compose -p compose exec -T postgres psql -U openride -d openride -Atc "$1"; }
CHQ()  { curl -s -u openride:openride "http://127.0.0.1:8123/" --data-binary "$1"; }

echo "== e1: freshness under 25%-class load (commit→visible) =="
# warm-up: let the analytics group settle so timings reflect steady state
W=$(python3 "$(dirname "$0")/uuid-v7.py"); TT=$(python3 "$(dirname "$0")/uuid-v7.py")
WT=$(python3 "$(dirname "$0")/hex32.py"); WN=$(date -u +%Y-%m-%dT%H:%M:%S.000Z)
PSQL "INSERT INTO outbox_events (id, aggregate_id, event_type, payload) VALUES ('$W','trip_$TT','trip.requested', '{\"event_id\":\"$W\",\"event_type\":\"trip.requested\",\"version\":1,\"aggregate_id\":\"trip_$TT\",\"occurred_at\":\"$WN\",\"producer\":\"drill\",\"trace_id\":\"$WT\",\"payload\":{}}')" >/dev/null
for i in $(seq 1 30); do
  C=$(CHQ "SELECT count() FROM analytics.events_raw WHERE event_id='$W'")
  [ "$C" = "1" ] && break
  sleep 2
done
echo "warmup visible after ~$((i*2))s"

N=150
for i in $(seq 1 $N); do
  TRACE=$(python3 "$(dirname "$0")/hex32.py")
  EID=$(python3 "$(dirname "$0")/uuid-v7.py")
  TID=$(python3 "$(dirname "$0")/uuid-v7.py")
  NOW=$(date -u +%Y-%m-%dT%H:%M:%S.000Z)
  PSQL "INSERT INTO outbox_events (id, aggregate_id, event_type, payload) VALUES ('$EID','trip_$TID','trip.requested', '{\"event_id\":\"$EID\",\"event_type\":\"trip.requested\",\"version\":1,\"aggregate_id\":\"trip_$TID\",\"occurred_at\":\"$NOW\",\"producer\":\"drill\",\"trace_id\":\"$TRACE\",\"payload\":{\"vehicle_type\":\"sedan\",\"trip_id\":\"$TID\"}}')" >/dev/null
done
# drain-wait: single count query until the whole batch is visible
DEADLINE=$((SECONDS+120))
while [ $SECONDS -lt $DEADLINE ]; do
  V=$(CHQ "SELECT count() FROM analytics.events_raw WHERE position(payload, 'drill') > 0")
  echo "visible=$V/$N"
  [ "$V" -ge "$N" ] && break
  sleep 2
done
# server-side truth: PG commit time vs CH insert time, joined per event
PSQL "COPY (SELECT payload->>'event_id' AS eid, extract(epoch from created_at) FROM outbox_events WHERE payload::text LIKE '%drill%' AND payload->>'event_id' IS NOT NULL) TO STDOUT WITH CSV" > /tmp/g090-pg.$$
CHQ "SELECT event_id, toUnixTimestamp64Milli(inserted_at)/1000 FROM analytics.events_raw WHERE event_type='trip.requested' FORMAT CSV" > /tmp/g090-ch.$$
cat > /tmp/g090-fresh.py.$$ <<'PY'
import sys, csv, statistics, os
ev_dir, pgf, chf = sys.argv[1], sys.argv[2], sys.argv[3]
pg = {}
for row in csv.reader(open(pgf)):
    if len(row) == 2 and row[0]:
        pg[row[0]] = float(row[1])
lat = []
for row in csv.reader(open(chf)):
    if len(row) == 2 and row[0] in pg:
        lat.append(float(row[1]) - pg[row[0]])
if lat:
    lat.sort()
    p99 = lat[max(0, int(len(lat) * 0.99) - 1)]
    with open(os.path.join(ev_dir, 'freshness.csv'), 'w') as f:
        f.write("n,p50_s,p95_s,p99_s,max_s\n")
        f.write("%d,%.3f,%.3f,%.3f,%.3f\n" % (len(lat), statistics.median(lat),
                lat[int(len(lat) * 0.95) - 1], p99, lat[-1]))
    print("freshness: n=%d p99=%.2fs (SLO 60s)" % (len(lat), p99))
else:
    print("freshness: NO SAMPLES")
PY
python3 /tmp/g090-fresh.py.$$ "$EV_DIR" /tmp/g090-pg.$$ /tmp/g090-ch.$$
rm -f /tmp/g090-fresh.py.$$ /tmp/g090-pg.$$ /tmp/g090-ch.$$

echo "== e2: forbidden-query drill (analytical scan on Postgres under load) =="
: > "$EV_DIR/forbidden_pg.csv"; echo "phase,iter,scan_ms,trips_p99_ms" >> "$EV_DIR/forbidden_pg.csv"
measure_trips_p99() {
  python3 - <<'PY'
import time, urllib.request, statistics
lat=[]
for _ in range(30):
    t0=time.time()
    try: urllib.request.urlopen("http://127.0.0.1:%s/api/v1/trips" % __import__('os').environ.get('PORT','18090'), timeout=5)
    except Exception: pass
    lat.append((time.time()-t0)*1000)
lat.sort(); print(int(lat[int(len(lat)*0.99)-1]))
PY
}
BASE_P99=$(measure_trips_p99); echo "baseline trips p99=${BASE_P99}ms"
for i in $(seq 1 8); do
  S=$(python3 -c 'import time;print(time.time())')
  PSQL "SELECT aggregate_id, count(*) FROM outbox_events GROUP BY aggregate_id ORDER BY 2 DESC;" >/dev/null
  E=$(python3 -c 'import time;print(time.time())')
  SCAN=$(python3 -c "print(int(($E-$S)*1000))")
  P99=$(measure_trips_p99)
  echo "loaded,$i,$SCAN,$P99" >> "$EV_DIR/forbidden_pg.csv"
done
echo "== evidence complete → $EV_DIR =="
rm -rf "/tmp/g090-done.$$" /tmp/g090-pending.$$
