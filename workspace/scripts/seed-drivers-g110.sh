#!/usr/bin/env bash
# Seed ONLINE drivers near the ladder pickup zone (guide 110).
set -euo pipefail
cd "$(dirname "$0")/.."
PORT="${APP_PORT:-18090}"
N="${1:-300}"
docker compose -p compose exec -T postgres psql -U openride -d openride -Atc \
  "SELECT id FROM drivers WHERE status='OFFLINE' LIMIT $N" | tr -d '\r' > /tmp/g110-drivers.txt
i=0
while read -r D; do
  [ -z "$D" ] && continue
  C=$(python3 -c "import random;print(f'{12.95+random.uniform(-0.008,0.008):.5f} {77.59+random.uniform(-0.008,0.008):.5f}')")
  L=${C% *}; G=${C#* }
  curl -s -o /dev/null -X POST "http://127.0.0.1:$PORT/api/v1/loadtest/frame" \
    -H 'Content-Type: application/json' \
    -d "{\"driver_id\":\"$D\",\"online\":true,\"lat\":$L,\"lng\":$G}"
  i=$((i+1))
done < /tmp/g110-drivers.txt
echo "seeded $i online drivers"
rm -f /tmp/g110-drivers.txt
