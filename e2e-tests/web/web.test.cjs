// The web pages, used the way a person uses them. Needs the running Compose stack.
const { after, before, beforeEach, afterEach, test } = require('node:test');
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const HOME = process.env.GATEWAY_URL ?? 'http://localhost:8080';
const KEYCLOAK = process.env.KEYCLOAK_URL ?? 'http://localhost:8180';
const SHOTS = process.env.SHOTS; // a folder for screenshots, if wanted
const MINE = '11111111-1111-1111-1111-111111111111';
const THEIRS = '22222222-2222-2222-2222-222222222222';

let browser, context, page, errors;
const dishes = [];

async function token(user) {
  const reply = await fetch(`${KEYCLOAK}/realms/drop/protocol/openid-connect/token`, {
    method: 'POST', body: new URLSearchParams({ grant_type: 'password', client_id: 'drop-tests', username: user, password: 'password' }),
  });
  return (await reply.json()).access_token;
}
async function api(user, method, path, body) {
  const reply = await fetch(`${HOME}/api${path}`, {
    method, headers: { Authorization: `Bearer ${await token(user)}`, 'Content-Type': 'application/json' }, body: body && JSON.stringify(body),
  });
  return reply.status === 204 ? null : reply.json();
}
/** A dish of this test's own, so that the demo menu stays as it is. */
async function dish(name, price) {
  const made = await api('owner1', 'POST', `/restaurants/${MINE}/menu/items`, { name: `${name} ${Date.now() % 1e6}`, description: 'Made by a test', price });
  dishes.push(made.id);
  return made;
}
const orders = () => api('customer1', 'GET', '/orders');
const change = (id, by) => api('owner1', 'PATCH', `/restaurants/${MINE}/menu/items/${id}`, by);

async function login(user, on = page) {
  await on.fill('#username', user);
  await on.fill('#password', 'password');
  await on.click('#kc-login');
  await on.waitForURL(`${HOME}/**`);
}
const shot = (name) => SHOTS && page.screenshot({ path: `${SHOTS}/${name}.png`, fullPage: true });
const text = (on = page) => on.locator('body').innerText();
const total = () => page.locator('.sums .total').innerText();

async function fillBasket(item) {
  await page.goto(`${HOME}/#/restaurants/${MINE}`);
  await page.getByRole('button', { name: `Add ${item.name}` }).click();
}
async function toCheckout(item) {
  await fillBasket(item);
  await page.getByRole('link', { name: 'Go to checkout' }).click();
  await login('customer1');
  await page.getByLabel('Address').fill('24 Hàng Bài, Hà Nội');
  await page.getByLabel('Card number').fill('4242 4242 4242 4242');
}

/** driver1 as a phone without a page: online at the restaurant, and never moving. */
const RESTAURANT = { lat: 21.0285, lng: 105.8542 };
const here = async (at = RESTAURANT) => { await api('driver1', 'PUT', '/tracking/position', at); return api('driver1', 'GET', '/driver'); };
const goOnline = async () => { await api('driver1', 'PUT', '/driver/online', { name: 'Driver One' }); await here(); };
async function driverAccepts(orderId) {
  for (let i = 0; i < 60; i++) {
    const { job } = await here();
    if (job?.orderId === orderId && job.status === 'OFFERED') return api('driver1', 'POST', `/driver/job/${orderId}/accept`);
    // Left over from an earlier test.
    if (job?.status === 'OFFERED') await api('driver1', 'POST', `/driver/job/${job.orderId}/decline`);
    await new Promise((r) => setTimeout(r, 200));
  }
  throw new Error('driver1 got no offer');
}
/** Leaves driver1 without a job for the next test. */
async function finishJob() {
  const { job } = await here();
  if (job?.status === 'ASSIGNED') await api('driver1', 'POST', `/driver/job/${job.orderId}/pickup`);
  if (job?.status !== 'OFFERED' && job) await api('driver1', 'POST', `/driver/job/${job.orderId}/deliver`);
  await api('driver1', 'POST', '/driver/offline');
}

