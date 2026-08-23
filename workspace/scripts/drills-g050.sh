#!/usr/bin/env bash
# Guide 050 task 7 failure drills (T-3):
#   (a) kill -9 after commit, before intent execution -> restart executes the
#       intent exactly once (dedup asserted); late replay returns stored result
#   (b) kill -9 mid-transition transaction -> rollback clean, retry succeeds
# Uses the dev stack (compose postgres :5432). PIDFILE discipline only
# (F-040-15: never pkill -f a pattern present in this script's own text).
set -euo pipefail

APP_JAR="$(dirname "$0")/../app/target/app-*.jar"
PORT=18082
BASE="http://127.0.0.1:$PORT"
PSQL="docker exec compose-postgres-1 psql -U openride -d openride -tA -c"
PASS=0; FAIL=0
ok()  { echo "  PASS: $1"; PASS=$((PASS+1)); }
bad() { echo "  FAIL: $1"; FAIL=$((FAIL+1)); }

docker exec compose-postgres-1 psql -U openride -d openride -c "SELECT 1" >/dev/null 2>&1 \
  || { echo "compose postgres required"; exit 1; }

boot_app() { # extra args...
  # port hygiene: an orphaned unflagged JVM squatting on $PORT poisons drills
  local squatter
  squatter=$(lsof -ti :$PORT 2>/dev/null || true)
  if [ -n "$squatter" ]; then
    echo "  (killing orphaned listener on :$PORT: $squatter)"
    kill -9 $squatter 2>/dev/null || true
    sleep 1
  fi
  if [ -f /tmp/g050-app.pid ]; then
    kill -9 "$(cat /tmp/g050-app.pid)" 2>/dev/null || true
    sleep 1
  fi
  nohup java -jar $APP_JAR --server.port=$PORT \
    --spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/openride "$@" \
    > /tmp/g050-drill-app.log 2>&1 &
  echo $! > /tmp/g050-app.pid
  for i in $(seq 1 60); do
    curl -sf "$BASE/actuator/health" >/dev/null 2>&1 && return 0
    sleep 1
  done
  echo "app did not become healthy"; exit 1
}

kill9() { kill -9 "$(cat /tmp/g050-app.pid)" 2>/dev/null || true; sleep 1; }

trap 'kill9' EXIT

# --- migrations first: Flyway applies at boot ------------------------------
echo "== booting once to apply pending migrations =="
boot_app
kill9

# --- deterministic fixtures (idempotent reruns) ---------------------------
RIDER=$($PSQL "SELECT id FROM users WHERE email='rider0@seed.openride' LIMIT 1")
TRIP_A=$($PSQL "INSERT INTO trips (rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng,
  vehicle_type, status) VALUES ('$RIDER',12.9,77.5,12.95,77.55,'CAR','TRIP_STARTED') RETURNING id" | head -1)
TRIP_B=$($PSQL "INSERT INTO trips (rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng,
  vehicle_type, status) VALUES ('$RIDER',12.9,77.5,12.95,77.55,'CAR','DRIVER_AT_PICKUP')
  RETURNING id" | head -1)

echo "== drill (a): kill -9 after commit, before intent execution =="
boot_app --fsm.intent-pause-ms=15000
KEY_A="drill-a-$TRIP_A"
RESP_A=$(curl -s -w '\n%{http_code}' -X POST "$BASE/api/v1/trips/$TRIP_A/complete" \
  -H 'Idempotency-Key: '"$KEY_A" -H 'Content-Type: application/json' -d '')
CODE_A=$(echo "$RESP_A" | tail -1)
BODY_A=$(echo "$RESP_A" | head -1)
[ "$CODE_A" = "200" ] && ok "commit succeeded before kill" || { bad "complete returned $CODE_A"; exit 1; }
sleep 2   # commit is done; executor is now paused before its effect
kill9

boot_app   # normal restart -> startup recovery must re-drive the intent
for i in $(seq 1 20); do
  N=$($PSQL "SELECT count(*) FROM intent_effects WHERE dedup_key='notify-completed-$TRIP_A'")
  [ "$N" = "1" ] && break
  sleep 1
done
N=$($PSQL "SELECT count(*) FROM intent_effects WHERE dedup_key='notify-completed-$TRIP_A'")
[ "$N" = "1" ] && ok "intent executed exactly once after recovery" || bad "effect count=$N"
DONE=$($PSQL "SELECT bool_and(done) FROM pending_intents WHERE trip_id='$TRIP_A'")
[ "$DONE" = "t" ] && ok "pending intent marked done" || bad "pending_intents.done=$DONE"
REPLAY=$(curl -s -w '\n%{http_code}' -X POST "$BASE/api/v1/trips/$TRIP_A/complete" \
  -H 'Idempotency-Key: '"$KEY_A" -H 'Content-Type: application/json' -d '')
[ "$(echo "$REPLAY" | tail -1)" = "200" ] \
  && [ "$(echo "$REPLAY" | head -1)" = "$BODY_A" ] \
  && ok "late retry returns stored 200 verbatim (no resurrection)" || bad "replay diverged"
ST=$($PSQL "SELECT status FROM trips WHERE id='$TRIP_A'")
[ "$ST" = "TRIP_COMPLETED" ] && ok "trip stays TRIP_COMPLETED" || bad "status=$ST"

echo "== drill (b): kill -9 mid-transition transaction =="
boot_app --fsm.tx-pause-ms=20000
KEY_B="drill-b-$TRIP_B"
curl -s -o /dev/null -X POST "$BASE/api/v1/trips/$TRIP_B/start" \
  -H 'Idempotency-Key: '"$KEY_B" -H 'Content-Type: application/json' -d '' &
CURL_PID=$!
sleep 3        # request is inside the transition tx, paused before commit
kill9
wait $CURL_PID 2>/dev/null || true

boot_app   # clean restart; PG has rolled back the orphaned tx
ST=$($PSQL "SELECT status FROM trips WHERE id='$TRIP_B'")
[ "$ST" = "DRIVER_AT_PICKUP" ] && ok "mid-tx kill rolled back cleanly" || bad "status=$ST"
CODE_RETRY=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/v1/trips/$TRIP_B/start" \
  -H 'Idempotency-Key: '"$KEY_B"'-retry' -H 'Content-Type: application/json' -d '')
[ "$CODE_RETRY" = "200" ] && ok "retry succeeds after rollback" || bad "retry=$CODE_RETRY"
ROWS=$($PSQL "SELECT count(*) FROM trip_transitions WHERE trip_id='$TRIP_B'
  AND to_status='TRIP_STARTED'")
[ "$ROWS" = "1" ] && ok "exactly one STARTED transition row" || bad "rows=$ROWS"

echo
echo "g050 drills: PASS=$PASS FAIL=$FAIL"
[ "$FAIL" = "0" ]
