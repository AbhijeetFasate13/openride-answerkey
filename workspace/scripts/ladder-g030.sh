#!/usr/bin/env bash
# Guide 030 task 8: ladder rungs 1k → 5k → 10k conns (1 msg/s per conn).
# Boots the app, runs each rung, captures the six contracted metrics + heap/fds.
set -euo pipefail
cd "$(dirname "$0")/.."

PORT=8095
JAR=app/target/app-0.0.1-SNAPSHOT.jar
OUT=docs/loadtest/g030-rungs
mkdir -p "$OUT"
CP="spike/target/classes:$(cat spike/target/cp.txt)"

pkill -f "$JAR" 2>/dev/null || true; sleep 2
nohup java -jar "$JAR" --server.port=$PORT > /tmp/g030-app.log 2>&1 &
APP=$!
for i in $(seq 1 40); do curl -sf localhost:$PORT/readyz >/dev/null && break; sleep 1; done
trap 'kill -9 $APP 2>/dev/null || true' EXIT

snap() { # snap <label>
  local L=$1
  {
    echo "== $L $(date -u +%FT%TZ)"
    for m in location_frames_in_total location_frames_dropped_total \
             ws_connections_active ingest_latency_seconds \
             nearby_read_latency_seconds redis_write_latency_seconds; do
      curl -s "localhost:$PORT/actuator/metrics/$m" | tr -d '\n'; echo
    done
    echo "heap: $(jcmd $APP GC.heap_info 2>/dev/null | awk '/used/ {print $3, $8}')"
    echo "fds: $(lsof -p $APP 2>/dev/null | wc -l | tr -d ' ')"
  } >> "$OUT/metrics.txt"
}

for RUNG in "1000 60 rung1k" "5000 120 rung5k" "10000 600 rung10k"; do
  set -- $RUNG; N=$1; SECS=$2; NAME=$3
  echo "=== $NAME: $N conns x 1 msg/s for ${SECS}s ==="
  snap "$NAME pre"
  java -cp "$CP" spike.LoadRig ws://localhost:$PORT/ws/v1/driver/location "$N" 1 "$SECS" \
    | tee "$OUT/$NAME.loadrig.txt"
  sleep 5 # let the writer drain the tail
  snap "$NAME post"
done

echo "=== nearby read probe during idle-with-state ==="
java -cp "$CP" spike.LoadRig ws://localhost:$PORT/ws/v1/driver/location 200 1 20 >/dev/null
sleep 2
for i in $(seq 1 200); do
  curl -s -o /dev/null "localhost:$PORT/api/v1/drivers/nearby?lat=12.97&lng=77.59&radius_m=5000&limit=50"
done
snap "nearby-after-probe"
echo "DONE ladder — see $OUT/"