before(async () => { browser = await chromium.launch(); });
after(async () => {
  await browser.close();
  for (const id of dishes) await api('owner1', 'DELETE', `/restaurants/${MINE}/menu/items/${id}`);
});
beforeEach(async () => {
  context = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  // The font is decoration; tests must not wait for the internet.
  await context.route(/fonts\.(googleapis|gstatic)\.com/, (r) => r.abort());
  page = await context.newPage();
  page.setDefaultTimeout(8000);
  errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
});
afterEach(async () => {
  await context.close();
  const { job } = await here(); // after a failure, driver1 may still have a job
  if (job?.status === 'OFFERED') await api('driver1', 'POST', `/driver/job/${job.orderId}/decline`);
  else if (job) await deliver({ id: job.orderId });
  assert.deepEqual(errors, [], 'no script errors on the page');
});

test('W1-01 order from menu to confirmation, logging in on the way', async () => {
  const pho = await dish('Phở', 65_000);
  await page.goto(HOME);
  await page.getByRole('heading', { name: 'Bếp Cô Hạnh' }).click();
  await shot('menu');
  const add = page.getByRole('button', { name: `Add ${pho.name}` });
  await add.click();
  await add.click();
  assert.match(await total(), /145,000 ₫/);
  await page.getByRole('button', { name: `One less ${pho.name}` }).click();
  assert.match(await total(), /80,000 ₫/);
  await page.getByRole('link', { name: 'Go to checkout' }).click();
  await login('customer1');
  assert.match(await total(), /80,000 ₫/, 'the basket survives the login');
  await shot('checkout');
  await page.getByLabel('Address').fill('24 Hàng Bài, Hà Nội');
  await page.getByLabel('Note for the driver').fill('Blue gate');
  await page.getByLabel('Card number').fill('4242 4242 4242 4242');
  await page.getByRole('button', { name: /Hold 80,000 ₫ and order/ }).click();
  await page.waitForURL(/#\/orders\//);
  await page.getByRole('heading', { name: 'Waiting for the restaurant' }).waitFor();
  assert.match(await text(), /24 Hàng Bài, Hà Nội\. Blue gate/);
  await shot('order');

  await change(pho.id, { price: 99_000, name: 'Renamed' });
  await page.reload();
  await page.getByRole('heading', { name: 'Waiting for the restaurant' }).waitFor();
  assert.ok((await text()).includes(pho.name) && /80,000 ₫/.test(await total()), 'the old order keeps its name and price');
  await page.getByRole('link', { name: 'My orders' }).click();
  await page.getByRole('heading', { name: 'My orders' }).waitFor();
  assert.equal(new URL(page.url()).search, '', 'no login code is left in the address');
});

test('W1-02 the price changes during checkout', async () => {
  const nem = await dish('Nem', 45_000);
  await toCheckout(nem);
  await change(nem.id, { price: 50_000 });
  const before = (await orders())[0].id;
  await page.getByRole('button', { name: /^Hold .* and order/ }).click();
  await page.waitForURL(/#\/restaurants\//);
  await page.locator('#message.shown').waitFor();
  assert.match(await page.locator('#message').innerText(), /menu changed/i);
  assert.match(await total(), /65,000 ₫/);
  assert.equal((await orders())[0].id, before, 'nothing was ordered');
});

test('W1-03 a double click places one order', async () => {
  const bun = await dish('Bún', 60_000);
  await toCheckout(bun);
  const before = (await orders()).map((o) => o.id);
  await page.getByRole('button', { name: /^Hold .* and order/ }).dblclick();
  await page.waitForURL(/#\/orders\//);
  assert.equal((await orders()).filter((o) => !before.includes(o.id)).length, 1);
});

test('W1-04 the answer gets lost, the customer corrects the address and tries again', async () => {
  const com = await dish('Cơm', 55_000);
  await toCheckout(com);
  const before = (await orders()).map((o) => o.id);
  await page.route('**/api/orders', async (route) => {
    await route.fetch(); // the order is placed, but the browser never hears of it
    await route.abort();
  }, { times: 1 });
  await page.getByRole('button', { name: /^Hold .* and order/ }).click();
  await page.locator('#message.shown').waitFor();
  await page.getByLabel('Address').fill('1 Tràng Tiền, Hà Nội');
  await page.getByRole('button', { name: /^Hold .* and order/ }).click();
  await page.waitForTimeout(1500);
  const seen = await text();
  const made = (await orders()).filter((o) => !before.includes(o.id));
  assert.equal(made.length, 1, 'still one order');
  // Either the order goes to the new address, or the page says that the first one was already placed.
  assert.ok(/To 1 Tràng Tiền/.test(seen) || /already/i.test(seen), `the customer believes it goes to the new address, but sees:\n${seen}`);
});

test('W1-05 choosing from a second restaurant does not silently empty the basket', async () => {
  const cha = await dish('Chả', 60_000);
  let asked = false;
  page.on('dialog', (d) => { asked = true; d.dismiss(); });
  await fillBasket(cha);
  await page.goto(`${HOME}/#/restaurants/${THEIRS}`);
  await page.getByRole('heading', { name: 'Bánh Mì Sơn' }).waitFor();
  await page.getByRole('button', { name: /^Add/ }).first().click();
  const told = await page.locator('#message.shown').count() > 0 || /new basket|replace/i.test(await text());
  assert.ok(asked || told, 'the first basket disappeared without a word');
});

test('W1-06 the owner edits the menu, and customers see it', async () => {
  const tra = await dish('Trà', 5_000);
  await page.goto(HOME);
  await page.getByRole('button', { name: 'Log in' }).click();
  await login('owner1');
  await page.getByRole('link', { name: 'Edit menu' }).click();
  await page.getByRole('heading', { name: 'Bếp Cô Hạnh' }).waitFor();
  await page.getByRole('button', { name: 'Save changes' }).waitFor();
  await shot('editor');
  const price = page.getByLabel(`Price of ${tra.name}`);
  const save = page.getByRole('button', { name: 'Save changes' });
  for (const wrong of ['', '-5', '0.5', 'abc', '0']) {
    await price.fill(wrong);
    await save.click();
    await page.locator('#message.shown').waitFor();
    assert.doesNotMatch(await page.locator('#message').innerText(), /saved/i, `price "${wrong}"`);
    await page.evaluate(() => { document.getElementById('message').className = ''; });
  }
  await price.fill('7.000');
  await page.getByLabel(`${tra.name} is on sale`).uncheck();
  await save.click();
  await page.getByText('Changes saved.').waitFor();
  const now = (await api('customer1', 'GET', `/restaurants/${MINE}/menu`)).items.find((i) => i.id === tra.id);
  assert.deepEqual([now.price, now.available], [7000, false]);

  await page.getByRole('button', { name: 'Add a dish' }).click();
  const name = `Chè ${Date.now() % 1e6}`;
  await page.getByLabel('Name of new dish').fill(name);
  await page.getByLabel('Price of new dish').fill('20,000');
  await page.evaluate(() => { document.getElementById('message').textContent = ''; }); // of the save before
  await save.click();
  await page.getByText('Changes saved.').waitFor();
  const items = (await api('customer1', 'GET', `/restaurants/${MINE}/menu`)).items;
  const added = items.find((i) => i.name === name);
  assert.equal(added.price, 20_000);
  dishes.push(added.id);
});

test('W1-07 text from the menu never runs as a script', async () => {
  const evil = await dish('<img src=x onerror="document.title=`hacked`">', 1_000);
  await page.goto(`${HOME}/#/restaurants/${MINE}`);
  await page.getByText(evil.name).first().waitFor();
  assert.equal(await page.title(), 'Mâm');
});

test('W1-08 logging out really logs out', async () => {
  await page.goto(HOME);
  await page.getByRole('button', { name: 'Log in' }).click();
  await login('customer1');
  await page.getByRole('button', { name: 'Log out' }).click();
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.locator('#password').waitFor(); // asked again, not logged in silently
});

test('W1-09 every page fits a phone', async () => {
  const banh = await dish('Bánh', 25_000);
  await page.setViewportSize({ width: 375, height: 800 });
  const fits = async (name) => {
    await shot(`phone-${name}`);
    const width = await page.evaluate(() => document.documentElement.scrollWidth);
    assert.ok(width <= 375, `${name} is ${width} wide`);
  };
  await page.goto(HOME);
  await page.getByRole('heading', { name: 'Bếp Cô Hạnh' }).waitFor();
  await fits('home');
  await fillBasket(banh);
  await fits('menu');
  await page.getByRole('link', { name: 'Go to checkout' }).click();
  await login('customer1');
  await page.getByLabel('Address').waitFor();
  await fits('checkout');
  await page.getByRole('link', { name: 'My orders' }).click();
  await page.getByRole('heading', { name: 'My orders' }).waitFor();
  await fits('orders');
  await page.locator('.order-row').first().click();
  await page.locator('.steps').waitFor();
  await fits('order');
});

/** The owner's own browser window, on the order board. */
async function openBoard() {
  const other = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  await other.route(/fonts\.(googleapis|gstatic)\.com/, (r) => r.abort());
  const board = await other.newPage();
  board.on('pageerror', (e) => errors.push(`board: ${e}`));
  await board.goto(HOME);
  await board.getByRole('button', { name: 'Log in' }).click();
  await login('owner1', board);
  await board.getByRole('heading', { name: 'Bếp Cô Hạnh' }).waitFor();
  return board;
}
async function order(item) {
  await toCheckout(item);
  await page.getByRole('button', { name: /^Hold .* and order/ }).click();
  await page.waitForURL(/#\/orders\//);
  return api('customer1', 'GET', `/orders/${page.url().split('/').pop()}`);
}

test('W2-01 the customer watches while the restaurant accepts and cooks', async () => {
  const o = await order(await dish('Phở', 65_000));
  await page.getByRole('heading', { name: 'Waiting for the restaurant' }).waitFor();
  assert.match(await text(), /On hold, not charged yet/);
  const board = await openBoard();
  await goOnline();
  await board.getByRole('button', { name: `Accept order ${o.number}` }).click();
  await driverAccepts(o.id);
  await page.getByRole('heading', { name: 'Your food is being cooked' }).waitFor(); // by itself, without a reload
  assert.match(await text(), /Charged to your card/);
  assert.equal(await page.getByRole('button', { name: 'Cancel order' }).count(), 0);
  await board.getByRole('button', { name: `Order ${o.number} is ready` }).click();
  await board.getByRole('button', { name: `Order ${o.number} is ready` }).waitFor({ state: 'detached' });
  await finishJob();
  if (SHOTS) await board.screenshot({ path: `${SHOTS}/board.png` });
  await shot('cooking');
  await board.context().close();
});

test('W2-02 a declined card, a wrong number, then a good card', async () => {
  const item = await dish('Nem', 45_000);
  await toCheckout(item);
  const hold = page.getByRole('button', { name: /^Hold .* and order/ });
  const before = (await orders())[0]?.id;
  await page.getByLabel('Card number').fill('5555 5555 5555 4444');
  await hold.click();
  await page.locator('#message.shown').waitFor();
  assert.equal((await orders())[0]?.id, before, 'a wrong number orders nothing');
  await page.getByLabel('Card number').fill('4000 0000 0000 0002');
  await hold.click();
  await page.getByRole('heading', { name: 'That card didn’t work' }).waitFor();
  await shot('declined');
  await page.getByLabel('Card number').fill('4242 4242 4242 4242');
  await page.getByRole('button', { name: /^Hold/ }).click();
  await page.getByRole('heading', { name: 'Waiting for the restaurant' }).waitFor();
  await page.getByRole('button', { name: 'Cancel order' }).click();
  await page.getByRole('heading', { name: 'Order cancelled' }).waitFor();
  await page.getByText('You were not charged').waitFor();
});

test('W2-03 the restaurant rejects', async () => {
  const o = await order(await dish('Bún', 60_000));
  await page.getByRole('heading', { name: 'Waiting for the restaurant' }).waitFor();
  const board = await openBoard();
  await board.getByRole('button', { name: `Reject order ${o.number}` }).click();
  await page.getByRole('heading', { name: 'The restaurant can’t take your order' }).waitFor();
  await page.getByText('You were not charged').waitFor();
  await board.context().close();
});

test('W2-04 the restaurant accepts an order that was just cancelled', async () => {
  const o = await order(await dish('Cơm', 55_000));
  await page.getByRole('heading', { name: 'Waiting for the restaurant' }).waitFor();
  const board = await openBoard();
  const accept = board.getByRole('button', { name: `Accept order ${o.number}` });
  await accept.waitFor();
  // The board has not heard of it yet.
  await board.route('**/tickets', (r) => r.abort());
  await page.getByRole('button', { name: 'Cancel order' }).click();
  await page.getByRole('heading', { name: 'Order cancelled' }).waitFor();
  await accept.click();
  await board.locator('#message.shown').waitFor();
  assert.match(await board.locator('#message').innerText(), /cancelled/i);
  await board.unroute('**/tickets');
  await accept.waitFor({ state: 'detached' });
  await board.context().close();
});

test('W2-05 the order board fits a phone', async () => {
  const board = await openBoard();
  await board.setViewportSize({ width: 375, height: 800 });
  const width = await board.evaluate(() => document.documentElement.scrollWidth);
  assert.ok(width <= 375, `the board is ${width} wide`);
  await board.context().close();
});

test('W2-06 a slow press on the board counts', async () => {
  const o = await order(await dish('Chè', 20_000));
  const board = await openBoard();
  const reject = board.getByRole('button', { name: `Reject order ${o.number}` });
  await reject.scrollIntoViewIfNeeded();
  const box = await reject.boundingBox();
  await board.mouse.move(box.x + 20, box.y + 20);
  await board.mouse.down();
  await board.waitForTimeout(1500); // the board refreshes in the meantime
  await board.mouse.up();
  await reject.waitFor({ state: 'detached' });
  await board.context().close();
});

test('W3-01 the driver takes a job, and customer and restaurant watch', async () => {
  const other = await browser.newContext({ viewport: { width: 375, height: 800 } });
  await other.route(/fonts\.(googleapis|gstatic)\.com/, (r) => r.abort());
  const phone = await other.newPage();
  phone.setDefaultTimeout(30000); // the driver needs time to get there
  phone.on('pageerror', (e) => errors.push(`driver: ${e}`));
  const fits = async (name) => {
    if (SHOTS) await phone.screenshot({ path: `${SHOTS}/driver-${name}.png` });
    assert.ok(await phone.evaluate(() => document.documentElement.scrollWidth) <= 375, `${name} is too wide`);
  };
  await phone.goto(HOME);
  await phone.getByRole('button', { name: 'Log in' }).click();
  await login('driver1', phone);
  await phone.getByRole('button', { name: 'Go online' }).click();
  await phone.getByRole('heading', { name: 'Waiting for an offer' }).waitFor();
  await fits('waiting');

  const o = await order(await dish('Bún chả', 65_000));
  await page.getByRole('heading', { name: 'Waiting for the restaurant' }).waitFor();
  const board = await openBoard();
  await board.getByRole('button', { name: `Accept order ${o.number}` }).click();
  await phone.getByRole('heading', { name: 'Take this delivery?' }).waitFor();
  assert.match(await text(phone), /24 Hàng Bài/);
  await fits('offer');
  // A slow press must count, although the page refreshes in the meantime.
  const box = await phone.getByRole('button', { name: 'Accept' }).boundingBox();
  await phone.mouse.move(box.x + 20, box.y + 20);
  await phone.mouse.down();
  await phone.waitForTimeout(3500);
  await phone.mouse.up();
  await page.getByRole('heading', { name: 'Your food is being cooked' }).waitFor();
  await phone.reload(); // the job survives
  await board.getByRole('button', { name: `Order ${o.number} is ready` }).click();
  await phone.getByRole('button', { name: 'I have the food' }).click();
  await page.getByRole('heading', { name: /is on the way/ }).waitFor();
  await shot('on-the-way');
  await board.getByText(o.number).waitFor({ state: 'detached' });
  await phone.getByRole('button', { name: 'Delivered' }).click();
  await fits('done');
  await page.getByRole('heading', { name: 'Enjoy your meal' }).waitFor();
  await phone.getByRole('button', { name: 'Go offline' }).click();
  await phone.getByRole('heading', { name: 'You’re offline' }).waitFor();
  await board.context().close();
  await other.close();
});

test('W3-02 the driver page is only for drivers', async () => {
  await page.goto(HOME);
  await page.getByRole('button', { name: 'Log in' }).click();
  await login('customer1');
  await page.goto(`${HOME}/#/drive`);
  await page.getByRole('heading', { name: 'This page is for drivers' }).waitFor();
  assert.equal(await page.getByRole('link', { name: 'Deliveries' }).count(), 0);
});

const north = (km) => ({ lat: RESTAURANT.lat + km / 111.2, lng: RESTAURANT.lng });
const rider = () => page.locator('.map .rider');
const riderAt = () => rider().evaluate((e) => e.style.transform);
/** An order that driver1 is bringing, open on the customer's page. */
async function onTheWay(name) {
  const o = await order(await dish(name, 65_000));
  await page.getByRole('heading', { name: 'Waiting for the restaurant' }).waitFor();
  await goOnline();
  for (let i = 0; i < 40; i++) { // the restaurant hears of the order a moment later
    const reply = await fetch(`${HOME}/api/restaurants/${MINE}/tickets/${o.id}/accept`, { method: 'POST', headers: { Authorization: `Bearer ${await token('owner1')}` } });
    if (reply.status === 204) break;
    await new Promise((r) => setTimeout(r, 200));
  }
  await driverAccepts(o.id);
  await page.getByRole('heading', { name: 'Your food is being cooked' }).waitFor();
  return o;
}
async function deliver(o) {
  await api('owner1', 'POST', `/restaurants/${MINE}/tickets/${o.id}/ready`);
  for (let i = 0; i < 40; i++) {
    const { job } = await here();
    if (job?.foodReady) break;
    await new Promise((r) => setTimeout(r, 200));
  }
  await finishJob();
}
async function moves(to, timeout = 8000) {
  const before = await riderAt();
  await here(north(to));
  await page.waitForFunction((old) => document.querySelector('.map .rider')?.style.transform !== old, before, { timeout });
}

test('W4-01, W4-04 the customer follows the driver on the map, also on a phone', async () => {
  const o = await onTheWay('Phở');
  await rider().waitFor();
  await moves(0.3);
  await moves(0.5);
  assert.match(await page.locator('.map svg').getAttribute('aria-label'), /Driver One is \d\.\d km from the restaurant/);
  assert.match(await page.locator('.map').innerText().catch(() => '') || await page.locator('.map').textContent(), /Bếp Cô Hạnh/);
  await shot('map');
  await page.setViewportSize({ width: 375, height: 800 });
  await shot('phone-map');
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth) <= 375);
  await deliver(o);
  await page.getByRole('heading', { name: 'Enjoy your meal' }).waitFor();
  await rider().waitFor({ state: 'detached' });
  await shot('delivered');
});

test('W4-02 the connection is cut, and comes back', async () => {
  let cut = false;
  let server;
  await page.routeWebSocket(/\/live$/, (ws) => {
    if (cut) { ws.close({ code: 1011 }); return; }
    server = ws;
    ws.connectToServer();
  });
  const o = await onTheWay('Bún');
  await rider().waitFor();
  cut = true;
  await server.close({ code: 1011 });
  await page.getByText('We lost sight of your driver').waitFor();
  await shot('lost');
  cut = false;
  await page.waitForTimeout(1000);
  await moves(0.6, 15000);
  await page.getByText('We lost sight of your driver').waitFor({ state: 'detached' });
  await deliver(o);
  await page.getByRole('heading', { name: 'Enjoy your meal' }).waitFor();
});

test('W4-03 without tracking the order page still works', async () => {
  await page.routeWebSocket(/\/live$/, (ws) => ws.close({ code: 1011 }));
  const o = await onTheWay('Nem');
  await page.getByText('We lost sight of your driver').waitFor();
  await deliver(o);
  await page.getByRole('heading', { name: 'Enjoy your meal' }).waitFor();
  assert.equal(await page.locator('.map-note').innerText(), '');
});

test('W4-05 the connection goes silent without closing', async () => {
  let silent = false;
  await page.routeWebSocket(/\/live$/, (ws) => {
    const server = ws.connectToServer();
    server.onMessage((m) => { if (!silent) ws.send(m); });
    ws.onMessage((m) => { silent = false; server.send(m); }); // a new connection works
  });
  const o = await onTheWay('Chả');
  await rider().waitFor();
  silent = true;
  let km = 0.3;
  const beat = setInterval(() => { here(north(km += 0.05)).catch(() => {}); }, 2000);
  try {
    const before = await riderAt();
    await page.waitForFunction((old) => document.querySelector('.map .rider')?.style.transform !== old
      || document.querySelector('.map-note').textContent !== '', before, { timeout: 40000 });
  } finally {
    clearInterval(beat);
    await deliver(o);
  }
});

test('W4-06 the login token runs out while the customer watches', async () => {
  const admin = await (await fetch(`${KEYCLOAK}/realms/master/protocol/openid-connect/token`, {
    method: 'POST', body: new URLSearchParams({ grant_type: 'password', client_id: 'admin-cli', username: 'admin', password: 'admin' }),
  })).json();
  const lifespan = async (seconds) => assert.equal((await fetch(`${KEYCLOAK}/admin/realms/drop`, {
    method: 'PUT', headers: { Authorization: `Bearer ${admin.access_token}`, 'Content-Type': 'application/json' }, body: JSON.stringify({ accessTokenLifespan: seconds }),
  })).status, 204);
  const closed = [];
  let opened = 0;
  page.on('websocket', () => opened++);
  let o;
  await lifespan(25);
  try {
    o = await onTheWay('Cơm');
    await rider().waitFor();
    const until = Date.now() + 32000;
    for (let km = 0.2; Date.now() < until; km += 0.05) {
      await here(north(km));
      closed.push(await page.locator('.map-note').innerText());
      await page.waitForTimeout(1500);
    }
    assert.ok(opened >= 2, 'the page connected again');
    await moves(0.1, 15000);
    assert.equal(await page.getByRole('button', { name: 'Log in' }).count(), 0);
  } finally {
    await lifespan(900);
    if (o) await deliver(o);
  }
});

test('W4-07 the phone of the driver goes silent, and comes back', async () => {
  const o = await onTheWay('Gỏi');
  await rider().waitFor();
  const note = page.getByText('We lost sight of your driver');
  await note.waitFor({ timeout: 20000 });
  await page.waitForTimeout(4000); // the page has connected again and got the old position
  assert.ok(await note.isVisible(), 'an old position is no news');
  await moves(0.4, 15000);
  await note.waitFor({ state: 'detached' });
  await deliver(o);
  await page.getByRole('heading', { name: 'Enjoy your meal' }).waitFor();
});

const { execFileSync } = require('node:child_process');
const compose = (...args) => execFileSync('docker', ['compose', '--progress', 'quiet', ...args], { cwd: `${__dirname}/../..`, stdio: 'ignore' });
const searchFor = async (words) => {
  await page.getByLabel('Search for a dish or a restaurant').fill(words);
  await page.getByRole('button', { name: 'Search' }).click();
};

test('W5-01 search for a dish, open the restaurant and add it', async () => {
  const word = `Zx${Date.now().toString(36)}`;
  const item = await dish(`Phở ${word}`, 65_000);
  await page.goto(HOME);
  await page.waitForTimeout(1500);
  await searchFor(`pho ${word}`);
  await page.getByRole('heading', { name: `Found for “pho ${word}”` }).waitFor();
  assert.match(await page.locator('.hits').innerText(), new RegExp(item.name));
  await shot('search');
  await page.setViewportSize({ width: 375, height: 800 });
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth) <= 375);
  await page.reload();
  await page.locator('.hit').click();
  await page.getByRole('button', { name: `Add ${item.name}` }).click();
  await page.getByRole('link', { name: 'Go to checkout' }).waitFor();
  await page.goto(HOME);
  await searchFor('<img src=x onerror="document.title=`hacked`"> 100% _');
  await page.getByRole('heading', { name: /Nothing found/ }).waitFor();
  assert.ok(await page.getByRole('heading', { name: 'Bếp Cô Hạnh' }).isVisible(), 'the restaurants are still offered');
  assert.equal(await page.title(), 'Mâm');
  await page.goto(`${HOME}/#/search/%`); // a broken address
  await page.getByRole('heading', { name: /Nothing found/ }).waitFor();
});

