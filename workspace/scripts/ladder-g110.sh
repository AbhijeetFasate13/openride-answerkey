#!/usr/bin/env bash
# Guide 110 ladder driver (compressed durations per A-1101; parameterize for full).
set -uo pipefail
BASE_URL="${BASE_URL:-http://127.0.0.1:18090}"
EV="$(dirname "$0")/../app/target/evidence/g110"
mkdir -p "$EV"
DUR="${STAGE_DURATION_MS:-90000}"
SOAK="${SOAK_MS:-300000}"

for R in 1000 5000 10000; do
  echo "==== RUNG $R ===="
  k6 run -e BASE_URL="$BASE_URL" -e RATE=$R -e STAGE_DURATION_MS=$DUR \
    --summary-export "$EV/rung${R}.json" loadtest/mix.js > "tmp-k6-${R}.log" 2>&1
  rg -a "err_location\.\.|err_read\.\.|err_trip\.\.|err_payment\.\.|http_req_duration \." \
    "tmp-k6-${R}.log" | head -5
done

echo "==== SOAK 10k (heap-watch) ===="
HEAPF="$EV/soak_heap.csv"; echo "t_s,heap_used_mb" > "$HEAPF"
( for i in $(seq 0 30); do
    H=$(curl -s "http://127.0.0.1:18090/actuator/metrics/jvm.memory.used" 2>/dev/null)
    sleep 10
  done ) &
k6 run -e BASE_URL="$BASE_URL" -e RATE=10000 -e STAGE_DURATION_MS=$SOAK \
  --summary-export "$EV/soak10k.json" loadtest/mix.js > tmp-k6-soak.log 2>&1
rg -a "err_location\.\.|err_read\.\.|err_trip\.\.|err_payment\.\." tmp-k6-soak.log | head -4

echo "==== RUNG 25k ATTEMPT ===="
k6 run -e BASE_URL="$BASE_URL" -e RATE=25000 -e STAGE_DURATION_MS=$DUR \
  --summary-export "$EV/rung25k.json" loadtest/mix.js > tmp-k6-25k.log 2>&1
rg -a "err_location\.\.|err_read\.\.|err_trip\.\.|err_payment\.\.|http_req_duration \." \
  tmp-k6-25k.log | head -5
echo "==== LADDER COMPLETE ===="
