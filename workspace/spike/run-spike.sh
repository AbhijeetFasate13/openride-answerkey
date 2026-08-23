#!/usr/bin/env bash
# Concurrency-model spike runner: boots one echo-server variant, drives N
# connections, samples RSS/threads mid-hold, prints latency summary.
set -euo pipefail
cd "$(dirname "$0")"
VARIANT=$1          # vt | netty
PORT=$2
CONNS=${3:-1000}
SECS=${4:-10}

CP="target/classes:$(cat target/cp.txt)"
if [ "$VARIANT" = vt ]; then MAIN=spike.VtEchoServer; else MAIN=spike.NettyEchoServer; fi

java -cp "$CP" "$MAIN" "$PORT" > "/tmp/spike-$VARIANT.log" 2>&1 &
SRV=$!
CL=""
trap 'kill -9 $SRV $CL 2>/dev/null || true' EXIT
for i in $(seq 1 30); do grep -q listening "/tmp/spike-$VARIANT.log" && break; sleep 1; done

BASE_RSS=$(ps -o rss= -p $SRV | tr -d ' ')
[ -n "$BASE_RSS" ] || { echo "SERVER DIED:"; cat "/tmp/spike-$VARIANT.log"; exit 1; }
echo "variant=$VARIANT conns=$CONNS baseline_rss_kB=$BASE_RSS"

java -cp "$CP" spike.EchoClient localhost "$PORT" "$CONNS" "$SECS" > "/tmp/spike-$VARIANT-client.log" 2>&1 &
CL=$!
sleep $(( SECS / 2 + 3 ))
MID_RSS=$(ps -o rss= -p $SRV | tr -d ' ')
THREADS=$(jcmd $SRV Thread.print 2>/dev/null | grep -c '^"' || echo '?')
HEAP=$(jcmd $SRV GC.heap_info 2>/dev/null | awk '/used/ {print $8}')
wait $CL

DELTA=$(( MID_RSS - BASE_RSS ))
PER_CONN=$(( DELTA / CONNS ))
echo "mid_rss_kB=$MID_RSS delta_kB=$DELTA approx_bytes_per_conn=$PER_CONN"
echo "jvm_threads=$THREADS heap_used=${HEAP:-n/a}"
grep echoes "/tmp/spike-$VARIANT-client.log" || cat "/tmp/spike-$VARIANT-client.log"
