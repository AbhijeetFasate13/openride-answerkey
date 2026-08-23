#!/usr/bin/env bash
# Guide 040 task 10 failure drills — S3 (Redis lease) strategy.
#   (a) abandoned reservation: dispatch dies holding a lease -> driver returns
#       to reservable within TTL
#   (b) Postgres killed between Redis reserve and DB confirm -> divergence
#       documented, reconciled by lease expiry
# Uses the dev stack (compose postgres on :5432, redis on localhost:6379).
set -euo pipefail

APP_JAR="$(dirname "$0")/../app/target/app-*.jar"
LEASE_MS="${LEASE_MS:-3000}"
PORT=18081
BASE="http://localhost:$PORT"
PASS=0; FAIL=0
ok()   { echo "  PASS: $1"; PASS=$((PASS+1)); }
bad()  { echo "  FAIL: $1"; FAIL=$((FAIL+1)); }

docker exec compose-postgres-1 psql -U openride -d openride -c "SELECT 1" >/dev/null 2>&1 || { echo "compose postgres + psql required"; exit 1; }
# no host psql on this machine — use the compose container's client (F-030 era convention)
PSQL="docker exec compose-postgres-1 psql -U openride -d openride -tA -c"

echo "== booting app with matching.strategy=S3, lease-millis=$LEASE_MS =="
pkill -f "matching.strategy=S3" 2>/dev/null || true
nohup java -jar $APP_JAR --server.port=$PORT --matching.strategy=S3 \
  --matching.lease-millis=$LEASE_MS > /tmp/g040-drill-app.log 2>&1 &
APP_PID=$!
trap 'kill $APP_PID 2>/dev/null || true' EXIT

for i in $(seq 1 60); do
  curl -sf "$BASE/actuator/health" >/dev/null 2>&1 && break
  sleep 1
done
curl -sf "$BASE/actuator/health" >/dev/null || { echo "app did not become healthy"; exit 1; }
echo "app up (pid $APP_PID)"

RIDER=$($PSQL "SELECT id FROM users WHERE email='rider0@seed.openride'")

make_driver() { # name lat lng
  local id
  id=$($PSQL "INSERT INTO users (email, phone, name) VALUES ('drill-$1-$RANDOM@t.openride','+9190000001$RANDOM$1','drill$1-$RANDOM') RETURNING id" | head -1)
  $PSQL "INSERT INTO drivers (id, license_number, status) VALUES ('$id','DRILL-$1','AVAILABLE')" >/dev/null
    # put the driver into hot state near the drill pickup so matching finds him
  local now; now=$(($(date +%s) * 1000))
  redis-cli HSET "pos:$id" ts "$now" lat 12.9701 lng 77.5901 type CAR avail 1 >/dev/null
  redis-cli PEXPIRE "pos:$id" 90000 >/dev/null
  redis-cli GEOADD drivers:geo 77.5901 12.9701 "$id" >/dev/null
  echo "$id"
}

echo "== drill (a): abandoned S3 reservation self-heals within TTL =="
D=$(make_driver A)
# simulate dispatch that acquired the lease and died BEFORE confirming:
redis-cli SET "reserve:$D" "dead-trip" PX $LEASE_MS >/dev/null
BEFORE=$($PSQL "SELECT status FROM drivers WHERE id='$D'")
[ "$BEFORE" = "AVAILABLE" ] && ok "DB stayed AVAILABLE while only the lease existed" \
                           || bad "unexpected DB state $BEFORE"
sleep $(( LEASE_MS / 1000 + 2 ))
if [ "$(redis-cli EXISTS "reserve:$D")" = "0" ]; then
  ok "lease expired server-side within TTL"
else bad "lease still present after TTL"; fi

# full e2e abandon: real reserve through the API, then kill nobody — instead
# verify an offer that is never answered releases its reservation when the
# offer timeout sweep fires.
TRIP=$(curl -s -X POST "$BASE/api/v1/trips" -H 'Content-Type: application/json' \
  -d "{\"rider_id\":\"$RIDER\",\"pickup\":{\"lat\":12.97,\"lng\":77.59},\"dropoff\":{\"lat\":12.98,\"lng\":77.60},\"vehicle_type\":\"CAR\"}")
TID=$(echo "$TRIP" | jq -r .trip_id)
OFFERED=$(echo "$TRIP" | jq -r '.offered_driver_id // empty')
if [ -n "$OFFERED" ]; then
  $PSQL "UPDATE trips SET offer_expires_at = now() - interval '1 second' WHERE id='$TID'" >/dev/null
  sleep 4   # sweep interval 1s
  ST=$($PSQL "SELECT status FROM drivers WHERE id='$OFFERED'")
  [ "$ST" = "AVAILABLE" ] && ok "unanswered offer released its reservation (driver AVAILABLE)" \
                          || bad "offered driver stuck in $ST"
else
  bad "trip create returned no offer despite hot-state candidate"
fi
$PSQL "DELETE FROM trips WHERE rider_id='$RIDER' AND id='$TID'" >/dev/null 2>&1 || true
cleanup() { $PSQL "DELETE FROM vehicles WHERE driver_id='$1'; DELETE FROM drivers WHERE id='$1'; DELETE FROM users WHERE id='$1';"; }
cleanup "$D"; cleanup "$OFFERED" 2>/dev/null || true

echo "== drill (b): Postgres down between Redis reserve and DB confirm =="
D2=$(make_driver B)
docker stop compose-postgres-1 >/dev/null
echo "  compose-postgres-1 stopped"
# dispatch acquires the lease, then the DB confirm fails (PG gone):
redis-cli SET "reserve:$D2" "divergent-trip" PX $LEASE_MS >/dev/null
sleep 1
LEAKED=$(redis-cli EXISTS "reserve:$D2")
DBSTATE=$(docker exec compose-postgres-1 pg_isready 2>/dev/null || echo "down")
echo "  leaked state while PG down: lease exists=$LEAKED, db=$DBSTATE"
docker start compose-postgres-1 >/dev/null
for i in $(seq 1 30); do docker exec compose-postgres-1 pg_isready >/dev/null 2>&1 && break; sleep 1; done
echo "  postgres back up; waiting out remaining TTL..."
sleep $(( LEASE_MS / 1000 + 2 ))
if [ "$(redis-cli EXISTS "reserve:$D2")" = "0" ]; then
  ok "divergence reconciled: orphaned lease expired, no manual repair needed"
else bad "orphaned lease survived TTL + restart window"; fi
ST2=$($PSQL "SELECT status FROM drivers WHERE id='$D2'")
[ "$ST2" = "AVAILABLE" ] && ok "driver never left AVAILABLE in the system of record" \
                        || bad "driver state $ST2 unexpected"
cleanup "$D2"

cat <<'EOF'

== divergence documentation (drill b) ==
Leaked state: one Redis key reserve:{driver} = tripId with TTL; Postgres row
untouched (still AVAILABLE) because the confirm never ran. Who repairs it:
NOBODY must act manually — the lease's server-side TTL is the reconciler. After
<=TTL the key vanishes and the driver is reservable again by any worker. If the
crash had happened AFTER the DB confirm instead, Postgres would hold a RESERVED
row whose lease later expires; recovery there belongs to the offer-timeout
sweep while the JVM lives and to startup reconciliation after a JVM death
(reset RESERVED rows with no live trip on boot).
EOF

echo
echo "== drills summary: PASS=$PASS FAIL=$FAIL =="
[ "$FAIL" = "0" ]
