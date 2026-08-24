#!/usr/bin/env bash
# Guide 060 acceptance drills:
#   (1) rebalance: kill a consumer mid-stream under load -> group stabilizes,
#       zero event loss (dedup absorbs reprocessing; duplicates counted)
#   (2) lag visibility: burst while consumers are down -> /metrics shows
#       per-partition kafka.consumer.lag > 0 during the drain
#   (3) replay safety: replay last hour of trip.events -> notifications row
#       count UNCHANGED (E-1 dedup machinery)
# Dev stack: compose postgres :5432 + kafka :9092; native redis :6379.
# PIDFILE + lsof port hygiene only (F-040-15/F-050-05 rules).
set -euo pipefail

APP_JAR="$(dirname "$0")/../app/target/app-*.jar"
P1=18080; P2=18081
B1="http://127.0.0.1:$P1"; B2="http://127.0.0.1:$P2"
PSQL="docker exec compose-postgres-1 psql -U openride -d openride -tA -c"
KCLI() { docker exec compose-kafka-1 /opt/kafka/bin/"$@"; }
LAGSUM() { KCLI kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
  --group notification --describe 2>/dev/null \
  | awk '$6 ~ /^[0-9]+$/ {s+=$6} END {print s+0}'; }
PASS=0; FAIL=0
ok()  { echo "  PASS: $1"; PASS=$((PASS+1)); }
bad() { echo "  FAIL: $1"; FAIL=$((FAIL+1)); }

docker exec compose-postgres-1 psql -U openride -d openride -c "SELECT 1" >/dev/null 2>&1 \
  || { echo "compose postgres required"; exit 1; }
KCLI kafka-broker-api-versions.sh --bootstrap-server localhost:9092 >/dev/null 2>&1 \
  || { echo "compose kafka required (make up)"; exit 1; }

PID1=/tmp/g060-app1.pid; PID2=/tmp/g060-app2.pid

boot_app() { # $1=port $2=pidfile $3=logfile [extra args...]
  local port=$1 pidfile=$2 logfile=$3; shift 3 || true
  local squatter
  squatter=$(lsof -ti :$port 2>/dev/null || true)
  if [ -n "$squatter" ]; then
    echo "  (killing orphaned listener on :$port)"
    kill -9 $squatter 2>/dev/null || true; sleep 1
  fi
  nohup java -jar $APP_JAR --server.port=$port \
    --spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/openride \
    --spring.kafka.bootstrap-servers=127.0.0.1:9092 "$@" \
    > "$logfile" 2>&1 &
  echo $! > "$pidfile"
}

wait_healthy() { # $1=base $2=seconds
  for _ in $(seq 1 "${2:-120}"); do
    curl -sf "$1/actuator/health" >/dev/null 2>&1 && return 0
    sleep 1
  done
  echo "app at $1 did not become healthy"; exit 1
}

killpid() { [ -f "$1" ] && kill -9 "$(cat "$1")" 2>/dev/null || true; }
cleanup() { killpid "$PID1"; killpid "$PID2"; }
trap cleanup EXIT

wait_drained() { # $1=timeout_seconds
  local deadline=$((SECONDS+$1))
  while [ $SECONDS -lt $deadline ]; do
    [ "$(LAGSUM)" = "0" ] && return 0
    sleep 2
  done
  return 1
}

emit_events() { # $1=count $2=payload_type — contract envelopes onto trip.events
  python3 - "$1" "$2" <<'PY' | docker exec -i compose-kafka-1 /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic trip.events >/dev/null 2>&1
import sys, time, datetime, random
n, etype = int(sys.argv[1]), sys.argv[2]
for i in range(n):
    ms = int(time.time()*1000)
    import uuid as _u
    eid = str(_u.uuid4())
    eid = eid[:14] + "7" + eid[15:19] + "9" + eid[20:]  # v7 nibble + RFC variant
    ts = datetime.datetime.now(datetime.timezone.utc).isoformat(timespec='milliseconds').replace('+00:00','Z')
    assert len(eid) == 36 and _u.UUID(eid).version == 7, eid
    agg = f"trip_{_u.uuid4()}" if etype.startswith("trip.") else f"drv_{_u.uuid4()}"
    _u.UUID(eid); _u.UUID(agg.split("_",1)[1])  # never emit an unparseable id
    print('{"event_id":"%s","event_type":"%s","version":1,"aggregate_id":"%s","occurred_at":"%s","producer":"app","trace_id":"%032x","payload":{}}' % (eid, etype, agg, ts, random.getrandbits(128)), flush=True)
    time.sleep(0.002)
PY
}

echo "== booting once to apply pending migrations (V5 notifications) =="
boot_app $P1 "$PID1" /tmp/g060-app1.log
wait_healthy $B1 180
killpid "$PID1"; sleep 2

TOTAL_EVENTS=${TOTAL_EVENTS:-6000}
BURST1=$((TOTAL_EVENTS/2)); BURST2=$((TOTAL_EVENTS-BURST1))