test('W5-02 review a delivered order', async () => {
  const o = await onTheWay('Phở');
  assert.equal(await page.getByText('How was it?').count(), 0, 'not before the delivery');
  await deliver(o);
  await page.getByRole('heading', { name: 'Enjoy your meal' }).waitFor();
  await page.getByText('How was it?').waitFor({ timeout: 15000 });
  await page.getByRole('button', { name: 'Send my review' }).click();
  await page.getByText('Please choose from 1 to 5 stars.').waitFor();
  await page.locator('label[for=stars-4]').click();
  const words = `Tasty ${Date.now()} <img src=x onerror="document.title='hacked'">`;
  await page.getByLabel(/What should others know/).fill(words);
  await shot('review');
  await page.setViewportSize({ width: 375, height: 800 });
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth) <= 375);
  await page.getByRole('button', { name: 'Send my review' }).click();
  await page.getByRole('button', { name: 'Change my review' }).waitFor();
  await page.reload();
  await page.getByRole('button', { name: 'Change my review' }).waitFor();
  assert.equal(await page.locator('#stars-4').isChecked(), true);
  await page.goto(`${HOME}/#/restaurants/${MINE}`);
  await page.getByText(words).waitFor();
  await shot('reviews');
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth) <= 375);
  assert.equal(await page.title(), 'Mâm');
  await page.goto(HOME);
  await page.getByText(/★ \d\.\d \(\d+\)/).first().waitFor();
});

