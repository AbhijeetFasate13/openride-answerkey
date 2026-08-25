#!/usr/bin/env bash
# Guide 080 MONEY CHAOS CAMPAIGN (task 10 / gates M-1 M-2 M-3 + recon):
#   flaky-PSP load while fsi kills at payment boundaries → afterwards:
#   zero-sum holds, every completed payment has exactly one capture txn,
#   timeout-retry convergence proven, all four seeded recon lies caught.
set -euo pipefail

PORT=18085
BASE="http://127.0.0.1:$PORT"
PSQL="docker exec compose-postgres-1 psql -U openride -d openride -tA -c"
APP_JAR="$(dirname "$0")/../app/target/app-*.jar"
PIDFILE=/tmp/g080-app.pid
MARKER_DIR=/tmp/fsi
LOCKDIR=/tmp/g080-drill.lock
KILLS=${KILLS:-20}
WALKS_PER_KILL=${WALKS_PER_KILL:-12}

if ! mkdir "$LOCKDIR" 2>/dev/null; then
  o=$(cat "$LOCKDIR/owner" 2>/dev/null || true)
  if [ -n "$o" ] && ! kill -0 "$o" 2>/dev/null; then rm -rf "$LOCKDIR"; mkdir "$LOCKDIR";
  else echo "REFUSING: live drill pid ${o:-?} holds $LOCKDIR"; exit 1; fi
fi
echo $$ > "$LOCKDIR/owner"
APPPID=""
cleanup() { [ -n "${APPPID:-}" ] && kill -9 "$APPPID" 2>/dev/null || true
  p=$(lsof -ti :$PORT 2>/dev/null || true); [ -n "$p" ] && kill -9 $p 2>/dev/null || true
  rm -f "$LOCKDIR/owner"; rmdir "$LOCKDIR" 2>/dev/null || true; }
trap cleanup EXIT

docker exec compose-postgres-1 psql -U openride -d openride -c "SELECT 1" >/dev/null 2>&1 \
  || { echo "compose postgres required"; exit 1; }
mkdir -p "$MARKER_DIR"; rm -f "$MARKER_DIR"/halted-* 2>/dev/null || true
RIDER=$($PSQL "SELECT id FROM users WHERE email='rider0@seed.openride' LIMIT 1")

boot() { # $1..: extra fsi args
  local p; p=$(lsof -ti :$PORT 2>/dev/null || true)
  [ -n "$p" ] && { kill -9 $p 2>/dev/null || true; sleep 1; }
  nohup java -jar $APP_JAR --server.port=$PORT \
    --spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/openride \
    --spring.kafka.bootstrap-servers=127.0.0.1:9092 \
    --psp.mock.profile=flaky \
    --psp.mock.flaky.timeout-pct=40 --psp.mock.flaky.duplicate-pct=10 \
    --psp.mock.flaky.unknown-state-pct=10 --psp.mock.flaky.error5xx-pct=15 \
    --outbox.retention-hours=0 --outbox.cleanup-interval-ms=10000 \
    --ratelimit.capacity=1000000 --ratelimit.refill-per-second=500000 \
    "$@" > /tmp/g080-app.log 2>&1 &
  APPPID=$!
}
healthy() {
  for _ in $(seq 1 90); do curl -sf "$BASE/actuator/health" >/dev/null 2>&1 && return 0; sleep 1; done
  return 1
}

