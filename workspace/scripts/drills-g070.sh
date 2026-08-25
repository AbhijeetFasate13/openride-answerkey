#!/usr/bin/env bash
# Guide 070 acceptance drills:
#   (1) kill-the-relay campaign: >=100 randomized in-process halts at relay
#       boundaries under sustained trip-walk load -> reconciliation reports
#       zero divergence beyond accepted duplicate delivery (E-3)
#   (2) outbox stability: continuous load for STABILITY_MINUTES with short
#       retention -> table size bounded/plateaued
# Dev stack: compose postgres :5432 + kafka :9092, native redis :6379.
set -euo pipefail

APP_JAR="$(dirname "$0")/../app/target/app-*.jar"
PORT=18085
BASE="http://127.0.0.1:$PORT"
PSQL="docker exec compose-postgres-1 psql -U openride -d openride -tA -c"
PIDFILE=/tmp/g070-app.pid
MARKER_DIR=/tmp/fsi
LOCKDIR=/tmp/g070-drill.lock
TOTAL_KILLS=${TOTAL_KILLS:-100}
STABILITY_MINUTES=${STABILITY_MINUTES:-60}
PASS=0; FAIL=0
ok()  { echo "  PASS: $1"; PASS=$((PASS+1)); }
bad() { echo "  FAIL: $1"; FAIL=$((FAIL+1)); }

# single-instance guard (F-070-07b): overlapping campaigns corrupt fixtures,
# walked-list provenance and reconciliation evidence — refuse to double-run.
if ! mkdir "$LOCKDIR" 2>/dev/null; then
  echo "REFUSING: another g070 drill holds $LOCKDIR (stale? rmdir it)"; exit 1
fi

docker exec compose-postgres-1 psql -U openride -d openride -c "SELECT 1" >/dev/null 2>&1 \
  || { echo "compose postgres required"; exit 1; }
mkdir -p "$MARKER_DIR"; rm -f "$MARKER_DIR"/halted-* 2>/dev/null || true

killpid() { [ -f "$PIDFILE" ] && kill -9 "$(cat "$PIDFILE")" 2>/dev/null || true; rm -f "$PIDFILE"; }
cleanup() { killpid; rmdir "$LOCKDIR" 2>/dev/null || true; }
trap cleanup EXIT

boot_app() { # extra args passed through (fsi arming etc.)
  local squatter
  squatter=$(lsof -ti :$PORT 2>/dev/null || true)
  if [ -n "$squatter" ]; then
    echo "  (killing orphaned listener on :$PORT)"
    kill -9 $squatter 2>/dev/null || true; sleep 1
  fi
  nohup java -jar $APP_JAR --server.port=$PORT \
    --spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/openride \
    --spring.kafka.bootstrap-servers=127.0.0.1:9092 \
    --outbox.retention-hours=0 --outbox.cleanup-interval-ms=10000 \
    --ratelimit.capacity=1000000 --ratelimit.refill-per-second=500000 \
    "$@" > /tmp/g070-app.log 2>&1 &
  echo $! > "$PIDFILE"
}

wait_healthy() {
  for _ in $(seq 1 120); do
    curl -sf "$BASE/actuator/health" >/dev/null 2>&1 && return 0
    sleep 1
  done
  return 1
}

LAGSUM() { docker exec compose-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --group notification --describe 2>/dev/null \
  | awk '$6 ~ /^[0-9]+$/ {s+=$6} END {print s+0}'; }
wait_drained() {
  local deadline=$((SECONDS+$1))
  while [ $SECONDS -lt $deadline ]; do
    [ "$(LAGSUM)" = "0" ] && return 0; sleep 2
  done
  return 1
}

RIDER=$($PSQL "SELECT id FROM users WHERE email='rider0@seed.openride' LIMIT 1")

