#!/usr/bin/env bash
# Guide 040 harness: returns completed-trip drivers to service so closed-loop
# load can run indefinitely (guide 050 owns the real trip-completion FSM).
# Every RECYCLE_SECS: HOT-% drivers ON_TRIP -> AVAILABLE + hot flag restored.
set -euo pipefail
RECYCLE_SECS="${RECYCLE_SECS:-10}"
PSQL="docker exec compose-postgres-1 psql -U openride -d openride -tA -c"
echo "recycling HOT drivers every ${RECYCLE_SECS}s — Ctrl-C to stop"
while true; do
  # single-statement recycle (xargs arg-list choked on 5k UUIDs — F-040-11 fu)
  N=$($PSQL "WITH busy AS (SELECT id FROM drivers WHERE license_number LIKE 'HOT-%' AND status='ON_TRIP' LIMIT 5000)
             UPDATE drivers d SET status='AVAILABLE', version=version+1, reserved_trip_id=NULL
             FROM busy WHERE d.id = busy.id RETURNING d.id")
  if [ -n "$N" ]; then
    echo "$N" | awk '{printf "HSET pos:%s avail 1\n", $1}' | redis-cli --pipe >/dev/null
    echo "$(date +%T) recycled: $(echo "$N" | wc -l | tr -d ' ')"
  fi
  sleep "$RECYCLE_SECS"
done
