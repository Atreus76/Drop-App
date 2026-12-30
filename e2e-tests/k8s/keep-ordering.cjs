// Places orders without a break while someone changes the cluster, and counts every request that fails.
//   node keep-ordering.cjs <seconds> [orders per second]     needs the simulated drivers
// Afterwards every order must be delivered and charged once, with one mail of each kind.
const HOME = process.env.GATEWAY_URL ?? 'http://localhost:8080';
const KEYCLOAK = process.env.KEYCLOAK_URL ?? 'http://localhost:8180';
const MAILS = process.env.MAILPIT_URL ?? 'http://localhost:8025';
const CHECK_MAILS = process.env.MAILS !== 'no';
const MINE = '11111111-1111-1111-1111-111111111111';
const PHO = '11111111-0000-0000-0000-000000000001';
const [seconds, rate] = [Number(process.argv[2] ?? 60), Number(process.argv[3] ?? 1)];
const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
const started = Date.now();
const now = () => `${((Date.now() - started) / 1000).toFixed(1)}s`;

const tokens = {};
async function token(user) {
  if (!tokens[user] || tokens[user].until < Date.now()) {
    tokens[user] = { until: Date.now() + 300_000, value: (async () => {
      for (;;) { // Keycloak is not what this measures
        try {
          const r = await fetch(`${KEYCLOAK}/realms/drop/protocol/openid-connect/token`, { method: 'POST', signal: AbortSignal.timeout(10_000),
            body: new URLSearchParams({ grant_type: 'password', client_id: 'drop-tests', username: user, password: 'password' }) });
          if (r.ok) return (await r.json()).access_token;
        } catch { /* again */ }
        await sleep(1000);
      }
    })() };
  }
  return tokens[user].value;
}

let requests = 0, slowest = 0;
const failures = [];
/** Returns null after a failure, which is counted. */
async function call(user, method, path, body, expected = [200]) {
  const auth = user && await token(user);
  const start = Date.now();
  requests++;
  let problem;
  try {
    const r = await fetch(`${HOME}${path}`, { method, body: body && JSON.stringify(body), signal: AbortSignal.timeout(15_000),
      headers: { 'Content-Type': 'application/json', ...(auth && { Authorization: `Bearer ${auth}` }) } });
    const text = await r.text();
    slowest = Math.max(slowest, Date.now() - start);
    if (expected.includes(r.status)) return { status: r.status, json: text && r.headers.get('content-type')?.includes('json') ? JSON.parse(text) : null };
    problem = r.status;
  } catch (e) { problem = e.cause?.code ?? e.name; }
  failures.push(`${now()} ${method} ${path.replace(/[0-9a-f-]{36}/g, '…')} ${problem}`);
  console.log('FAILED', failures.at(-1));
  return null;
}

const live = { opened: 0, lost: 0, updates: 0, longestGap: 0 };
/** The map of one order. It connects again by itself, like the page does. */
async function follow(id, until) {
  let last = null;
  while (!until()) {
    const socket = new WebSocket(`${HOME.replace('http', 'ws')}/api/tracking/orders/${id}/live`);
    const key = await token('customer1');
    socket.onopen = () => socket.send(JSON.stringify({ token: key }));
    let code;
    live.opened++;
    const end = new Promise((done) => { socket.onclose = (e) => { code = e.code; done(); }; socket.onerror = done; });
    socket.onmessage = (m) => {
      if (!String(m.data).includes('lat')) return;
      live.updates++;
      if (last) live.longestGap = Math.max(live.longestGap, Date.now() - last);
      last = Date.now();
    };
    while (!until() && await Promise.race([end.then(() => false), sleep(300).then(() => true)]));
    if (!until() && code !== 1000) { if (code !== 4404) live.lost++; await sleep(1000); }
    if (code === 1000) return;
    socket.close();
  }
}

