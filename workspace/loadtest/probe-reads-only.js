import http from 'k6/http';
export const options = {
  scenarios: { reads: { executor: 'constant-arrival-rate', rate: 400, timeUnit: '1s',
    duration: '45s', preAllocatedVUs: 40, maxVUs: 120 } },
};
export default function () {
  http.get('http://localhost:8080/api/v1/trip-requests?limit=20');
}
