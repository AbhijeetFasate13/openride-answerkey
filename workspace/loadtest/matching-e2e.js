import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend } from 'k6/metrics';

// Guide 040 gate: matching e2e p99 <= 2s @ 500 concurrent trip requests,
// INCLUDING simulated driver accept latency (contract §3).
const e2e = new Trend('matching_e2e_ms');

export const options = {
  scenarios: {
    match: { executor: 'constant-vus', vus: 500, duration: '60s' },
  },
  thresholds: {
    matching_e2e_ms: ['p(99)<2000'],
    checks: ['rate>0.99'],
  },
};

const riders = open('/tmp/g040-riders.txt').split('\n').filter(Boolean);
const BASE = __ENV.BASE || 'http://localhost:8080';

export default function () {
  const rider = riders[__VU % riders.length];
  const createStart = Date.now();
  const res = http.post(`${BASE}/api/v1/trips`, JSON.stringify({
    rider_id: rider,
    pickup: { lat: 12.9716 + Math.random() * 0.01, lng: 77.5946 + Math.random() * 0.01 },
    dropoff: { lat: 12.98, lng: 77.60 },
    vehicle_type: 'CAR',
  }), { headers: { 'Content-Type': 'application/json' } });

  const ok = check(res, { 'created 202': (r) => r.status === 202 });
  if (!ok) return;

  const tripId = res.json('trip_id');
  const driver = res.json('offered_driver_id');
  check(driver, { 'offer present': (d) => !!d });

  // simulated driver think time
  sleep(0.2);

  const acc = http.post(`${BASE}/api/v1/drivers/${driver}/offer-response`, JSON.stringify({
    trip_id: tripId,
    accept: true,
  }), { headers: { 'Content-Type': 'application/json' } });
  check(acc, { 'accepted 202': (r) => r.status === 202 });

  e2e.add(Date.now() - createStart);
}
