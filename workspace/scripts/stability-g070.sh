#!/usr/bin/env bash
# Guide 070 stability gate driver (F-070-13): dedicated single-boot process.
# Boots the app ONCE (own child, proven-clean context), walks fixtures
# continuously for STABILITY_MINUTES, samples outbox depth; PASS = final < 2000.
set -euo pipefail
STABILITY_MINUTES=${STABILITY_MINUTES:-60}
PORT=18085; BASE="http://127.0.0.1:$PORT"
PSQL="docker exec compose-postgres-1 psql -U openride -d openride -tA -c"
APP_JAR="$(dirname "$0")/../app/target/app-*.jar"
LOCKDIR=/tmp/g070-stab.lock
if ! mkdir "$LOCKDIR" 2>/dev/null; then
  o=$(cat "$LOCKDIR/owner" 2>/dev/null || true)
  if [ -n "$o" ] && ! kill -0 "$o" 2>/dev/null; then rm -rf "$LOCKDIR"; mkdir "$LOCKDIR"; else echo "REFUSING: live stability driver ${o:-?}"; exit 1; fi
fi
echo $$ > "$LOCKDIR/owner"
APPPID=""
trap '[ -n "${APPPID:-}" ] && kill "$APPPID" 2>/dev/null || true; rm -f "$LOCKDIR/owner"; rmdir "$LOCKDIR" 2>/dev/null || true' EXIT

docker exec compose-postgres-1 psql -U openride -d openride -c "SELECT 1" >/dev/null 2>&1 || { echo "compose postgres required"; exit 1; }
RIDER=$($PSQL "SELECT id FROM users WHERE email='rider0@seed.openride' LIMIT 1")

squash() { local p; p=$(lsof -ti :$PORT 2>/dev/null || true); [ -n "$p" ] && { kill -9 $p 2>/dev/null || true; sleep 1; }; return 0; }
squash
nohup java -jar $APP_JAR --server.port=$PORT \
  --spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/openride \
  --spring.kafka.bootstrap-servers=127.0.0.1:9092 \
  --outbox.retention-hours=0 --outbox.cleanup-interval-ms=10000 \
  --ratelimit.capacity=1000000 --ratelimit.refill-per-second=500000 \
  > /tmp/g070-stab-app.log 2>&1 &
APPPID=$!
for _ in $(seq 1 120); do curl -sf "$BASE/actuator/health" >/dev/null 2>&1 && break; sleep 1; done
curl -sf "$BASE/actuator/health" >/dev/null || { echo "boot failed"; exit 1; }
echo "app up (pid $APPPID); driving continuous load for ${STABILITY_MINUTES}min"

mk() { # $1=count -> echoes new trip ids, one per line
  local n=$1 i drv trip
  for ((i=0;i<n;i++)); do
    drv=$(python3 -c "import uuid;print(uuid.uuid4())")
    trip=$(python3 -c "import uuid;print(uuid.uuid4())")
    $PSQL "INSERT INTO users (id,email,phone,name) VALUES ('$drv','g070s-$drv@t.openride','+918${drv:0:8}','Stab') ON CONFLICT DO NOTHING" >/dev/null
    $PSQL "INSERT INTO drivers (id,license_number,status) VALUES ('$drv',substr(md5(random()::text),1,12),'AVAILABLE') ON CONFLICT DO NOTHING" >/dev/null
    $PSQL "INSERT INTO trips (id,rider_id,pickup_lat,pickup_lng,dropoff_lat,dropoff_lng,vehicle_type,status) VALUES ('$trip','$RIDER',12.9,77.6,13.0,77.7,'SEDAN','MATCHING')" >/dev/null
    echo "$trip"
  done
}

END=$((SECONDS + STABILITY_MINUTES*60))
MAX=0; WALKED=0; FAILED=0
POOL=()
while [ $SECONDS -lt $END ]; do
  if [ ${#POOL[@]} -eq 0 ]; then
    while IFS= read -r _t; do [ -n "$_t" ] && POOL+=("$_t"); done <<< "$(mk 10)"
  fi
  T=${POOL[0]}; POOL=("${POOL[@]:1}")
  DRV=$($PSQL "SELECT id FROM drivers WHERE status='AVAILABLE' LIMIT 1")
  okall=1
  for step in assign arriving at-pickup start complete; do
    if [ "$step" = assign ]; then BODY="{\"driver_id\":\"$DRV\"}"; else BODY='{}'; fi
    CODE=$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 -X POST "$BASE/api/v1/trips/$T/$step" \
      -H 'Content-Type: application/json' -H "Idempotency-Key: stab-$T-$step-$RANDOM-$RANDOM" -d "$BODY")
    [ "$CODE" = "200" ] || { okall=0; FAILED=$((FAILED+1)); echo "$(date '+%H:%M:%S') FAIL $CODE ${T:0:8} $step" >> /tmp/g070-walkfails.txt; break; }
  done
  [ "$okall" = "1" ] && WALKED=$((WALKED+1))
  SIZE=$($PSQL "SELECT count(*) FROM outbox_events")
  [ "$SIZE" -gt "$MAX" ] && MAX=$SIZE
  EL=$((STABILITY_MINUTES*60-(END-SECONDS)))
  if [ $((EL % 60)) -lt 2 ]; then echo "  t=${EL}s outbox=$SIZE max=$MAX walked=$WALKED fail=$FAILED"; fi
done
FINAL=$($PSQL "SELECT count(*) FROM outbox_events")
NOTIF=$($PSQL "SELECT count(*) FROM notifications n JOIN trips t ON t.id=n.trip_id WHERE t.created_at > now() - interval '${STABILITY_MINUTES} minutes'")
echo "final=$FINAL peak=$MAX walked=$WALKED fail=$FAILED effects_on_new_trips=$NOTIF"
if [ "$FINAL" -lt 2000 ] && [ "$FAILED" -eq 0 ] && [ "$NOTIF" -ge $((WALKED*3*90/100)) ]; then
  echo "PASS: outbox bounded under real continuous load (final=$FINAL peak=$MAX, $WALKED trips walked, effects>=90%)"
  exit 0
fi
echo "FAIL: final=$FINAL peak=$MAX walked=$WALKED fail=$FAILED effects=$NOTIF"
exit 1
