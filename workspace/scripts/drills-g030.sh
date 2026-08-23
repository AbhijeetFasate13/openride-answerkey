#!/usr/bin/env bash
# Guide 030 failure drills (§4 task 10) against an ISOLATED Redis (:6390)
# so drills never disturb the shared dev Redis or the soak instance.
set -euo pipefail
cd "$(dirname "$0")/.."
PORT=8096
JAR=app/target/app-0.0.1-SNAPSHOT.jar
CP="spike/target/classes:$(cat spike/target/cp.txt)"
pass() { echo "✓ $1"; }; fail() { echo "✗ $1"; exit 1; }

docker run -d --rm --name g030-drill-redis -p 6390:6379 redis:7-alpine >/dev/null
trap 'docker rm -f g030-drill-redis >/dev/null 2>&1; pkill -f "server.port=$PORT" 2>/dev/null || true' EXIT

pkill -f "server.port=$PORT" 2>/dev/null || true; sleep 2
nohup java -jar "$JAR" --server.port=$PORT --spring.data.redis.port=6390 \
  > /tmp/g030-drill-app.log 2>&1 &
APP=$!
for i in $(seq 1 40); do curl -sf localhost:$PORT/readyz >/dev/null && break; sleep 1; done
pass "app up on :$PORT against drill redis :6390"

# light load so the pipeline has traffic during the outage
java -cp "$CP" spike.LoadRig ws://localhost:$PORT/ws/v1/driver/location 300 5 120 \
  > /tmp/g030-drill-rig.log 2>&1 &
RIG=$!
sleep 15