const orders = [];
async function order(n) {
  const first = await Promise.all([call(null, 'GET', '/api/restaurants'), call(null, 'GET', '/api/search?q=pho'), call(null, 'GET', '/api/ratings'),
    call(null, 'GET', `/api/restaurants/${MINE}/menu`), call(null, 'GET', '/')]);
  if (!first[3]) return;
  // Not repeated: a try without an answer counts as failed, and may leave an order that nobody pays.
  const placed = await call('customer1', 'POST', '/api/orders', { restaurantId: MINE, deliveryAddress: 'Update test', items: [{ menuItemId: PHO, quantity: 1 }] }, [201]);
  if (!placed) return;
  const o = { id: placed.json.id, start: Date.now(), status: 'PLACED' };
  orders.push(o);
  while (!await call('customer1', 'POST', `/api/orders/${o.id}/payment`, { paymentMethod: 'pm_card_visa' }, [202, 409])) await sleep(1000);
  const look = async () => { const r = await call('customer1', 'GET', `/api/orders/${o.id}`); if (r) o.status = r.json.status; };
  const press = async (what) => (await call('owner1', 'POST', `/api/restaurants/${MINE}/tickets/${o.id}/${what}`, null, [204, 404, 409]))?.status === 204;
  let ready = false;
  while (!['DELIVERED', 'CANCELLED'].includes(o.status) && Date.now() - o.start < 240_000) {
    await sleep(1000);
    await look();
    // By the state of the order alone: the reply to a press may be lost although the press counted.
    if (o.status === 'WAITING_RESTAURANT') await press('accept');
    else if (!ready && o.status === 'CONFIRMED') {
      if (n % 4 === 0 && !o.followed) { o.followed = follow(o.id, () => ['DELIVERED', 'CANCELLED'].includes(o.status)); }
      ready = await press('ready');
    }
  }
  o.took = Date.now() - o.start;
  await o.followed;
}

(async () => {
  await Promise.all([token('customer1'), token('owner1')]);
  const all = [];
  for (let n = 0; Date.now() - started < seconds * 1000; n++) { all.push(order(n)); await sleep(1000 / rate); }
  await Promise.all(all);
  const wrong = [];
  for (const o of orders) {
    const payment = await call('admin1', 'GET', `/api/payments/${o.id}`);
    const kinds = payment?.json.simulatedOperations.map((x) => x.kind).join();
    if (o.status !== 'DELIVERED' || kinds !== 'HOLD,CHARGE') wrong.push(`${o.id} ${o.status} ${kinds}`);
  }
  if (CHECK_MAILS) {
    for (const o of orders.filter((x) => x.status === 'DELIVERED')) {
      let kinds;
      for (let i = 0; i < 30 && kinds !== 'confirmed,delivered,on_the_way'; i++) {
        if (i) await sleep(1000);
        const r = await (await fetch(`${MAILS}/api/v1/search?limit=20&query=${encodeURIComponent(`message-id:${o.id}`)}`)).json();
        kinds = r.messages.map((m) => m.MessageID.replace(/^.*\.([a-z_]+)@.*$/, '$1')).sort().join();
      }
      if (kinds !== 'confirmed,delivered,on_the_way') wrong.push(`${o.id} mails: ${kinds}`);
    }
  }
  const drivers = await call('admin1', 'GET', '/api/drivers');
  const busy = drivers.json.filter((d) => d.orderId && orders.some((o) => o.id === d.orderId));
  busy.forEach((d) => wrong.push(`driver ${d.id} still has ${d.orderId}`));
  const took = orders.map((o) => o.took).sort((a, b) => a - b);
  console.log(JSON.stringify({ orders: orders.length, wrong: wrong.length, requests, failed: failures.length, slowestRequestMs: slowest,
    orderSeconds: { typical: took[took.length >> 1] / 1000, longest: took.at(-1) / 1000 }, live }));
  wrong.slice(0, 20).forEach((w) => console.log('WRONG', w));
  process.exit(wrong.length || failures.length ? 1 : 0);
})();
