#!/usr/bin/env bash
# Stage 0 acceptance-gate runner (guide 000 §5) — automates the human drill so the
# numbers are reproducible. Usage: ./scripts/verify-stage0.sh
set -euo pipefail
cd "$(dirname "$0")/.."

pass() { echo "✓ $1"; }
fail() { echo "✗ $1"; exit 1; }

echo "== gate: dev deps healthy =="
make up >/dev/null 2>&1
docker compose -f deploy/compose/dev.yml ps | grep -q "(healthy)" || fail "services not healthy"
pass "postgres+redis healthy via make up"

JAR=app/target/app-0.0.1-SNAPSHOT.jar
[ -f "$JAR" ] || { mvn -B -ntp -q -DskipTests package; }

echo "== boot app (fresh process) =="
pkill -f "$JAR" 2>/dev/null || true; sleep 2
nohup java -jar "$JAR" > /tmp/stage0-app.log 2>&1 &
APP_PID=$!
for i in $(seq 1 30); do curl -sf localhost:8080/healthz >/dev/null && break; sleep 1; [ $i = 30 ] && fail "app did not boot"; done
pass "app booted"

echo "== gate: contract endpoints =="
[ "$(curl -s localhost:8080/healthz)" = '{"status":"ok"}' ] && pass "/healthz body" || fail "/healthz body"
[ "$(curl -s -o /dev/null -w '%{http_code}' localhost:8080/readyz)" = "200" ] && pass "/readyz 200 with DB" || fail "/readyz should be 200"

echo "== gate: JSON log line from request =="
curl -s localhost:8080/healthz >/dev/null; sleep 1
LAST=$(grep 'healthz probed' /tmp/stage0-app.log | tail -1)
echo "$LAST" | jq -e '.level == "INFO"' >/dev/null && pass "log line JSON + .level" || fail "JSON log gate"

PG=$(docker compose -f deploy/compose/dev.yml ps -q postgres)

echo "== FAILURE DRILL #1: docker stop postgres mid-run =="
T0=$(date +%s)
docker stop "$PG" >/dev/null
sleep 3
READY_DURING=$(curl -s -o /dev/null -w '%{http_code}' localhost:8080/readyz)
HEALTH_DURING=$(curl -s -o /dev/null -w '%{http_code}' localhost:8080/healthz)
[ "$READY_DURING" = "503" ] && pass "readyz degraded to 503 while DB down" || fail "readyz=$READY_DURING during outage"
[ "$HEALTH_DURING" = "200" ] && pass "healthz stayed 200 (liveness independent)" || fail "healthz=$HEALTH_DURING"
docker start "$PG" >/dev/null
for i in $(seq 1 30); do
  [ "$(curl -s -o /dev/null -w '%{http_code}' localhost:8080/readyz)" = "200" ] && break
  sleep 1; [ $i = 30 ] && fail "readyz never recovered"
done
T1=$(date +%s)
pass "readyz recovered to 200 WITHOUT app restart in ~$((T1-T0))s total"

echo "== graceful shutdown under SIGTERM =="
(curl -s -o /tmp/drill-sleep.json -w "%{http_code}" -X POST "localhost:8080/dev/sleep?ms=4000" > /tmp/drill-sleep.code &)
sleep 1
S0=$(date +%s); kill -TERM $APP_PID
while kill -0 $APP_PID 2>/dev/null; do sleep 1; done
S1=$(date +%s)
[ "$(cat /tmp/drill-sleep.code)" = "200" ] && pass "in-flight request completed 200" || fail "in-flight lost"
D=$((S1-S0)); [ $D -lt 30 ] && pass "exit after ${D}s (<30)" || fail "exit ${D}s"

echo "== data lifecycle: survives down, destroyed by nuke =="
make up >/dev/null 2>&1
docker compose -f deploy/compose/dev.yml exec -T postgres psql -U openride -c "CREATE TABLE IF NOT EXISTS stage0_probe(id int);" >/dev/null
make down >/dev/null 2>&1
make up >/dev/null 2>&1
docker compose -f deploy/compose/dev.yml exec -T postgres psql -U openride -c "\d stage0_probe" >/dev/null 2>&1 \
  && pass "data survived make down" || fail "data lost across down"
make nuke >/dev/null 2>&1
make up >/dev/null 2>&1
docker compose -f deploy/compose/dev.yml exec -T postgres psql -U openride -c "\d stage0_probe" >/dev/null 2>&1 \
  && fail "table survived nuke (should be gone)" || pass "make nuke destroyed data"
pkill -f "$JAR" 2>/dev/null || true

echo ""
echo "STAGE 0 GATES: ALL PASS"
