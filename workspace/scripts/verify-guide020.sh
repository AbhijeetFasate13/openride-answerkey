#!/usr/bin/env bash
# Guide 020 runtime gates: two replicas share ONE rate-limit budget in Redis.
set -euo pipefail
cd "$(dirname "$0")/.."
pass() { echo "✓ $1"; }; fail() { echo "✗ $1"; exit 1; }

JAR=app/target/app-0.0.1-SNAPSHOT.jar
[ -f "$JAR" ] || { echo "package first"; exit 1; }
make up >/dev/null 2>&1

pkill -f "$JAR" 2>/dev/null || true; sleep 2
nohup java -jar "$JAR" --server.port=8080 > /tmp/g020-a.log 2>&1 &
A=$!
nohup java -jar "$JAR" --server.port=8081 > /tmp/g020-b.log 2>&1 &
B=$!
for P in 8080 8081; do for i in $(seq 1 40); do curl -sf -m 2 localhost:$P/readyz >/dev/null && break; sleep 1; [ $i = 40 ] && fail "boot $P"; done; done
pass "two replicas up (:8080 :8081)"

KEY="drill-$(date +%s)"
python3 - "$KEY" << 'PY'
import sys, urllib.request, uuid
from concurrent.futures import ThreadPoolExecutor

key = sys.argv[1]
urls = []
for i in range(160):
    port = 8080 if i % 2 == 0 else 8081
    urls.append(f"http://localhost:{port}/api/v1/users/{uuid.uuid4()}")

def hit(url):
    req = urllib.request.Request(url, headers={"X-Api-Key": key})
    try:
        with urllib.request.urlopen(req, timeout=8) as r:
            return port_of(url), r.status
    except urllib.error.HTTPError as e:
        return port_of(url), e.code
    except Exception:
        return port_of(url), 000

def port_of(u): return 8080 if ":8080/" in u else 8081

allowed = rejected = 0
r429 = {8080: 0, 8081: 0}
with ThreadPoolExecutor(max_workers=32) as ex:
    for port, code in ex.map(hit, urls):
        if code == 429:
            rejected += 1
            r429[port] += 1
        else:
            allowed += 1

print(f"combined budget: allowed={allowed} rejected={rejected}")
print(f"429s per replica: 8080={r429[8080]} 8081={r429[8081]}")
assert allowed <= 95, f"budget doubled: {allowed} allowed"
assert rejected > 0, "bucket never exhausted"
assert r429[8080] > 0 and r429[8081] > 0, "state not shared across replicas"
print("PASS shared-budget")
PY
pass "shared capacity respected across replicas (see counts above)"
kill -TERM $A $B 2>/dev/null; sleep 2; pkill -9 -f "$JAR" 2>/dev/null || true
echo ""
echo "GUIDE 020 RUNTIME GATES: ALL PASS"
