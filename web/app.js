import { finishLogin, isLoggedIn, login, logout } from './auth.js';
import { basket } from './basket.js';
import { driverPage } from './driver.js';
import { api, h, money, say } from './lib.js';
import { follow } from './live.js';
import { liveMap } from './map.js';
import { rating, reviewForm, reviewsOf, showRatings } from './reviews.js';
import { stuckPage } from './stuck.js';

const app = document.getElementById('app');
let me = null;
let sayAfterMove = null; // a message that belongs on the next page

const isOwner = () => me?.roles.includes('RESTAURANT');
const isDriver = () => me?.roles.includes('DRIVER');
const isAdmin = () => me?.roles.includes('ADMIN');

const routes = [
  [/^#\/$/, home],
  [/^#\/restaurants\/([\w-]+)$/, menuPage],
  [/^#\/search\/(.+)$/, searchPage],
  [/^#\/checkout$/, checkout],
  [/^#\/orders$/, orderList],
  [/^#\/orders\/([\w-]+)$/, orderPage],
  [/^#\/my-menu$/, menuEditor],
  [/^#\/board$/, board],
  [/^#\/drive$/, drive],
  [/^#\/stuck$/, stuck],
];

// Pages that follow something live set this, and it stops when the user moves on.
let refresh = null;
function every(seconds, work) {
  clearInterval(refresh);
  refresh = setInterval(work, seconds * 1000);
}
let leave = null; // what the page wants to clean up

async function show() {
  clearInterval(refresh);
  leave?.();
  leave = null;
  const hash = location.hash || '#/';
  const [, page, match] = routes.map(([pattern, p]) => [pattern, p, hash.match(pattern)]).find((r) => r[2]) ?? [null, home, []];
  document.body.className = page === menuEditor || page === board ? 'kitchen' : '';
  try {
    const content = await page(...match.slice(1));
    if ((location.hash || '#/') !== hash) return; // the user has already moved on
    app.replaceChildren(...[content].flat());
    window.scrollTo(0, 0);
  } catch (e) {
    app.replaceChildren(header(), h('main', { class: 'narrow' },
      h('h1', {}, 'This page didn’t load'), h('p', { class: 'quiet' }, e.message),
      h('button', { class: 'primary', onclick: show }, 'Try again')));
  }
}

function header() {
  return h('header', { class: 'top' }, h('div', { class: 'wide' },
    h('a', { class: 'brand', href: '#/' }, 'Mâm'),
    h('nav', { 'aria-label': 'Account' },
      isOwner() && h('a', { href: '#/board' }, 'Orders'),
      isOwner() && h('a', { href: '#/my-menu' }, 'Edit menu'),
      isDriver() && h('a', { href: '#/drive' }, 'Deliveries'),
      isAdmin() && h('a', { href: '#/stuck' }, 'Stuck orders'),
      me && !isOwner() && !isDriver() && !isAdmin() && h('a', { href: '#/orders' }, 'My orders'),
      me && h('span', {}, me.name),
      me ? h('button', { class: 'link', onclick: logout }, 'Log out') : h('button', { class: 'link', onclick: login }, 'Log in'))));
}

async function home() {
  const restaurants = await api('GET', '/restaurants');
  return [header(), h('main', { class: 'wide stack' },
    h('h1', {}, 'Who’s cooking tonight?'), searchForm(''), restaurantCards(restaurants))];
}

function restaurantCards(restaurants) {
  const cards = new Map(restaurants.map((r) => [r.id, h('span')])); // where each rating goes
  showRatings(cards);
  return h('div', { class: 'cards' }, restaurants.map((r, i) =>
    h('a', { class: 'card', href: `#/restaurants/${r.id}` }, picture(i),
      h('div', { class: 'card-body' }, h('h2', {}, r.name), h('p', { class: 'quiet' }, r.description), cards.get(r.id)))));
}

function searchForm(words) {
  const input = h('input', { type: 'search', 'aria-label': 'Search for a dish or a restaurant', placeholder: 'Phở, spring rolls, Bếp Cô Hạnh…', maxlength: 100, value: words });
  return h('form', { class: 'search', role: 'search', onsubmit: (event) => {
    event.preventDefault();
    location.hash = input.value.trim() ? `#/search/${encodeURIComponent(input.value.trim())}` : '#/';
  } }, input, h('button', { class: 'dark' }, 'Search'));
}

async function searchPage(encoded) {
  let words = encoded;
  try {
    words = decodeURIComponent(encoded);
  } catch { /* someone typed a % into the address */ }
  words = words.slice(0, 100);
  const page = (...content) => [header(), h('main', { class: 'wide stack' }, searchForm(words), content)];
  let hits;
  try {
    hits = words.trim() ? await api('GET', `/search?q=${encodeURIComponent(words)}`) : [];
  } catch (e) {
    if (e.status < 500) throw e;
    // Looking for food must not end here: the restaurants come from another service.
    return page(h('div', {}, h('h1', {}, 'Search isn’t available right now'), h('p', { class: 'quiet' }, 'You can still pick a restaurant.')),
      restaurantCards(await api('GET', '/restaurants')));
  }
  if (hits.length === 0) {
    return page(h('div', {}, h('h1', {}, `Nothing found for “${words}”`), h('p', { class: 'quiet' }, 'Try another word, or pick a restaurant.')),
      restaurantCards(await api('GET', '/restaurants')));
  }
  return page(h('h1', {}, `Found for “${words}”`), h('div', { class: 'hits' }, hits.map((r) =>
    h('a', { class: 'panel hit', href: `#/restaurants/${r.id}` },
      h('div', { class: 'row' }, h('h2', {}, r.name), rating(r.average, r.reviewCount)),
      h('p', { class: 'quiet' }, r.description),
      r.dishes.map((d) => row(d.name, d.price))))));
}

async function menuPage(id) {
  const [menu, { deliveryFee }] = await Promise.all([api('GET', `/restaurants/${id}/menu`), api('GET', '/delivery-fee')]);
  if (basket.match(menu)) say('The menu changed, so we updated your basket.');
  const side = h('aside', { 'aria-label': 'Your basket', class: 'panel stack' });
  const change = (item, by) => {
    const before = basket.get();
    basket.change(menu.restaurant, item, by);
    if (before.lines.length > 0 && before.restaurantId !== menu.restaurant.id) {
      say(`This is a new basket. It replaces the one at ${before.restaurantName}.`);
    }
    draw();
  };
  const draw = () => {
    const mine = basket.get();
    const lines = mine.restaurantId === menu.restaurant.id ? mine.lines : [];
    const elsewhere = mine.lines.length > 0 && lines.length === 0 &&
      h('p', { class: 'quiet' }, `You have a basket at ${mine.restaurantName}. Adding a dish here replaces it with a new basket.`);
    side.replaceChildren(h('h2', {}, 'Your basket'), ...(lines.length === 0 && elsewhere ? [elsewhere] : lines.length === 0
      ? [h('p', { class: 'quiet' }, 'Nothing here yet. Add a dish to start your order.')]
      : [...lines.map((l) => h('div', { class: 'basket-line' },
          h('div', { class: 'grow' }, h('strong', {}, l.name), h('div', { class: 'quiet' }, money(l.price * l.quantity))),
          h('div', { class: 'stepper' },
            h('button', { 'aria-label': `One less ${l.name}`, onclick: () => change(l, -1) }, '−'),
            h('span', {}, String(l.quantity)),
            h('button', { 'aria-label': `One more ${l.name}`, onclick: () => change(l, 1) }, '+')))),
        sums(basket.food(), deliveryFee, 'Total'),
        h('a', { class: 'primary', href: '#/checkout' }, 'Go to checkout')]));
  };
  draw();
  const onSale = menu.items.filter((i) => i.available);
  return [header(), h('main', { class: 'wide split' },
    h('section', { class: 'stack' },
      h('div', {}, h('h1', {}, menu.restaurant.name), h('p', { class: 'quiet' }, menu.restaurant.description)),
      onSale.length === 0 && h('p', {}, 'Nothing is on sale right now.'),
      h('div', { class: 'cards' }, onSale.map((item, i) => h('article', { class: 'card' }, picture(i),
        h('div', { class: 'card-body' }, h('h2', {}, item.name), h('p', { class: 'quiet' }, item.description),
          h('div', { class: 'card-foot' }, h('strong', {}, money(item.price)),
            h('button', { class: 'soft', 'aria-label': `Add ${item.name}`, onclick: () => change(item, 1) }, 'Add')))))),
      reviewsOf(id)),
    side)];
}

async function checkout() {
  if (!isLoggedIn()) {
    await login();
    return new Promise(() => {});
  }
  const { restaurantId, restaurantName, lines, key } = basket.get();
  if (lines.length === 0) {
    return [header(), h('main', { class: 'narrow stack' }, h('h1', {}, 'Your basket is empty'),
      h('a', { class: 'primary', href: '#/' }, 'See the restaurants'))];
  }
  const { deliveryFee } = await api('GET', '/delivery-fee');
  const total = basket.food() + deliveryFee;
  const address = h('input', { id: 'address', required: true, maxlength: 300, autocomplete: 'street-address' });
  const note = h('input', { id: 'note', maxlength: 300 });
  const card = cardForm();
  const button = h('button', { class: 'primary' }, `Hold ${money(total)} and order`);

  async function place(event) {
    event.preventDefault();
    if (!address.value.trim()) {
      address.value = '';
      address.reportValidity();
      return;
    }
    const paymentMethod = card.read();
    if (!paymentMethod) return;
    button.disabled = true;
    try {
      const order = await api('POST', '/orders', {
        restaurantId, items: lines.map((l) => ({ menuItemId: l.id, quantity: l.quantity })),
        deliveryAddress: address.value, driverNote: note.value, expectedTotal: total,
      }, { 'Idempotency-Key': key });
      // The order exists now. If paying fails, the order page offers it again.
      await api('POST', `/orders/${order.id}/payment`, { paymentMethod }).catch((e) => { sayAfterMove = e.message; });
      basket.clear();
      location.hash = `#/orders/${order.id}`;
    } catch (e) {
      say(e.message);
      button.disabled = false;
      if (e.code === 'ORDER_ALREADY_PLACED') {
        basket.clear();
        sayAfterMove = e.message;
        location.hash = `#/orders/${e.problem.orderId}`;
        return;
      }
      // The menu page takes over the new prices and explains the change.
      if (['PRICE_CHANGED', 'ITEM_UNAVAILABLE', 'ITEM_NOT_ON_MENU'].includes(e.code)) location.hash = `#/restaurants/${restaurantId}`;
    }
  }

  return [header(), h('main', { class: 'wide' }, h('form', { class: 'split', onsubmit: place },
    h('section', { class: 'stack' },
      h('div', {}, h('h1', {}, 'We hold the money first'),
        h('p', { class: 'quiet' }, 'Your card is charged only when the restaurant has accepted and a driver is found. If that fails, the hold is released.')),
      h('div', { class: 'panel stack' }, h('h2', {}, 'Deliver to'),
        h('label', { for: 'address' }, 'Address'), address,
        h('label', { for: 'note' }, 'Note for the driver (optional)'), note),
      card.element),
    h('aside', { class: 'panel stack', 'aria-label': 'Order summary' }, h('h2', {}, restaurantName),
      lines.map((l) => row(`${l.quantity} × ${l.name}`, l.price * l.quantity)),
      sums(basket.food(), deliveryFee, 'To hold now'), button,
      h('p', { class: 'quiet' }, 'You can cancel free of charge until your card is charged.'))))];
}

/**
 * Only Stripe's public test cards work, and only their name is sent to our server. A real card number must never
 * reach it: with real cards, Stripe's own form would stand here.
 */
const TEST_CARDS = { 4242424242424242: 'pm_card_visa', 4000000000000002: 'pm_card_chargeDeclined' };

function cardForm() {
  const number = h('input', { id: 'card', inputmode: 'numeric', autocomplete: 'off', placeholder: '4242 4242 4242 4242' });
  return {
    element: h('div', { class: 'panel stack' },
      h('div', { class: 'row' }, h('h2', {}, 'Card'), h('span', { class: 'quiet' }, 'Test mode: no real money moves')),
      h('label', { for: 'card' }, 'Card number'), number,
      h('p', { class: 'quiet' }, 'Use 4242 4242 4242 4242 to pay, or 4000 0000 0000 0002 to see a declined card.')),
    /** The provider's name for the card, or null after telling the customer what is wrong. */
    read() {
      const method = TEST_CARDS[number.value.replace(/\D/g, '')];
      if (!method) {
        say('Please use one of the two test cards. Never type a real card number here.');
        number.focus();
      }
      return method ?? null;
    },
  };
}

const CANCELLED_BECAUSE = {
  CUSTOMER: ['Order cancelled', 'You cancelled in time.'],
  NOT_PAID_IN_TIME: ['Order cancelled', 'It was not paid in time.'],
  RESTAURANT_REJECTED: ['The restaurant can’t take your order', 'They said no this time.'],
  RESTAURANT_NO_ANSWER: ['The restaurant didn’t answer', 'They had 5 minutes, so we cancelled your order.'],
  NO_DRIVER: ['No driver was free', 'Nobody could take your order in time, so we cancelled it.'],
  CHARGE_FAILED: ['Your card could not be charged', 'So we cancelled your order.'],
};

/** Title, explanation and the step that is going on now, or -1. */
function describe(o) {
  switch (o.status) {
    case 'PENDING_PAYMENT':
      if (o.paymentState === 'HOLDING') return ['Checking your card', 'We’re placing a hold. This takes a few seconds.', 0];
      if (o.paymentState === 'DECLINED') return ['That card didn’t work', `${o.paymentMessage} Nothing was charged. You can try another card.`, 0];
      return ['Choose how to pay', 'We keep your order until ' + time(o.deadline) + '.', 0];
    case 'WAITING_RESTAURANT': return ['Waiting for the restaurant', `${o.restaurantName} has until ${time(o.deadline)} to accept. If they can’t, we release the hold on your card.`, 1];
    case 'FINDING_DRIVER': return ['Finding you a driver', 'The restaurant said yes. We’re offering the delivery to the nearest drivers.', 2];
    case 'CHARGING': return ['We found a driver', `${o.driverName} will bring your food. We’re charging your card.`, 2];
    case 'CONFIRMED': return o.pickedUpAt
      ? [`${o.driverName} is on the way`, `${o.driverName} has your food.`, 4]
      : ['Your food is being cooked', `${o.driverName ?? 'A driver'} will collect it when it’s ready.`, 3];
    case 'DELIVERED': return ['Enjoy your meal', `${o.driverName} delivered your order at ${time(o.deliveredAt)}.`, 6];
    case 'CANCELLING': return ['Cancelling your order', 'We’re releasing the hold on your card.', -1];
    default: return [CANCELLED_BECAUSE[o.cancelReason][0], `${CANCELLED_BECAUSE[o.cancelReason][1]} You were not charged.`, -1];
  }
}
const STATUS = {
  PENDING_PAYMENT: 'Waiting for payment', WAITING_RESTAURANT: 'Waiting for the restaurant', FINDING_DRIVER: 'Finding a driver',
  CHARGING: 'Charging your card', CONFIRMED: 'Being cooked', DELIVERED: 'Delivered', CANCELLING: 'Being cancelled', CANCELLED: 'Cancelled',
};
const MONEY = { HOLDING: 'Being held', HELD: 'On hold, not charged yet', CHARGED: 'Charged to your card' };
const time = (iso) => new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
const STEPS = ['Hold the money', 'Restaurant’s answer', 'Driver, then payment', 'Cooking', 'On the way to you', 'Delivered'];

async function orderList() {
  if (!isLoggedIn()) {
    await login();
    return new Promise(() => {});
  }
  const orders = await api('GET', '/orders');
  return [header(), h('main', { class: 'narrow stack' }, h('h1', {}, 'My orders'),
    orders.length === 0 && h('p', { class: 'quiet' }, 'You haven’t ordered anything yet.'),
    orders.map((o) => h('a', { class: 'panel order-row', href: `#/orders/${o.id}` },
      h('div', { class: 'grow' }, h('strong', {}, `${o.restaurantName}, order ${o.number}`),
        h('div', { class: 'quiet' }, `${new Date(o.placedAt).toLocaleString()} · ${o.status === 'CONFIRMED' && o.pickedUpAt ? 'On the way to you' : STATUS[o.status]}`)),
      h('strong', {}, money(o.total)))))];
}

async function orderPage(id) {
  if (!isLoggedIn()) {
    await login();
    return new Promise(() => {});
  }
  const panel = h('div', { class: 'panel stack', 'aria-live': 'polite' });
  const payment = h('div', { class: 'stack' });
  const review = h('div');
  const beside = h('div', { class: 'beside' }); // the map, while there is something to see on it
  let map = null;
  let live = null;
  let shown = '';
  let busy = false;

  async function act(path, body) {
    busy = true;
    try {
      draw(await api('POST', `/orders/${id}/${path}`, body));
    } catch (e) {
      say(e.message);
    } finally {
      busy = false;
    }
  }

  function draw(o) {
    if (JSON.stringify(o) === shown) return; // keep what the customer is typing
    shown = JSON.stringify(o);
    const [title, detail, at] = describe(o);
    const cancelled = at < 0;
    panel.replaceChildren(...[
      h('div', {}, h('p', { class: 'quiet' }, `Order ${o.number}`), h('h1', {}, title), h('p', { class: 'quiet' }, detail)),
      !cancelled && h('ol', { class: 'steps' }, STEPS.map((label, i) =>
        h('li', { class: i < at ? 'done' : i === at ? 'now' : '', 'aria-current': i === at && 'step' }, label))),
      h('hr'), h('h2', {}, o.restaurantName),
      o.items.map((i) => row(`${i.quantity} × ${i.name}`, i.lineTotal)),
      sums(o.foodTotal, o.deliveryFee, MONEY[o.paymentState] ?? 'Total'),
      h('p', { class: 'quiet' }, `To ${o.deliveryAddress}${o.driverNote ? `. ${o.driverNote}` : ''}`),
      o.canCancel && h('button', { class: 'outline', onclick: () => act('cancel') }, 'Cancel order'),
      cancelled && h('a', { class: 'primary', href: '#/' }, 'Back to the restaurants'),
    ].flat().filter(Boolean));
    if (o.status === 'PENDING_PAYMENT' && o.paymentState !== 'HOLDING') {
      const card = cardForm();
      payment.replaceChildren(card.element, h('button', { class: 'primary', onclick: () => {
        const paymentMethod = card.read();
        if (paymentMethod && !busy) act('payment', { paymentMethod });
      } }, `Hold ${money(o.total)}`));
    } else payment.replaceChildren();
    drawMap(o);
    if (o.status === 'DELIVERED' && !review.hasChildNodes()) review.append(reviewForm(id, gone));
    if (['DELIVERED', 'CANCELLED'].includes(o.status)) clearInterval(refresh);
  }

  function drawMap(o) {
    if (['PENDING_PAYMENT', 'CANCELLING', 'CANCELLED'].includes(o.status)) {
      beside.replaceChildren();
      map = null;
      return;
    }
    if (!map) {
      map = liveMap(o);
      beside.replaceChildren(map.element);
    }
    if (o.status === 'CONFIRMED' && !live && !gone()) {
      live = follow(id, (position) => map?.move(position), (connected) =>
        map?.say(connected ? '' : 'We lost sight of your driver. Trying again. Your order is not affected.'));
      leave = () => live.stop();
    }
    if (o.status === 'DELIVERED') {
      live?.stop();
      map.move(null);
      map.say('');
    }
    map.update(o);
  }

  const gone = () => location.hash !== `#/orders/${id}`;
  draw(await api('GET', `/orders/${id}`));
  if (!gone()) {
    every(2, async () => {
      if (busy) return;
      const o = await api('GET', `/orders/${id}`).catch(() => null);
      if (o && !busy && !gone()) draw(o);
    });
  }
  return [header(), h('main', { class: 'wide order' }, h('div', { class: 'stack' }, panel, payment, review), beside)];
}

const COLUMNS = [
  ['NEW', 'New', 'Answer before the time runs out'],
  ['ACCEPTED', 'Finding a driver', 'Don’t cook yet'],
  ['COOKING', 'Cook now', 'Paid'],
  ['READY', 'Ready', 'Waiting for the driver'],
];

async function board() {
  const [restaurant] = await api('GET', '/restaurants/mine');
  if (!restaurant) return [header(), h('main', { class: 'narrow' }, h('h1', {}, 'You have no restaurant yet'))];
  const path = `/restaurants/${restaurant.id}/tickets`;
  const summary = h('p', { class: 'quiet', 'aria-live': 'polite' });
  const lists = new Map(); // status -> the element that holds its tickets
  const counts = new Map();
  const columns = h('div', { class: 'board' }, COLUMNS.map(([status, title, hint]) => {
    lists.set(status, h('div', { class: 'stack' }));
    counts.set(status, h('span'));
    return h('section', { class: 'column' },
      h('div', { class: 'row' }, h('h2', {}, title), counts.get(status)), h('p', { class: 'quiet' }, hint), lists.get(status));
  }));

  async function answer(ticket, what) {
    try {
      await api('POST', `${path}/${ticket.orderId}/${what}`);
    } catch (e) {
      say(e.message);
    }
    await load().catch(tick); // the answer counts even if this fails; the board tries again in 2 seconds
  }

  function ticketCard(t) {
    const clock = h('strong', {}, t.status === 'NEW' ? '' : `Since ${time(t.changedAt)}`);
    const element = h('article', { class: `ticket ${t.status === 'NEW' ? 'new' : ''}` },
      h('div', { class: 'row' }, h('h3', {}, String(t.orderNumber)), clock),
      h('ul', {}, t.items.map((i) => h('li', {}, `${i.quantity} × ${i.name}`))),
      t.status === 'NEW' && h('div', { class: 'answers' },
        h('button', { class: 'outline', 'aria-label': `Reject order ${t.orderNumber}`, onclick: () => answer(t, 'reject') }, 'Reject'),
        h('button', { class: 'dark', 'aria-label': `Accept order ${t.orderNumber}`, onclick: () => answer(t, 'accept') }, 'Accept')),
      t.driverName && h('p', { class: 'quiet' }, `${t.driverName} collects it`),
      t.status === 'COOKING' && h('button', { class: 'dark', 'aria-label': `Order ${t.orderNumber} is ready`, onclick: () => answer(t, 'ready') }, 'Food is ready'));
    return { status: t.status, answerBy: t.answerBy, element, clock };
  }

  // A card stays the same element for as long as its ticket does not change. If it were drawn again while someone
  // presses a button, the press would be lost.
  const cards = new Map();

  function tick() {
    for (const card of cards.values()) {
      if (card.status !== 'NEW') continue;
      const left = Math.max(0, Math.floor((new Date(card.answerBy) - Date.now()) / 1000));
      card.clock.textContent = `${Math.floor(left / 60)}:${String(left % 60).padStart(2, '0')} left`;
    }
  }

  async function load() {
    const tickets = await api('GET', path);
    for (const [id, card] of cards) {
      if (!tickets.some((t) => t.orderId === id && t.status === card.status)) {
        card.element.remove();
        cards.delete(id);
      }
    }
    for (const [status, list] of lists) {
      const mine = tickets.filter((t) => t.status === status);
      counts.get(status).textContent = mine.length;
      mine.forEach((t, i) => {
        if (cards.has(t.orderId)) return;
        const card = ticketCard(t);
        cards.set(t.orderId, card);
        list.insertBefore(card.element, list.children[i] ?? null);
      });
    }
    const waiting = tickets.filter((t) => t.status === 'NEW').length;
    const text = waiting === 0 ? 'Nothing waiting for an answer' : waiting === 1 ? '1 order needs an answer' : `${waiting} orders need an answer`;
    if (summary.textContent !== text) summary.textContent = text; // or a screen reader would repeat it
    tick();
  }

  await load();
  if (location.hash === '#/board') {
    let ticks = 0;
    every(1, () => (++ticks % 2 ? tick() : load().catch(tick)));
  }
  return [header(), h('main', { class: 'wide stack' }, h('div', {}, h('h1', {}, restaurant.name), summary), columns)];
}

async function drive() {
  if (!isDriver()) return [header(), h('main', { class: 'narrow' }, h('h1', {}, 'This page is for drivers'))];
  return [header(), h('main', { class: 'narrow stack' }, await driverPage(me, every))];
}

async function stuck() {
  if (!isAdmin()) return [header(), h('main', { class: 'narrow' }, h('h1', {}, 'This page is for admins'))];
  return [header(), await stuckPage(every)];
}

async function menuEditor() {
  const [restaurant] = await api('GET', '/restaurants/mine');
  if (!restaurant) return [header(), h('main', { class: 'narrow' }, h('h1', {}, 'You have no restaurant yet'))];
  const path = `/restaurants/${restaurant.id}/menu`;
  const { items } = await api('GET', path);
  const body = h('tbody');
  const rows = [];

  function addRow(item) {
    const label = item?.name ?? 'new dish';
    const input = (name, value, props) => h('input', { 'aria-label': `${name} of ${label}`, value, ...props });
    const fields = {
      name: input('Name', item?.name ?? '', { maxlength: 120 }),
      description: input('Description', item?.description ?? '', { maxlength: 500 }),
      price: input('Price', item ? item.price.toLocaleString('en-US') : '', { inputmode: 'numeric', class: 'price' }),
      available: h('input', { type: 'checkbox', 'aria-label': `${label} is on sale`, checked: item?.available ?? true }),
    };
    const entry = { item, fields };
    const remove = h('button', { class: 'remove', 'aria-label': `Remove ${label}`, onclick: async () => {
      if (item && remove.textContent === 'Remove') {
        remove.textContent = 'Really remove?';
        return;
      }
      try {
        if (entry.item) await api('DELETE', `${path}/items/${entry.item.id}`);
        rows.splice(rows.indexOf(entry), 1);
        tr.remove();
      } catch (e) {
        say(e.message);
      }
    } }, 'Remove');
    const tr = h('tr', {}, Object.values(fields).map((f) => h('td', {}, f)), h('td', {}, remove));
    rows.push(entry);
    body.append(tr);
    return fields;
  }
  items.forEach(addRow);

  async function save(event) {
    const button = event.currentTarget;
    button.disabled = true;
    let current = '';
    try {
      // Check everything before sending anything.
      const wanted = rows.map(({ fields }) => {
        const name = fields.name.value.trim();
        if (!name) {
          fields.name.focus();
          throw new Error('Every dish needs a name.');
        }
        // 65000, 65,000 and 65.000 are the same price. 0.5 is a mistake.
        if (!/^(\d+|\d{1,3}([.,\s]\d{3})+)$/.test(fields.price.value.trim())) {
          fields.price.focus();
          throw new Error(`The price of ${name} must be a whole number of đồng.`);
        }
        return { name, description: fields.description.value.trim(), price: Number(fields.price.value.replace(/\D/g, '')), available: fields.available.checked };
      });
      for (const [i, entry] of rows.entries()) {
        const now = wanted[i];
        current = `${now.name}: `;
        if (!entry.item) entry.item = await api('POST', `${path}/items`, now);
        else {
          const changed = Object.fromEntries(Object.entries(now).filter(([key, value]) => entry.item[key] !== value));
          if (Object.keys(changed).length) entry.item = await api('PATCH', `${path}/items/${entry.item.id}`, changed);
        }
      }
      say('Changes saved.');
    } catch (e) {
      say(current + e.message);
    } finally {
      button.disabled = false;
    }
  }

  return [header(), h('main', { class: 'wide stack' },
    h('div', {}, h('h1', {}, restaurant.name), h('p', { class: 'quiet' }, 'New prices apply to new orders only.')),
    h('div', { class: 'scroll' }, h('table', {},
      h('thead', {}, h('tr', {}, ['Dish', 'Description', 'Price (₫)', 'On sale', ''].map((t) => h('th', { scope: 'col' }, t)))), body)),
    h('div', { class: 'actions' },
      h('button', { class: 'outline', onclick: () => addRow().name.focus() }, 'Add a dish'),
      h('button', { class: 'primary', onclick: save }, 'Save changes')))];
}

const row = (label, amount) => h('div', { class: 'row' }, h('span', {}, label), h('span', {}, money(amount)));

const sums = (food, delivery, label) => h('div', { class: 'sums' },
  row('Food', food), row('Delivery', delivery), h('div', { class: 'row total' }, h('span', {}, label), h('span', {}, money(food + delivery))));

const COLOURS = ['#FFD879', '#C9E4CF', '#F6BFA6', '#BFD9EE', '#D8E8B8', '#E6D5EF'];
/** Dishes have no photos yet, so each gets the same bowl on its own colour. */
function picture(i) {
  const box = h('div', { class: 'picture', 'aria-hidden': 'true' });
  box.style.background = COLOURS[i % COLOURS.length];
  box.innerHTML = '<svg viewBox="0 0 240 150"><path d="M58 74h124a62 62 0 0 1-124 0z" fill="#fff"/><rect x="50" y="66" width="140" height="11" rx="5.5" fill="#4A1942"/><path d="M98 50q-9-10 0-20t0-20M122 50q-9-10 0-20t0-20M146 50q-9-10 0-20t0-20" fill="none" stroke="#fff" stroke-width="5" stroke-linecap="round"/></svg>';
  return box;
}

const back = await finishLogin().catch(() => {
  say('We couldn’t log you in. Please try again.');
  return null;
});
if (isLoggedIn()) {
  me = await api('GET', '/me').catch(() => null);
  if (isOwner() && (back === '#/' || back === '')) history.replaceState(null, '', '#/board');
  if (isDriver() && (back === '#/' || back === '')) history.replaceState(null, '', '#/drive');
}
window.addEventListener('hashchange', async () => {
  document.getElementById('message').className = '';
  const text = sayAfterMove;
  sayAfterMove = null;
  await show();
  if (text) say(text);
});
show();
