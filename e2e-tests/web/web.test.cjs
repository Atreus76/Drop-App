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
  await page.getByRole('button', { name: /Place order for 80,000/ }).click();
  await page.waitForURL(/#\/orders\//);
  await page.getByRole('heading', { name: 'We have your order' }).waitFor();
  assert.match(await text(), /24 Hàng Bài, Hà Nội\. Blue gate/);
  await shot('order');

  await change(pho.id, { price: 99_000, name: 'Renamed' });
  await page.reload();
  await page.getByRole('heading', { name: 'We have your order' }).waitFor();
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
  await page.getByRole('button', { name: /Place order/ }).click();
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
  await page.getByRole('button', { name: /Place order/ }).dblclick();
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
  await page.getByRole('button', { name: /Place order/ }).click();
  await page.locator('#message.shown').waitFor();
  await page.getByLabel('Address').fill('1 Tràng Tiền, Hà Nội');
  await page.getByRole('button', { name: /Place order/ }).click();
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
  await page.getByRole('heading', { name: 'Bếp Cô Hạnh' }).waitFor();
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