make_fixtures() { # $1=count — trips at MATCHING with available drivers
  local n=$1 i drv trip
  for ((i=0;i<n;i++)); do
    drv=$(python3 -c "import uuid;print(uuid.uuid4())")
    trip=$(python3 -c "import uuid;print(uuid.uuid4())")
    $PSQL "INSERT INTO users (id,email,phone,name) VALUES ('$drv','g070-$drv@t.openride','+918${drv:0:8}','Drill Driver') ON CONFLICT DO NOTHING" >/dev/null
    $PSQL "INSERT INTO drivers (id,license_number,status) VALUES ('$drv',substr(md5(random()::text),1,12),'AVAILABLE') ON CONFLICT DO NOTHING" >/dev/null
    $PSQL "INSERT INTO trips (id,rider_id,pickup_lat,pickup_lng,dropoff_lat,dropoff_lng,vehicle_type,status) VALUES ('$trip','$RIDER',12.9,77.6,13.0,77.7,'SEDAN','MATCHING')" >/dev/null
    echo "$trip"
  done
}

walk_trip() { # $1=tripId — full legal chain via API
  local t=$1 k
  for step in assign:driver_assigned arriving at-pickup start complete; do
    local ep=${step%%:*}
    k="g070-$t-$ep-$RANDOM"
    case $ep in
      assign)
        DRV=$($PSQL "SELECT id FROM drivers WHERE status='AVAILABLE' LIMIT 1")
        curl -sf -X POST "$BASE/api/v1/trips/$t/assign" -H 'Content-Type: application/json' \
          -H "Idempotency-Key: $k" -d "{\"driver_id\":\"$DRV\"}" >/dev/null ;;
      *) curl -sf -X POST "$BASE/api/v1/trips/$t/$ep" -H 'Content-Type: application/json' \
          -H "Idempotency-Key: $k" -d '{}' >/dev/null ;;
    esac
  done
}

echo "== booting clean app once (migrations + baseline) =="
boot_app; wait_healthy || { echo "app failed to boot"; exit 1; }

echo "== drill (1): kill-the-relay campaign ($TOTAL_KILLS randomized halts) =="
FIXTURES=$(make_fixtures $((TOTAL_KILLS*3)))
echo "$FIXTURES" > /tmp/g070-fixtures.txt
WALKED=/tmp/g070-walked.txt; : > "$WALKED"

