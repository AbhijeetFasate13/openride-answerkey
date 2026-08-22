import http from 'k6/http';
import { check } from 'k6';

const RIDER = '8ef006e7-4740-4d51-9953-53568e1be707';

export const options = {
  scenarios: {
    reads: {
      executor: 'constant-arrival-rate',
      rate: 400, timeUnit: '1s',
      duration: '60s',
      preAllocatedVUs: 40, maxVUs: 120,
      exec: 'readPath',
    },
    writes: {
      executor: 'constant-arrival-rate',
      rate: 100, timeUnit: '1s',
      duration: '60s',
      startTime: '2s',
      preAllocatedVUs: 20, maxVUs: 80,
      exec: 'writePath',
    },
  },
  thresholds: {
    'http_req_duration{scenario:reads}': ['p(99)<50'],
    'http_req_duration{scenario:writes}': ['p(99)<120'],
  },
};

export function readPath() {
  const res = http.get('http://localhost:8080/api/v1/trip-requests?limit=20');
  check(res, { 'reads 200': (r) => r.status === 200 });
}

let seq = 0;
export function writePath() {
  const body = JSON.stringify({
    riderId: RIDER,
    pickup: { lat: 12.9 + (seq++ % 100) * 0.001, lng: 77.59 },
    dropoff: { lat: 12.4, lng: 77.1 },
  });
  const res = http.post('http://localhost:8080/api/v1/trip-requests', body,
    { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'writes 201': (r) => r.status === 201 });
}
