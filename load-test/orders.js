import { check, sleep } from 'k6';
import http from 'k6/http';
import { Trend } from 'k6/metrics';

/**
 * Whole orders, at a rate that goes up in steps. New orders do not wait for the old ones, as with real customers. If k6
 * itself cannot keep up, it leaves some out: see "dropped_iterations" at the end.
 * The simulated drivers do their own part. At the end it asks Prometheus which part got slow.
 */
const RATES = (__ENV.RATES || '1,2,4,8,16').split(',').map(Number); // new orders per second
const STEP = Number(__ENV.STEP || 60); // seconds per rate
const GATEWAY = __ENV.GATEWAY || 'http://gateway:8080';
const KEYCLOAK = __ENV.KEYCLOAK || 'http://keycloak:8080';
const PROMETHEUS = __ENV.PROMETHEUS || 'http://prometheus:9090';

const RESTAURANT = '11111111-1111-1111-1111-111111111111';
const PHO = '11111111-0000-0000-0000-000000000001';

const held = new Trend('until_money_held', true);
const confirmed = new Trend('until_confirmed', true); // from the restaurant's yes, so with finding a driver and charging
const name = (rate) => `orders_${String(rate).replace('.', '_')}_per_second`;

const perRate = {};
for (const rate of RATES) {
  // A limit that always holds is how k6 is told to show the numbers of each rate.
  for (const metric of ['until_money_held', 'until_confirmed', 'http_req_duration']) perRate[`${metric}{scenario:${name(rate)}}`] = ['max>=0'];
}

export const options = {
  scenarios: Object.fromEntries(RATES.map((rate, i) => [name(rate), {
    executor: 'constant-arrival-rate', rate: Math.round(rate * 10), timeUnit: '10s', duration: `${STEP}s`, startTime: `${i * STEP}s`,
    preAllocatedVUs: Math.ceil(rate * 10), maxVUs: Math.ceil(rate * 60), gracefulStop: '60s',
  }])),
  thresholds: { ...perRate, checks: ['rate>0.99'] },
  summaryTrendStats: ['med', 'p(95)', 'max'],
};

/** Logs in once. A login checks a password, which is slow on purpose; hundreds of them would be a test of Keycloak. */
export function setup() {
  const token = (user) => http.post(`${KEYCLOAK}/realms/drop/protocol/openid-connect/token`,
    { grant_type: 'password', client_id: 'drop-tests', username: user, password: 'password' }).json('access_token');
  if (RATES.length * STEP > 13 * 60) throw new Error('A login lasts 15 minutes. Use fewer or shorter steps.');
  return { start: Date.now(), customer: token('customer1'), owner: token('owner1') };
}

function call(token, method, path, what, body, expected = http.expectedStatuses({ min: 200, max: 299 })) {
  return http.request(method, `${GATEWAY}/api${path}`, body && JSON.stringify(body), {
    headers: { 'Content-Type': 'application/json', ...(token && { Authorization: `Bearer ${token}` }) },
    tags: { name: what }, timeout: '20s', responseCallback: expected,
  });
}

/** Asks every second, like the page does, for up to a minute. */
function waitFor(customer, id, status) {
  for (let i = 0; i < 60; i++) {
    const reply = call(customer, 'GET', `/orders/${id}`, 'follow order');
    const now = reply.status === 200 && reply.json('status');
    if (now === status) return true;
    if (now === 'CANCELLED') return false;
    sleep(1);
  }
  return false;
}

export default function ({ customer, owner }) {
  call(null, 'GET', '/restaurants', 'restaurants');
  call(null, 'GET', '/search?q=pho', 'search');
  call(null, 'GET', `/restaurants/${RESTAURANT}/menu`, 'menu');

  const placed = call(customer, 'POST', '/orders', 'place order',
    { restaurantId: RESTAURANT, deliveryAddress: 'Load test', items: [{ menuItemId: PHO, quantity: 1 }] });
  if (!check(placed, { 'order placed': (r) => r.status === 201 })) return;
  const id = placed.json('id');
  let start = Date.now();
  check(call(customer, 'POST', `/orders/${id}/payment`, 'pay', { paymentMethod: 'pm_card_visa' }), { paid: (r) => r.status === 202 });
  if (!check(waitFor(customer, id, 'WAITING_RESTAURANT'), { 'money held within a minute': Boolean })) return;
  held.add(Date.now() - start);

  // The status can be ahead of the kitchen, because the ticket comes with a message of its own.
  const orNotYet = http.expectedStatuses(204, 404, 409);
  let accepted;
  for (let i = 0; i < 60 && accepted !== 204; i++) {
    accepted = call(owner, 'POST', `/restaurants/${RESTAURANT}/tickets/${id}/accept`, 'accept', null, orNotYet).status;
    if (accepted !== 204) sleep(1);
  }
  start = Date.now();
  if (check(waitFor(customer, id, 'CONFIRMED'), { 'confirmed within a minute': Boolean })) confirmed.add(Date.now() - start);
  // Also when it was too slow: a driver may have it by now, and would wait at the restaurant for the rest of the test.
  for (let i = 0; i < 60 && call(owner, 'POST', `/restaurants/${RESTAURANT}/tickets/${id}/ready`, 'ready', null, orNotYet).status !== 204; i++) sleep(1);
}

const p95 = (metric) => `histogram_quantile(0.95, sum by (job, le) (rate(${metric}_milliseconds_bucket[WINDOW])))`;
const QUESTIONS = [
  ['Requests, 95% faster than (ms)', p95('http_server_requests')],
  ['Messages waiting to be sent, most', 'max by (job) (max_over_time(outbox_waiting[WINDOW]))'],
  ['Outbox delay, 95% less than (ms)', p95('outbox_delay')],
  ['Handling a message, 95% faster than (ms)', p95('spring_kafka_listener')],
  ['Messages waiting to be read, most', 'max by (job) (max_over_time(kafka_consumer_fetch_manager_records_lag_max[WINDOW]))'],
  ['Waiting for a database connection, most', 'max by (job) (max_over_time(hikaricp_connections_pending[WINDOW]))'],
  ['CPU, % of the whole machine', '100 * sum by (job) (avg_over_time(process_cpu_usage[WINDOW]))'],
];

export function teardown({ start }) {
  sleep(15); // the services send their numbers every 10 seconds
  const window = `${Math.max(20, STEP - 10)}s`;
  for (const [title, query] of QUESTIONS) {
    const rows = {};
    RATES.forEach((_, i) => {
      const time = start / 1000 + (i + 1) * STEP;
      const reply = http.get(`${PROMETHEUS}/api/v1/query?time=${time}&query=${encodeURIComponent(query.replaceAll('WINDOW', window))}`, { responseType: 'text' });
      if (reply.status !== 200) return;
      for (const { metric, value } of reply.json('data.result')) (rows[metric.job] ??= [])[i] = Number(value[1]);
    });
    const line = (first, cells) => first.padEnd(24) + cells.map((c) => String(c).padStart(9)).join('');
    console.log([`\n${title}`, line('orders per second', RATES), ...Object.entries(rows).sort()
      .map(([service, numbers]) => line(service, RATES.map((_, i) => Number.isFinite(numbers[i]) ? Math.round(numbers[i]) : '-')))].join('\n'));
  }
}