KILLS=0; IDX=0
TRIPS=()
while IFS= read -r _t; do [ -n "$_t" ] && TRIPS+=("$_t"); done <<< "$FIXTURES"
while [ $KILLS -lt $TOTAL_KILLS ]; do
  POINT=$(shuf -e post-claim-pre-publish post-ack-pre-mark | head -1)
  COUNT=$((RANDOM % 15 + 1))
  boot_app "--fsi.kill-points=$POINT" "--fsi.kill-after=$COUNT" "--fsi.grace-ms=25000"
  # grace must cover startup AND the first walks must be under way before halts arm
  if ! wait_healthy; then
    bad "boot failed at kill #$KILLS"; killpid
    KILLS=$((KILLS+1))   # count it: a failed boot still consumed an iteration
    continue
  fi
  # sustained walk load until the halt lands; top up fixtures lazily — walks
  # burn ~1 trip/second with the limiter off, so 300 never lasted 100 kills
  walk_deadline=$((SECONDS+45))
  while [ $SECONDS -lt $walk_deadline ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; do
    if [ $(( ${#TRIPS[@]} - IDX )) -lt 60 ]; then
      while IFS= read -r _t; do
        [ -n "$_t" ] && TRIPS+=("$_t")
      done <<< "$(make_fixtures 120)"
    fi
    T=${TRIPS[$IDX]}; IDX=$((IDX+1))
    if walk_trip "$T"; then echo "$T" >> "$WALKED"; fi
    sleep 0.05
  done
  # wait for self-halt (max ~20s past deadline)
  halt_wait=0
  while kill -0 "$(cat "$PIDFILE")" 2>/dev/null && [ $halt_wait -lt 20 ]; do sleep 1; halt_wait=$((halt_wait+1)); done
  if ! kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
    KILLS=$((KILLS+1))
    [ $((KILLS % 10)) = "0" ] && echo "  ... $KILLS kills done (last point=$POINT count=$COUNT)"
  else
    killpid; KILLS=$((KILLS+1)); echo "  (kill #$KILLS forced externally; point=$POINT)"
  fi
  rm -f "$MARKER_DIR"/halted-* 2>/dev/null || true
done

echo "== reconciliation after campaign =="
boot_app; wait_healthy || { echo "final boot failed"; exit 1; }
wait_drained 300 && ok "all event backlog drained post-campaign" || bad "backlog not drained"
sleep 6  # let reconciliation job refresh gauges

MISSING=$(curl -sf "$BASE/actuator/metrics/reconciliation_missing_publish" | python3 -c "import json,sys;print(json.load(sys.stdin)['measurements'][0]['value'])" 2>/dev/null || echo "?")
UNPROC=$(curl -sf "$BASE/actuator/metrics/reconciliation_unprocessed" | python3 -c "import json,sys;print(json.load(sys.stdin)['measurements'][0]['value'])" 2>/dev/null || echo "?")
DUPES=$(curl -sf "$BASE/actuator/metrics/reconciliation_duplicate_effect" | python3 -c "import json,sys;print(json.load(sys.stdin)['measurements'][0]['value'])" 2>/dev/null || echo "?")

[ "$MISSING" = "0.0" ] && ok "MISSING_PUBLISH=0" || bad "MISSING_PUBLISH=$MISSING"
[ "$UNPROC" = "0.0" ] && ok "UNPROCESSED=0 (E-3)" || bad "UNPROCESSED=$UNPROC"
[ "$DUPES" = "0.0" ] && ok "DUPLICATE_EFFECT=0 (absorbed by E-1)" || bad "DUPLICATE_EFFECT=$DUPES"

# per-trip effect completeness (F-070-07a): CONTRACTED multiset — a fully
# walked trip persists exactly one notification each of driver_assigned,
# started, completed (consumer persists every applied lifecycle event).
TRIPPED_BAD=0
while read -r t; do
  SIG=$($PSQL "SELECT coalesce(string_agg(event_type, ',' ORDER BY event_type),'none') FROM notifications WHERE trip_id='$t'")
  [ "$SIG" = "trip.completed,trip.driver_assigned,trip.started" ] || TRIPPED_BAD=$((TRIPPED_BAD+1))
done < "$WALKED"
WALKED_N=$(wc -l < "$WALKED")
[ "$TRIPPED_BAD" = "0" ] \
  && ok "zero loss across $WALKED_N walked trips under $TOTAL_KILLS halts" \
  || bad "$TRIPPED_BAD/$WALKED_N trips missing effects"

echo "== drill (2): outbox stability over ${STABILITY_MINUTES}min continuous load =="
# F-070-07b: measure GROWTH over the window instead of deleting rows first —
# the blanket DELETE destroyed relay/audit evidence for earlier phases.
BASE=$($PSQL "SELECT count(*) FROM outbox_events")
MAXSIZE=$BASE; MINSIZE_AFTER_HALF=""
END=$((SECONDS + STABILITY_MINUTES*60))
i=0
while [ $SECONDS -lt $END ]; do
  if [ $IDX -lt ${#TRIPS[@]} ]; then
    T=${TRIPS[$IDX]}; IDX=$((IDX+1)); walk_trip "$T" >/dev/null 2>&1 || true
  else
    # recycle: create more fixtures as needed
    while IFS= read -r _t; do
      [ -n "$_t" ] && TRIPS+=("$_t")
    done <<< "$(make_fixtures 10)"
    IDX=${#TRIPS[@]}
  fi
  SIZE=$($PSQL "SELECT count(*) FROM outbox_events")
  [ "$SIZE" -gt "$MAXSIZE" ] && MAXSIZE=$SIZE
  ELAPSED=$(( (STABILITY_MINUTES*60) - (END-SECONDS) ))
  if [ $ELAPSED -gt $((STABILITY_MINUTES*30)) ] && [ -z "$MINSIZE_AFTER_HALF" ]; then
    MINSIZE_AFTER_HALF=$SIZE
  fi
  [ $((ELAPSED % 300)) = "0" ] && echo "  t=${ELAPSED}s outbox_size=$SIZE max=$MAXSIZE"
  sleep 0.3
done
FINAL=$($PSQL "SELECT count(*) FROM outbox_events")
GROWTH=$((FINAL - BASE))
echo "  final size=$FINAL peak=$MAXSIZE baseline=$BASE growth=$GROWTH"
[ "$GROWTH" -lt 2000 ] && ok "outbox bounded under continuous load (growth=$GROWTH peak=$MAXSIZE)" \
  || bad "outbox growth unbounded: growth=$GROWTH final=$FINAL peak=$MAXSIZE"

killpid
echo
echo "drills-g070 summary: $PASS passed, $FAIL failed"
[ "$FAIL" = "0" ]