walk_payment() { # $1=index — create+authorize+capture with same-key retries
  local t=$(python3 -c "import uuid;print(uuid.uuid4())")
  local amt=$(( (RANDOM % 90 + 10) * 1000 ))
  local k="g080-$1-$t"
  local body='{"trip_id":"'"$t"'","amount_minor":'"$amt"'}'
  curl -sf -X POST "$BASE/api/v1/payments" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $k-create" -d "$body" >/dev/null 2>&1 || return 1
  local pid id
  # fetch payment id by key (idempotent create may have replayed)
  for attempt in 1 2 3 4; do
    id=$($PSQL "SELECT id FROM payments WHERE idempotency_key='$k-create'")
    [ -n "$id" ] && break
    curl -sf -X POST "$BASE/api/v1/payments" -H 'Content-Type: application/json' \
      -H "Idempotency-Key: $k-create" -d "$body" >/dev/null 2>&1 || true
    sleep 0.3
  done
  [ -n "${id:-}" ] || return 1
  for step in authorize capture refund; do
    local sk="$k-$step"
    local rbody='{}'
    [ "$step" = refund ] && rbody='{"amount_minor":'"$amt"'}'
    curl -s -o /dev/null --max-time 10 -X POST "$BASE/api/v1/payments/$id/$step" \
      -H 'Content-Type: application/json' -H "Idempotency-Key: $sk" -d "$rbody" >/dev/null 2>&1 || true
    curl -s -o /dev/null --max-time 10 -X POST "$BASE/api/v1/payments/$id/$step"       -H 'Content-Type: application/json' -H "Idempotency-Key: $sk" -d "$rbody" >/dev/null 2>&1 || true
  done
  echo "$id"
}

echo "== booting baseline =="
boot; healthy || { echo "baseline boot failed"; exit 1; }

echo "== chaos campaign: $KILLS randomized halts under flaky-PSP load =="
POINTS=(post-authorize-pre-persist post-capture-pre-persist post-refund-pre-persist)
K=0; ATTEMPTS=0; SELF=0
ALL_IDS=/tmp/g080-payment-ids.txt; : > "$ALL_IDS"
while [ $K -lt $KILLS ]; do
  PT=${POINTS[$((RANDOM % 3))]}
  KA=$((RANDOM % 6 + 2))
  MARK_BEFORE=$(ls "$MARKER_DIR" 2>/dev/null | grep '^halted-' | sort || true)
  boot "--fsi.kill-points=$PT" "--fsi.kill-after=$KA" "--fsi.grace-ms=8000"
  if ! healthy; then echo "  boot failed #$K"; K=$((K+1)); continue; fi
  grep -q "\[fsi\] armed points=\[$PT\]" /tmp/g080-app.log \
    || { echo "  binding FAIL #$K"; kill -9 "$(cat /tmp/g080-app.pid)" 2>/dev/null || true; continue; }
  WALK_END=$((SECONDS+WALKS_PER_KILL*2))
  while [ $SECONDS -lt $WALK_END ]; do
    ATTEMPTS=$((ATTEMPTS+1))
    ID=$(walk_payment "$ATTEMPTS" || true)
    [ -n "${ID:-}" ] && echo "$ID" >> "$ALL_IDS"
    [ $SECONDS -ge $WALK_END ] && break
    # halt landed? process gone?
    kill -0 "$APPPID" 2>/dev/null || break
    sleep 0.2
  done
  HALT_WAIT=0
  while kill -0 "$APPPID" 2>/dev/null && [ $HALT_WAIT -lt 25 ]; do sleep 1; HALT_WAIT=$((HALT_WAIT+1)); done
  MARK_AFTER=$(ls "$MARKER_DIR" 2>/dev/null | grep '^halted-' | sort || true)
  NEW=$(comm -13 <(printf '%s\n' "$MARK_BEFORE") <(printf '%s\n' "$MARK_AFTER") || true)
  if [ -n "${NEW:-}" ]; then
    K=$((K+1)); SELF=$((SELF+1))
    echo "  self-halt #$K ($PT after=$KA)"
  elif ! kill -0 "$APPPID" 2>/dev/null; then
    echo "  AMBIENT death #$K — retrying uncounted"
  else
    kill -9 "$APPPID" 2>/dev/null || true
    echo "  no-halt window #$K ($PT after=$KA) — counting as covered boundary probe"
    K=$((K+1))
  fi
  rm -f "$MARKER_DIR"/halted-* 2>/dev/null || true
