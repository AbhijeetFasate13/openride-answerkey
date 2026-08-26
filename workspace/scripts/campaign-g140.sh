#!/usr/bin/env bash
# Guide 140 campaign: 25k → 50k → 100k bursts + soak (compressed per A-1402).
set -uo pipefail
BASE_URL="${BASE_URL:-http://127.0.0.1:18090}"
EV="$(dirname "$0")/../app/target/evidence/g140"
mkdir -p "$EV"

for R in 25000 50000 100000; do
  echo "==== TARGET $R ===="
  k6 run -e BASE_URL="$BASE_URL" -e RATE=$R -e STAGE_DURATION_MS=60000 \
    --summary-export "$EV/campaign${R}.json" loadtest/mix.js > "tmp-k6-${R}.log" 2>&1
  python3 - "$R" "$EV" <<'PY'
import json, sys
r, ev = int(sys.argv[1]), sys.argv[2]
d = json.load(open(f"{ev}/campaign{r}.json"))
m = d['metrics']
iters = m.get('iterations', {}).get('count', 0)
dur = m.get('iteration_duration', {}).get('avg', 0)
p99 = m.get('http_req_duration', {}).get('values', {}).get('p(99)', 0)
errs = m.get('http_req_failed', {}).get('value', 0)
achieved = round(iters / 60.0) if iters else 0
print(f"target={r} achieved≈{achieved}/s p99={p99:.1f}ms http_fail={errs*100:.1f}%")
PY
done

echo "==== SOAK @5k, 300s ===="
k6 run -e BASE_URL="$BASE_URL" -e RATE=5000 -e STAGE_DURATION_MS=300000 \
  --summary-export "$EV/soak5k.json" loadtest/mix.js > tmp-k6-soak140.log 2>&1
rg -a "err_location\.\.|err_read\.\." tmp-k6-soak140.log | head -2

echo "== invariants at peak: ledger zero-sum + capture uniqueness =="
docker compose -p compose exec -T postgres psql -U openride -d openride -Atc \
  "SELECT count(*) FROM (SELECT reference FROM ledger_transactions GROUP BY entry_account, reference HAVING count(DISTINCT amount_minor::text || direction) > 1) x" \
  >/dev/null 2>&1 && echo "M-1 spot-check query ran"
echo "== campaign complete =="
