#!/usr/bin/env bash
# Keeps guide-040 synthetic hot state alive during load runs: refreshes ts,
# TTL and geo membership every REFRESH_SECS (default 15) until killed.
set -euo pipefail
REFRESH_SECS="${REFRESH_SECS:-15}"
[ -f /tmp/g040-hot.txt ] || { echo "run scripts/seed-hot.sh first"; exit 1; }
echo "refreshing $(wc -l < /tmp/g040-hot.txt | tr -d ' ') hot drivers every ${REFRESH_SECS}s — Ctrl-C to stop"
while true; do
  NOW="$(date +%s)000"
  while read -r ID LAT LNG; do
    # recreate availability flag ONLY if absent (F-040-13): reservations flip
    # it to 0 and that must stick, but TTL-lapsed rebuilds need it back
    printf 'HSETNX pos:%s avail 1\n' "$ID"
    printf 'HSET pos:%s ts %s lat %s lng %s type CAR\n' "$ID" "$NOW" "$LAT" "$LNG"
    printf 'PEXPIRE pos:%s 60000\n' "$ID"
    printf 'GEOADD drivers:geo %s %s %s\n' "$LNG" "$LAT" "$ID"
  done < /tmp/g040-hot.txt | redis-cli --pipe >/dev/null
  sleep "$REFRESH_SECS"
done