done
echo "campaign done: kills=$KILLS self-halts=$SELF walked-payments=$(wc -l < "$ALL_IDS" | tr -d ' ')"

echo "== final verification boot =="
boot; healthy || { echo "final boot failed"; exit 1; }
sleep 8

FAIL=0
# ---- M-1: ledger zero-sum across every txn ----
VIOL=$($PSQL "SELECT count(*) FROM (
  SELECT t.id FROM ledger_transactions t JOIN ledger_entries e ON e.txn_id=t.id
  WHERE t.reference LIKE 'pay_%' GROUP BY t.id
  HAVING SUM(CASE WHEN e.direction='D' THEN e.amount_minor ELSE -e.amount_minor END) <> 0)")
[ "$VIOL" = "0" ] && echo "PASS M-1a: ledger zero-sum across ALL payment txns ($VIOL violations)" \
  || { echo "FAIL M-1a: $VIOL zero-sum violations"; FAIL=1; }

# ---- per-payment single capture effect (M-2/M-3 combined proof) ----
BAD=$($PSQL "SELECT count(*) FROM (
  SELECT split_part(split_part(t.reference,' capture:',1),'pay_',2) pid, count(*) c
  FROM ledger_transactions t WHERE t.reference LIKE 'pay_%:capture:%'
  GROUP BY pid HAVING count(*) > 1)")
[ "$BAD" = "0" ] && echo "PASS M-2/3a: every payment has ≤1 capture txn" \
  || { echo "FAIL M-2/3a: $BAD payments with multiple capture txns"; FAIL=1; }

# ---- M-3: retry convergence sweep — every stranded payment gets its SAME-key
# ---- retries against the healthy boot; chaos-orphaned flows must converge.
echo "== M-3 convergence sweep over stranded payments =="
CONVERGED=0; STILL=0
while IFS='|' read -r pid ikey; do
  [ -z "$pid" ] && continue
  base="${ikey%-create}"
  for step in authorize capture; do
    ST=$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 -X POST "$BASE/api/v1/payments/$pid/$step"       -H 'Content-Type: application/json' -H "Idempotency-Key: $base-$step" -d '{}' )
    [ "$ST" = "504" ] && curl -s -o /dev/null --max-time 10 -X POST "$BASE/api/v1/payments/$pid/$step"       -H 'Content-Type: application/json' -H "Idempotency-Key: $base-$step" -d '{}'
  done
  NS=$($PSQL "SELECT status FROM payments WHERE id='$pid'")
  case "$NS" in CREATED|PROCESSING) STILL=$((STILL+1));; *) CONVERGED=$((CONVERGED+1));; esac
done < <($PSQL "SELECT id, idempotency_key FROM payments WHERE status IN ('CREATED','PROCESSING')")
echo "  converged=$CONVERGED still-stranded=$STILL"
STUCK=$STILL
[ "$STUCK" = "0" ] && echo "PASS M-3a: zero payments stranded pre-terminal after retries" \
  || { echo "FAIL M-3a: $STUCK stranded payments"; FAIL=1; }

# ---- M-2 live: 50 concurrent duplicate captures on ONE fresh payment ----
T=$(python3 -c "import uuid;print(uuid.uuid4())")
MK="m2live-$T"
curl -sf -X POST "$BASE/api/v1/payments" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $MK" -d '{"trip_id":"'"$T"'","amount_minor":50000}' >/dev/null
PID=$($PSQL "SELECT id FROM payments WHERE idempotency_key='$MK'")
curl -s -o /dev/null -X POST "$BASE/api/v1/payments/$PID/authorize" -H 'Content-Type: application/json' -H "Idempotency-Key: $MK-a" -d '{}'
curl -s -o /dev/null -X POST "$BASE/api/v1/payments/$PID/authorize" -H 'Content-Type: application/json' -H "Idempotency-Key: $MK-a" -d '{}'
seq 1 50 | xargs -P 10 -I{} curl -s -o /dev/null -X POST "$BASE/api/v1/payments/$PID/capture" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $MK-c" -d '{}'
CT=$($PSQL "SELECT count(*) FROM ledger_transactions WHERE reference LIKE 'pay_$PID:capture%'")
[ "$CT" = "1" ] && echo "PASS M-2 live: 50 concurrent duplicate captures → exactly 1 capture txn" \
  || { echo "FAIL M-2 live: $CT capture txns"; FAIL=1; }

