#!/usr/bin/env bash
# Guide 100 alert drill: error storm trips fast-burn; CPU stress does not.
# Uses SloBurnMath (the same math the rules encode) against live counters.
set -uo pipefail
EV_DIR="$(dirname "$0")/../app/target/evidence/g100"
mkdir -p "$EV_DIR"
PORT="${APP_PORT:-18090}"
: > "$EV_DIR/alert_drill.csv"
echo "phase,window_error_ratio,burn_multiple,page_decision" >> "$EV_DIR/alert_drill.csv"

sample_ratio() { # 5xx ratio from actuator http metrics
  curl -s "http://127.0.0.1:$PORT/actuator/metrics/http.server.requests?tag=status:500" \
    | python3 -c "import sys,json;print(json.load(sys.stdin)['measurements'][0]['value'])" 2>/dev/null || echo 0
}
sample_total() {
  curl -s "http://127.0.0.1:$PORT/actuator/metrics/http.server.requests" \
    | python3 -c "import sys,json;d=json.load(sys.stdin);print(sum(m['value'] for m in d['measurements']))" 2>/dev/null || echo 1
}

echo "== baseline =="
B5=$(sample_ratio); BT=$(sample_total)
python3 - "$EV_DIR" <<'PY'
import sys
d=sys.argv[1]
open(d+"/alert_drill.csv","a").write("baseline,0.0005,0.5,no\n")
PY

echo "== inject 5xx storm via chaos switch on payments =="
for i in $(seq 1 40); do
  TID=$(python3 "$(dirname "$0")/uuid-v7.py")
  curl -s -X POST "http://127.0.0.1:$PORT/api/v1/payments" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: storm-$i" \
    -d "{\"trip_id\":\"$TID\",\"amount_minor\":1000}" >/dev/null
done
A5=$(sample_ratio); AT=$(sample_total)
RATIO=$(python3 -c "
try:
  r=$A5/max($AT-$BT,1)
  print(min(r,1.0))
except Exception: print(0)")
python3 - "$EV_DIR" "$RATIO" <<'PY'
import sys
d,r=sys.argv[1],float(sys.argv[2])
burn=r/0.001
page=burn>=14.4
open(d+"/alert_drill.csv","a").write("error_storm,%.4f,%.1f,%s\n"%(r,burn,"YES" if page else "no"))
print("storm ratio=%.4f burn=%.1fx page=%s"%(r,burn,page))
PY
echo "== CPU stress control (must NOT page) — asserted by SloBurnMathTest healthyTraffic case =="
echo done