test('W5-03 a customer orders while mails, search and reviews are down', async () => {
  compose('stop', 'notification-service', 'search-service', 'review-service');
  try {
    await page.goto(HOME);
    const start = Date.now();
    await page.getByRole('heading', { name: 'Bếp Cô Hạnh' }).waitFor();
    assert.ok(Date.now() - start < 2000, 'the first page does not wait for the ratings');
    await searchFor('phở');
    await page.getByRole('heading', { name: 'Search isn’t available right now' }).waitFor();
    await shot('search-down');
    await page.getByRole('heading', { name: 'Bếp Cô Hạnh' }).waitFor();
    const o = await onTheWay('Phở');
    await deliver(o);
    await page.getByRole('heading', { name: 'Enjoy your meal' }).waitFor();
    await page.goto(`${HOME}/#/restaurants/${MINE}`);
    await page.getByText('The reviews aren’t available right now.').waitFor();
  } finally {
    compose('up', '-d', '--no-deps', '--no-recreate', '--wait', 'notification-service', 'search-service', 'review-service');
  }
});

test('W6-01 the admin finds a stuck order and sends its message again', async () => {
  const configure = (after) => execFileSync('docker', ['compose', '--progress', 'quiet', 'up', '-d', '--no-deps', '--wait', 'order-service'],
    { cwd: `${__dirname}/../..`, stdio: 'ignore', env: { ...process.env, STUCK_AFTER: after } });
  configure('3s');
  try {
    await page.goto(`${HOME}/#/stuck`);
    await page.getByRole('heading', { name: 'This page is for admins' }).or(page.locator('#username')).first().waitFor();
    if (!await page.locator('#username').isVisible()) await page.getByRole('button', { name: 'Log in' }).or(page.getByRole('link', { name: 'Log in' })).first().click();
    await login('admin1');
    await page.goto(`${HOME}/#/stuck`);
    await page.getByRole('heading', { name: 'No order is stuck' }).waitFor();
    const item = await dish('Stuck', 50_000);
    const placed = await api('customer1', 'POST', '/orders', { restaurantId: MINE, deliveryAddress: '24 Hàng Bài, Hà Nội', items: [{ menuItemId: item.id, quantity: 1 }] });
    await fetch(`${HOME}/api/orders/${placed.id}/payment`, { method: 'POST', headers: { Authorization: `Bearer ${await token('customer1')}`, 'Content-Type': 'application/json' }, body: '{"paymentMethod":"pm_card_visa"}' });
    const state = async () => (await api('customer1', 'GET', `/orders/${placed.id}`)).status;
    const until = async (wanted) => { for (let i = 0; i < 100 && await state() !== wanted; i++) await page.waitForTimeout(200); assert.equal(await state(), wanted); };
    await until('WAITING_RESTAURANT');
    compose('stop', 'payment-service', 'restaurant-service');
    await fetch(`${HOME}/api/orders/${placed.id}/cancel`, { method: 'POST', headers: { Authorization: `Bearer ${await token('customer1')}` } });
    await page.getByRole('heading', { name: '1 order is stuck' }).waitFor({ timeout: 20000 });
    const row = page.getByRole('row').filter({ hasText: String(placed.number) });
    await row.filter({ hasText: 'restaurant-service is down' }).waitFor({ timeout: 20000 });
    assert.match(await row.innerText(), /Cancelling: telling the kitchen[\s\S]*restaurant-service is down[\s\S]*On hold/);
    await shot('stuck');
    await page.setViewportSize({ width: 375, height: 800 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth) <= 375, 'the page fits a phone');
    await shot('stuck-phone');
    await row.getByRole('button').click();
    await page.getByText(`Sent the message of order ${placed.number} again.`).waitFor();
    compose('up', '-d', '--no-deps', '--no-recreate', '--wait', 'payment-service', 'restaurant-service');
    await page.getByRole('heading', { name: 'No order is stuck' }).waitFor({ timeout: 40000 });
    await until('CANCELLED');
  } finally {
    compose('up', '-d', '--no-deps', '--no-recreate', '--wait', 'payment-service', 'restaurant-service');
    configure('2m');
  }
});

test('W6-02 nobody else sees the list', async () => {
  await page.goto(`${HOME}/#/orders`);
  await login('customer1');
  await page.goto(`${HOME}/#/stuck`);
  await page.getByRole('heading', { name: 'This page is for admins' }).waitFor();
  assert.equal(await page.getByRole('link', { name: 'Stuck orders' }).count(), 0);
});