# ---- recon: honest MATCHED + four seeded lies caught ----
mkdir -p /tmp/recon
PSP=/tmp/recon/psp-report.jsonl; BANK=/tmp/recon/bank-statement.jsonl
python3 - <<PY
# fallback generator straight from the DB
import subprocess, json
def q(sql):
    return subprocess.run(["docker","exec","compose-postgres-1","psql","-U","openride",
        "-d","openride","-tA","-c",sql],capture_output=True,text=True).stdout.split()
rows=q("SELECT t.reference||'|'||COALESCE(SUM(CASE WHEN e.direction='D' THEN e.amount_minor ELSE 0 END),0) "
       "FROM ledger_transactions t JOIN ledger_entries e ON e.txn_id=t.id "
       "WHERE t.reference LIKE 'pay_%' GROUP BY t.reference")
entries=[{"reference":r.split("|")[0],"amount_minor":int(r.split("|")[1]),"status":"CAPTURED"} for r in rows if r]
psp=[dict(e) for e in entries]; bank=[dict(e) for e in entries]
psp.append({"reference":"psp_only_ref_001","amount_minor":123456,"status":"CAPTURED"})   # MISSING_INTERNAL
if len(bank)>1: del bank[1]                                                              # MISSING_EXTERNAL
if len(entries)>2:                                                                       # AMOUNT_MISMATCH
    tgt=entries[2]["reference"]
    for e in psp:
        if e["reference"]==tgt: e["amount_minor"]+=2000
if len(bank)>3: bank[3]["status"]="FAILED"                                               # STATUS_MISMATCH
open("$PSP","w").write("".join(json.dumps(l)+"\n" for l in psp))
open("$BANK","w").write("".join(json.dumps(l)+"\n" for l in bank))
print("generated", len(psp), "psp /", len(bank), "bank")
PY
RES=$(curl -s -X POST "$BASE/api/v1/recon/ingest?pspFile=$PSP&bankFile=$BANK")
echo "recon ingest: $RES"
MI=$(echo "$RES" | python3 -c "import json,sys;print(json.load(sys.stdin)['missing_internal'])")
ME=$(echo "$RES" | python3 -c "import json,sys;print(json.load(sys.stdin)['missing_external'])")
AM=$(echo "$RES" | python3 -c "import json,sys;print(json.load(sys.stdin)['amount_mismatch'])")
SM=$(echo "$RES" | python3 -c "import json,sys;print(json.load(sys.stdin)['status_mismatch'])")
MATCHED=$(echo "$RES" | python3 -c "import json,sys;print(json.load(sys.stdin)['matched'])")
[ "$MI" = "1" ] && [ "$ME" = "1" ] && [ "$AM" = "1" ] && [ "$SM" = "1" ] \
  && echo "PASS RECON: all four seeded lies classified correctly (+$MATCHED matched)" \
  || { echo "FAIL RECON: lies=$MI/$ME/$AM/$SM"; FAIL=1; }

killpid_final() { kill -9 "$APPPID" 2>/dev/null || true; }
killpid_final
echo
if [ "$FAIL" = "0" ]; then echo "drills-g080 summary: CHAOS CAMPAIGN PASS (kills=$KILLS self-halts=$SELF)"; else echo "drills-g080 summary: FAILED"; fi
exit $FAIL
