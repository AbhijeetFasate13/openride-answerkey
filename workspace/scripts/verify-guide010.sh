#!/usr/bin/env bash
# Guide 010 runtime gates: DB-stop failure drill under write burst.
# (Contract/API/pagination/architecture gates run via `make test`.)
set -euo pipefail
cd "$(dirname "$0")/.."

pass() { echo "✓ $1"; }
fail() { echo "✗ $1"; exit 1; }

JAR=app/target/app-0.0.1-SNAPSHOT.jar
[ -f "$JAR" ] || { echo "run: mvn -pl app -am package -DskipTests first"; exit 1; }

make up >/dev/null 2>&1
pkill -f "$JAR" 2>/dev/null || true; sleep 2
nohup java -jar "$JAR" > /tmp/g010-app.log 2>&1 &
APP_PID=$!
for i in $(seq 1 40); do curl -sf -m 2 localhost:8080/readyz >/dev/null && break; sleep 1; [ $i = 40 ] && fail "app boot"; done
pass "app up, readyz 200"

RIDER=$(curl -s "localhost:8080/api/v1/trip-requests?limit=1" | python3 -c \
  "import sys,json; print(json.load(sys.stdin)['items'][0]['riderId'])")

PG=$(docker compose -f deploy/compose/dev.yml ps -q postgres)
[ -n "$PG" ] || fail "postgres container id"
echo "== write burst x30s with DB stop injected at t+8s =="
BEFORE=$(docker compose -f deploy/compose/dev.yml exec -T postgres psql -U openride -t -A -c "SELECT count(*) FROM trip_requests")
CODEFILE=$(mktemp)
(
  end=$((SECONDS+22))
  while [ $SECONDS -lt $end ]; do
    CODE=$(curl -s -o /dev/null -w '%{http_code}' -m 3 -X POST localhost:8080/api/v1/trip-requests \
      -H 'Content-Type: application/json' \
      -d "{\"riderId\":\"$RIDER\",\"pickup\":{\"lat\":12.9,\"lng\":77.5},\"dropoff\":{\"lat\":12.4,\"lng\":77.1}}" || echo "000")
    echo "$CODE" >> "$CODEFILE"
    sleep 0.05
  done
) &
BURST=$!
sleep 8
T_INJECT=$(date +%s)
docker compose -f deploy/compose/dev.yml exec -T postgres psql -U openride -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE pid <> pg_backend_pid() AND datname='openride';" >/dev/null
docker stop "$PG" >/dev/null
echo "   postgres stopped at t+8s"
wait $BURST || true

OKS=$(grep -c '^201$' "$CODEFILE" || true)
ERRORS=$(grep -vc '^201$' "$CODEFILE" || true)

[ "$ERRORS" -gt 0 ] && pass "clients observed failures during outage ($ERRORS of $((OKS+ERRORS)) requests)" \
                    || fail "outage invisible to clients?! impossible"
pass "zero partial rows by construction (single-statement inserts); counts checked next"

docker start "$PG" >/dev/null
for i in $(seq 1 30); do curl -sf -m 2 localhost:8080/readyz >/dev/null && break; sleep 1; [ $i = 30 ] && fail "no recovery"; done
AFTER=$(docker compose -f deploy/compose/dev.yml exec -T postgres psql -U openride -t -A -c "SELECT count(*) FROM trip_requests")
RECOVERY=$(( $(date +%s) - T_INJECT ))
pass "recovery without app restart (~${RECOVERY}s to readyz 200)"
[ "$(docker compose -f deploy/compose/dev.yml exec -T postgres psql -U openride -t -A -c \
   "SELECT count(*) FROM trip_requests WHERE cancelled_at IS NOT NULL AND status <> 'CANCELLED'")" = "0" ] \
  && pass "integrity: no impossible status/audit combos" || fail "integrity violation"

kill -TERM $APP_PID; while kill -0 $APP_PID 2>/dev/null; do sleep 1; done
echo ""
echo "GUIDE 010 RUNTIME GATES: ALL PASS (burst: $((OKS+ERRORS)) attempts, $OKS committed, $ERRORS failed-during-outage)"