echo "== drill (1): rebalance — kill consumer mid-stream under load =="
boot_app $P1 "$PID1" /tmp/g060-app1.log
wait_healthy $B1 180
boot_app $P2 "$PID2" /tmp/g060-app2.log
wait_healthy $B2 180
sleep 10   # both group members joined

BEFORE=$($PSQL "SELECT count(*) FROM notifications WHERE event_type='trip.driver_assigned'")

# first half of the stream with both consumers alive (~BURST1 x 2ms + overhead)
emit_events $BURST1 trip.driver_assigned &
PRODUCER_PID=$!
sleep 4
killpid "$PID1"
echo "  killed consumer A mid-stream; group rebalances to B"
wait $PRODUCER_PID 2>/dev/null || true

emit_events $BURST2 trip.driver_assigned   # second half, consumer B only

if wait_drained 240; then ok "group stabilized and drained to zero lag after rebalance"
else bad "lag not drained within 240s"; fi

AFTER=$($PSQL "SELECT count(*) FROM notifications WHERE event_type='trip.driver_assigned'")
DELTA=$((AFTER-BEFORE))
DUPS=$(grep -c "deduped" /tmp/g060-app2.log || true)
[ "$DELTA" = "$TOTAL_EVENTS" ] \
  && ok "zero loss: $DELTA rows for $TOTAL_EVENTS events ($DUPS redelivery-dedupes handled)" \
  || bad "expected $TOTAL_EVENTS new rows, got $DELTA"
killpid "$PID2"; sleep 2

echo "== drill (2): lag visible in /metrics under load =="
# publish burst with NO consumers running -> committed offsets frozen;
# then boot one app and read its gauge while it drains
BEFORE=$($PSQL "SELECT count(*) FROM notifications WHERE event_type='trip.driver_assigned'")
emit_events ${LAG_BURST:-20000} trip.driver_assigned
# listener DISABLED in this instance: committed offsets stay frozen, so the
# gauge deterministically sees the full burst (no race against the drain)
boot_app $P1 "$PID1" /tmp/g060-app1.log --spring.kafka.listener.auto-startup=false --events.lag-refresh-ms=2000
wait_healthy $B1 180
FOUND=""
for _ in $(seq 1 30); do
  METRIC=$(curl -sf "$B1/actuator/metrics/kafka.consumer.lag" || true)
  VAL=$(echo "$METRIC" | python3 -c "
import json,sys
d=json.load(sys.stdin)
vals=[m['value'] for m in d.get('measurements',[]) if m['statistic']=='VALUE']
print(max(vals) if vals else '')" 2>/dev/null || true)
  if [ -n "$VAL" ] && python3 -c "exit(0 if float('$VAL')>0 else 1)" 2>/dev/null; then
    FOUND="$VAL"; break
  fi
  sleep 1
done
[ -n "$FOUND" ] && ok "kafka.consumer.lag exposed and positive under load (max=$FOUND)" \
  || bad "lag gauge absent or zero during burst"
curl -sf "$B1/actuator/metrics/kafka.consumer.lag?tag=topic:trip.events" >/dev/null 2>&1 \
  && ok "per-topic/tag breakdown queryable" || bad "tag breakdown not queryable"
killpid "$PID1"; sleep 2   # real consumer boots next to drain the backlog
boot_app $P1 "$PID1" /tmp/g060-app1.log
wait_healthy $B1 180
wait_drained 900 && ok "burst fully drained afterwards" || bad "burst backlog not drained"

echo "== drill (3): replay last hour -> notifications unchanged =="
N_BEFORE=$($PSQL "SELECT count(*) FROM notifications")
FROM=$(python3 -c "import datetime;print((datetime.datetime.now(datetime.timezone.utc)-datetime.timedelta(hours=1)).isoformat().replace('+00:00','Z'))")
killpid "$PID1"; sleep 2   # replay JVM joins the group itself; keep membership simple
make -C "$(dirname "$0")/.." replay TOPIC=trip.events FROM="$FROM" > /tmp/g060-replay.log 2>&1 \
  || { tail -20 /tmp/g060-replay.log; bad "replay CLI failed"; }
grep -q "\[replay\] done" /tmp/g060-replay.log \
  && ok "replay CLI completed ($(grep -o 'scanned=[0-9]* republished=[0-9]*' /tmp/g060-replay.log))" \
  || bad "replay did not report completion"

boot_app $P1 "$PID1" /tmp/g060-app1.log
wait_healthy $B1 180
wait_drained 300 && ok "redelivered backlog fully consumed" || bad "backlog not drained"
N_AFTER=$($PSQL "SELECT count(*) FROM notifications")
[ "$N_AFTER" = "$N_BEFORE" ] \
  && ok "replay safety: notifications row count unchanged ($N_AFTER)" \
  || bad "notifications changed: $N_BEFORE -> $N_AFTER"

echo
echo "drills-g060 summary: $PASS passed, $FAIL failed"
[ "$FAIL" = "0" ]
