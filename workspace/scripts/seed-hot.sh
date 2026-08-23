#!/usr/bin/env bash
# Guide 040 (A-406): benchmark-scale hot state WITHOUT touching guide-010's
# contracted seed counts. Creates N synthetic AVAILABLE drivers UNIFORMLY
# scattered in a +-SPREAD_DEG disc around the load pickup (12.9716,77.5946)
# so every jittered pickup sees dense in-radius supply (F-040-11 follow-up).
set -euo pipefail
N="${N:-20000}"
SPREAD_DEG="${SPREAD_DEG:-0.011}"

PSQL="docker exec compose-postgres-1 psql -U openride -d openride -tA -c"

echo "seeding $N synthetic drivers (hot-$N-*)..."
$PSQL "
INSERT INTO users (id, email, phone, name)
SELECT gen_random_uuid(), 'hot-$N-'||i||'@bench.openride',
       '+917' || lpad('$N'::text, 3, '9') || lpad(i::text, 6, '0'), 'Hot Driver '||i
FROM generate_series(1,$N) AS i
ON CONFLICT (email) DO NOTHING;
INSERT INTO drivers (id, license_number, status)
SELECT u.id, 'HOT-'||'$N'||'-'||i, 'AVAILABLE'
FROM generate_series(1,$N) AS i
JOIN users u ON u.email = 'hot-$N-'||i||'@bench.openride'
WHERE NOT EXISTS (SELECT 1 FROM drivers d WHERE d.id = u.id);
" >/dev/null

echo "resetting synthetic driver states + stale hot entries..."
$PSQL "UPDATE drivers SET status='AVAILABLE', reserved_trip_id=NULL
       WHERE id IN (SELECT d.id FROM drivers d JOIN users u ON u.id=d.id WHERE u.email LIKE 'hot-%')" >/dev/null
$PSQL "SELECT d.id FROM drivers d JOIN users u ON u.id=d.id WHERE u.email LIKE 'hot-%'" \
  | awk '{printf "DEL pos:%s\n", $1}' | redis-cli --pipe >/dev/null

echo "writing fresh hot state (uniform disc, +/-${SPREAD_DEG} deg)..."
$PSQL "SELECT d.id FROM drivers d JOIN users u ON u.id=d.id WHERE u.email LIKE 'hot-$N-%'" > /tmp/g040-allids.txt
# canonical file for hot-refresh.sh MUST be "id lat lng" (F-040-13 lesson);
# rating rides along for seeding but is stripped from hot.txt
python3 - "$N" "$SPREAD_DEG" /tmp/g040-allids.txt > /tmp/g040-hot-joined.txt <<'PYEOF'
import sys, math
n, spread = int(sys.argv[1]), float(sys.argv[2])
GOLDEN = 0.618033988749895
for seq, line in enumerate(open(sys.argv[3]), start=1):
    did = line.strip()
    if not did:
        continue
    frac = (seq * GOLDEN) % 1.0        # low-dispersion scatter
    ang = 2 * math.pi * ((seq * 0.7548776662466927) % 1.0)
    r = spread * math.sqrt(frac)
    lat = 12.9716 + r * math.cos(ang)
    lng = 77.5946 + r * math.sin(ang) / 0.976  # cos(lat) adjust
    rating = round(4.0 + (seq % 21) * 0.05, 2)
    print(f"{did} {lat:.6f} {lng:.6f} {rating}")
PYEOF
cut -d' ' -f1-3 /tmp/g040-hot-joined.txt > /tmp/g040-hot.txt
awk '{printf "HSET pos:%s ts %s lat %s lng %s type CAR avail 1 rating %s\n", $1, now, $2, $3, $4; printf "PEXPIRE pos:%s 60000\n", $1; printf "GEOADD drivers:geo %s %s %s\n", $3, $2, $1}' now="$(date +%s)000" /tmp/g040-hot-joined.txt | redis-cli --pipe | tail -1

echo "done. $(wc -l < /tmp/g040-hot.txt | tr -d ' ') drivers @ $(date +%s)000"
