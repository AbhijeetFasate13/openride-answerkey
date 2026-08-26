// Guide 110 — realistic marketplace mix (contract §3), open-loop arrivals.
// Shares: 60% location frames (WS simulated as HTTP ingest to same handler
// path for the HTTP ladder; WS rig from guide 030 covers the socket path),
// 22% reads, 10% trip journeys, 5% payments, 3% cancellations.
//
// Usage:
//   k6 run -e BASE_URL=http://127.0.0.1:8080 -e RATE=1000 \
//          -e STAGE_DURATION_MS=90000 loadtest/mix.js
import http from 'k6/http';
import { uuid } from './uuidv4.js';
import { check } from 'k6';
import { Rate } from 'k6/metrics';

const errByKind = {
  location: new Rate('err_location'),
  read: new Rate('err_read'),
  trip: new Rate('err_trip'),
  payment: new Rate('err_payment'),
  cancel: new Rate('err_cancel_illegal'),
};
function note(tag, r, allowed4xx = false) {
  // illegal-transition cancels EXPECT 4xx; everything else fails on 5xx/network
  const bad = allowed4xx ? (r.status >= 500 || r.status === 0)
                         : (r.status >= 400 || r.status === 0);
  if (errByKind[tag]) errByKind[tag].add(bad);
  return bad;
}

const BASE = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const RATE = parseInt(__ENV.RATE || '1000', 10);
const DUR = __ENV.STAGE_DURATION_MS || '90000';
const PREALLOC = parseInt(__ENV.PREALLOC_VUS || '200', 10);
const MAXVUS = parseInt(__ENV.MAX_VUS || '2000', 10);
const RIDERS = open('./riders.txt').trim().split('\n');
const DRIVERS = open('./drivers.txt').trim().split('\n');

export const options = {
  discardResponseBodies: false,
  scenarios: {
    arrivals: {
      executor: 'constant-arrival-rate',
      rate: RATE, timeUnit: '1s',
      duration: DUR,
      preAllocatedVUs: PREALLOC, maxVUs: MAXVUS,
    },
  },
  thresholds: {
    // SLO targets from guide 100 (provisional ADR-034)
    'http_req_duration{kind:read}': ['p(99)<300'],
    // illegal-transition cancels are EXPECTED 4xx (contract §3) — excluded
    'err_location': ['rate<0.001'],
    'err_read': ['rate<0.001'],
    'err_trip': ['rate<0.001'],
    'err_payment': ['rate<0.001'],
  },
};

function rid() { return 'k6-' + __VU + '-' + __ITER; }

export default function () {
  const roll = Math.random() * 100;
  if (roll < 60) {
    // location frame (60%): POST driver position
    const drv = DRIVERS[Math.floor(Math.random() * DRIVERS.length)];
    const r = http.post(BASE + '/api/v1/loadtest/frame',
        JSON.stringify({ driver_id: drv, online: __ITER % 20 === 0,
          lat: 12.94 + Math.random() / 100,
          lng: 77.58 + Math.random() / 100, ts: Date.now() }),
        { headers: { 'Content-Type': 'application/json' },
          tags: { kind: 'location' } });
    note('location', r);
  } else if (roll < 82) {
    // profile/nearby read (22%)
    const r = http.get(BASE + '/api/v1/drivers/nearby?lat=12.96&lng=77.6&radius_m=3000',
        { tags: { kind: 'read', name: 'nearby' } });
    note('read', r);
  } else if (roll < 92) {
    // trip journey (10%): requested → assign → complete (best effort)
    const t = rid();
    const rid_uuid = RIDERS[Math.floor(Math.random() * RIDERS.length)];
    let trip = null;
    const create = http.post(BASE + '/api/v1/trips',
        JSON.stringify({ rider_id: rid_uuid,
          pickup: { lat: 12.95, lng: 77.59 },
          dropoff: { lat: 12.98, lng: 77.62 },
          vehicle_type: 'CAR' }),
        { headers: { 'Content-Type': 'application/json' },
          tags: { kind: 'trip', name: 'request' } });
    let bad = note('trip', create);
    let offered = null;
    try { offered = create.json('offered_driver_id'); } catch (e) {}
    try { trip = create.json('trip_id'); } catch (e) { /* empty body ok */ }
    if (trip && offered) {
      // contracted funnel: accept → arriving → at_pickup → start → complete
      http.post(BASE + '/api/v1/drivers/' + offered + '/offer-response',
          JSON.stringify({ trip_id: trip, accept: true }),
          { headers: { 'Content-Type': 'application/json' },
            tags: { kind: 'trip', name: 'accept' } });
      const steps = ['arriving', 'at-pickup', 'start', 'complete'];
      for (let si = 0; si < steps.length; si++) {
        const c = http.post(BASE + '/api/v1/trips/' + trip + '/' + steps[si], null,
            { headers: { 'Idempotency-Key': steps[si] + '-' + trip },
              tags: { kind: 'trip', name: steps[si] } });
        if (c.status >= 400) { bad = note('trip', c); break; }
      }
    }
    errByKind.trip.add(bad);
  } else if (roll < 97) {
    // payment authorize/capture (5%): own mini-journey so trip_id is real
    let tid2 = null;
    const mkTrip = http.post(BASE + '/api/v1/trips',
        JSON.stringify({ rider_id: RIDERS[Math.floor(Math.random()*RIDERS.length)],
          pickup: { lat: 12.95, lng: 77.59 },
          dropoff: { lat: 12.98, lng: 77.62 }, vehicle_type: 'CAR' }),
        { headers: { 'Content-Type': 'application/json' },
          tags: { kind: 'payment', name: 'journey-trip' } });
    try { tid2 = mkTrip.json('trip_id'); } catch (e) {
      console.log('P-TRIPFAIL status=' + mkTrip.status + ' body=' + String(mkTrip.body).slice(0,120));
    }
    if (!tid2) { errByKind.payment.add(true); return; }
    const k1 = 'pa-' + rid(), k2 = 'pc-' + rid();
    http.post(BASE + '/api/v1/payments',
        JSON.stringify({ trip_id: tid2, amount_minor: 25000 }),
        { headers: { 'Content-Type': 'application/json', 'Idempotency-Key': k1 },
          tags: { kind: 'payment', name: 'create' } });
    const auth = http.post(BASE + '/api/v1/payments/' + pid + '/authorize', '{}',
        { headers: { 'Content-Type': 'application/json', 'Idempotency-Key': k1 },
          tags: { kind: 'payment', name: 'authorize' } });
    let pid = null;
    try { pid = auth.json().payment_id; } catch (e) {}
    note('payment', auth);
    if (!pid) console.log('P-AUTH nopid status=' + auth.status);
    if (pid) {
      const cap = http.post(BASE + '/api/v1/payments/' + pid + '/capture', '{}',
        { headers: { 'Content-Type': 'application/json', 'Idempotency-Key': k2 },
          tags: { kind: 'payment', name: 'capture' } });
      note('payment', cap);
    }
  } else {
    // cancellation incl. illegal-transition attempt (3%)
    const r = http.post(BASE + '/api/v1/trips/nonexistent-id/cancel', '{}',
        { headers: { 'Content-Type': 'application/json' },
          tags: { kind: 'cancel', name: 'illegal-transition' } });
    note('cancel', r, true);   // expects 4xx; fails only on 5xx
  }
}