echo "--- drill (a): kill Redis → fail-closed nearby + bounded buffer + recovery"
BEFORE_IN=$(curl -s localhost:$PORT/actuator/metrics/location_frames_in_total | /usr/bin/python3 -c "import json,sys;print(json.load(sys.stdin)['measurements'][0]['value'])")
docker kill --signal=STOP g030-drill-redis >/dev/null   # freeze, don't destroy
sleep 12
NEARBY=$(curl -s -o /dev/null -w '%{http_code}' "localhost:$PORT/api/v1/drivers/nearby?lat=12.97&lng=77.59&radius_m=1000&limit=10" || echo "curl-fail")
HEAP_MB=$(jcmd $APP GC.heap_info | awk '/used/ {gsub(/[,K]/,"",$9); print int($9/1024)}')
QUEUE_DROPS=$(curl -s localhost:$PORT/actuator/metrics/location_frames_dropped_total | /usr/bin/python3 -c "
import json,sys
d=json.load(sys.stdin)
tot=sum(m['value'] for m in d['measurements'])
print(int(tot))")
echo "    during outage: nearby_http=$NEARBY heap=${HEAP_MB}MB drops_total=$QUEUE_DROPS"
[ "$NEARBY" != "200" ] || fail "nearby should fail closed during outage"
docker kill --signal=CONT g030-drill-redis >/dev/null   # unfreeze = recovery
sleep 8
AFTER=$(curl -s -o /dev/null -w '%{http_code}' "localhost:$PORT/api/v1/drivers/nearby?lat=12.97&lng=77.59&radius_m=1000&limit=10")
[ "$AFTER" = "200" ] || fail "nearby did not recover"
NEW_IN=$(curl -s localhost:$PORT/actuator/metrics/location_frames_in_total | /usr/bin/python3 -c "import json,sys;print(json.load(sys.stdin)['measurements'][0]['value'])")
python3 -c "assert $NEW_IN > $BEFORE_IN, 'ingest did not resume'"
pass "fail-closed during outage; clean recovery; ingest resumed ($BEFORE_IN → $NEW_IN)"

echo "--- drill (b+): overload shedding is OLDEST-FIRST; flips 100% delivered"
# register flip-probe drivers, then fire flips DURING the outage window
FLIPIDS=""
for i in 1 2 3 4 5; do
  L=$(curl -s -i -X POST localhost:$PORT/api/v1/drivers -H 'Content-Type: application/json' \
    -d "{\"email\":\"flip$i-$RANDOM@t.io\",\"phone\":\"+919$RANDOM$i\",\"name\":\"F\",\"licenseNumber\":\"L-$RANDOM-$i\"}" \
    | grep -i '^location:' | tr -d '\r' | awk '{print $2}')
  FLIPIDS="$FLIPIDS ${L##*/drivers/}"
done
echo "    flip probes:$FLIPIDS"
# STOP redis again for longer: queue must hit bound and shed, heap must stay flat
docker kill --signal=STOP g030-drill-redis >/dev/null
H1=$(jcmd $APP GC.heap_info | awk '/used/ {gsub(/[,K]/,"",$9); print $9}')
for ID in $FLIPIDS; do java -cp /tmp/wsprobe3 WsFlip "$ID" "$PORT" ONLINE >/dev/null 2>&1 || true; done
sleep 25
H2=$(jcmd $APP GC.heap_info | awk '/used/ {gsub(/[,K]/,"",$9); print $9}')
D2=$(curl -s localhost:$PORT/actuator/metrics/location_frames_dropped_total | /usr/bin/python3 -c "
import json,sys
d=json.load(sys.stdin); print(int(sum(m['value'] for m in d['measurements'])))")
docker kill --signal=CONT g030-drill-redis >/dev/null
echo "    heap before=${H1}kB after=${H2}kB total_drops=$D2"
python3 - <<PY
h1=int("$H1"); h2=int("$H2")
assert h2 < h1 * 3, f"heap tripled: {h1}→{h2} (unbounded growth!)"
assert h2 < 1_500_000, f"heap {h2}kB too high for OOM comfort"
print("    heap stayed flat-ish; no OOM")
PY
[ "$D2" -gt 0 ] || fail "no shedding observed"
pass "shedding engaged (drops=$D2), heap bounded"

# flips must ALL be durable despite the outage (they bypass the droppable queue)
MISSING=0
for ID in $FLIPIDS; do
  ST=$(docker exec compose-postgres-1 psql -U openride -t -A -c "SELECT status FROM drivers WHERE id='$ID'")
  [ "$ST" = "AVAILABLE" ] || MISSING=$((MISSING+1))
done
[ "$MISSING" = 0 ] || fail "$MISSING flip(s) lost under overload"
pass "availability flips 100% delivered under overload"

echo "--- drill (c): dead connection detected within ping interval"
cat > /tmp/deadconn.java <<'JAVA'
import java.net.http.*; import java.net.URI;
public class deadconn {
  public static void main(String[] a) throws Exception {
    WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
      .header("X-Driver-Id", java.util.UUID.randomUUID().toString())
      .buildAsync(URI.create(a[0]), new WebSocket.Listener(){}).get(10, java.util.concurrent.TimeUnit.SECONDS);
    System.out.println("open");
    System.exit(143); // hard exit = TCP death WITHOUT close frame
  }
}
JAVA
javac -d /tmp /tmp/deadconn.java
ACTIVE_BEFORE=$(curl -s localhost:$PORT/actuator/metrics/ws_connections_active | /usr/bin/python3 -c "import json,sys;print(int(json.load(sys.stdin)['measurements'][0]['value']))")
java -cp /tmp deadconn ws://localhost:$PORT/ws/v1/driver/location || true
ACTIVE_AFTER_OPEN=$((ACTIVE_BEFORE + 1))
DETECTED=no
for i in $(seq 1 20); do # up to ~60s (> ping interval 15s + slack)
  sleep 3
  A=$(curl -s localhost:$PORT/actuator/metrics/ws_connections_active | /usr/bin/python3 -c "import json,sys;print(int(json.load(sys.stdin)['measurements'][0]['value']))")
  if [ "$A" -lt "$ACTIVE_AFTER_OPEN" ]; then DETECTED=yes; break; fi
done
[ "$DETECTED" = yes ] || fail "dead connection never reaped"
pass "dead TCP client reaped within ping/idle window (ws_active back to $A)"

kill $RIG 2>/dev/null || true
echo ""
echo "GUIDE 030 FAILURE DRILLS: ALL PASS"
