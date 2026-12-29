import { finishLogin, isLoggedIn, login, logout } from './auth.js';
import { basket } from './basket.js';
import { api, h, money, say } from './lib.js';

const app = document.getElementById('app');
let me = null;
let sayAfterMove = null; // a message that belongs on the next page

const isOwner = () => me?.roles.includes('RESTAURANT');

const routes = [
  [/^#\/$/, home],
  [/^#\/restaurants\/([\w-]+)$/, menuPage],
  [/^#\/checkout$/, checkout],
  [/^#\/orders$/, orderList],
  [/^#\/orders\/([\w-]+)$/, orderPage],
  [/^#\/my-menu$/, menuEditor],
];

async function show() {
  const hash = location.hash || '#/';
  const [, page, match] = routes.map(([pattern, p]) => [pattern, p, hash.match(pattern)]).find((r) => r[2]) ?? [null, home, []];
  document.body.className = page === menuEditor ? 'kitchen' : '';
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
      isOwner() && h('a', { href: '#/my-menu' }, 'Edit menu'),
      me && !isOwner() && h('a', { href: '#/orders' }, 'My orders'),
      me && h('span', {}, me.name),
      me ? h('button', { class: 'link', onclick: logout }, 'Log out') : h('button', { class: 'link', onclick: login }, 'Log in'))));
}

async function home() {
  const restaurants = await api('GET', '/restaurants');
  return [header(), h('main', { class: 'wide stack' },
    h('h1', {}, 'Who’s cooking tonight?'),
    h('div', { class: 'cards' }, restaurants.map((r, i) =>
      h('a', { class: 'card', href: `#/restaurants/${r.id}` }, picture(i),
        h('div', { class: 'card-body' }, h('h2', {}, r.name), h('p', { class: 'quiet' }, r.description))))))];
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
            h('button', { class: 'soft', 'aria-label': `Add ${item.name}`, onclick: () => change(item, 1) }, 'Add'))))))),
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
  const button = h('button', { class: 'primary' }, `Place order for ${money(total)}`);

  async function place(event) {
    event.preventDefault();
    if (!address.value.trim()) {
      address.value = '';
      address.reportValidity();
      return;
    }
    button.disabled = true;
    try {
      const order = await api('POST', '/orders', {
        restaurantId, items: lines.map((l) => ({ menuItemId: l.id, quantity: l.quantity })),
        deliveryAddress: address.value, driverNote: note.value, expectedTotal: total,
      }, { 'Idempotency-Key': key });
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
      h('div', {}, h('h1', {}, 'Where should we bring it?'),
        h('p', { class: 'quiet' }, 'Card payment is not built yet, so nothing is charged.')),
      h('div', { class: 'panel stack' }, h('h2', {}, 'Deliver to'),
        h('label', { for: 'address' }, 'Address'), address,
        h('label', { for: 'note' }, 'Note for the driver (optional)'), note)),
    h('aside', { class: 'panel stack', 'aria-label': 'Order summary' }, h('h2', {}, restaurantName),
      lines.map((l) => row(`${l.quantity} × ${l.name}`, l.price * l.quantity)),
      sums(basket.food(), deliveryFee, 'Total'), button)))];
}

const STATUS = {
  PENDING_PAYMENT: ['We have your order', 'Next is holding the money on your card. That step is not built yet, so the order waits here.', 0],
  WAITING_RESTAURANT: ['Waiting for the restaurant', 'They have 5 minutes to accept.', 1],
  FINDING_DRIVER: ['Finding you a driver', 'The restaurant said yes. We’re offering the delivery to the nearest drivers.', 2],
  CONFIRMED: ['Your food is being cooked', 'Your driver will collect it when it’s ready.', 3],
  DELIVERED: ['Enjoy your meal', 'Your order was delivered.', 6],
  CANCELLING: ['Cancelling your order', 'We’re releasing the hold on your card.', -1],
  CANCELLED: ['Order cancelled', 'You were not charged.', -1],
};
const STEPS = ['Money held', 'Restaurant’s answer', 'Driver, then payment', 'Cooking', 'On the way to you', 'Delivered'];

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
        h('div', { class: 'quiet' }, `${new Date(o.placedAt).toLocaleString()} · ${STATUS[o.status][0]}`)),
      h('strong', {}, money(o.total)))))];
}

async function orderPage(id) {
  const order = await api('GET', `/orders/${id}`);
  const [title, detail, at] = STATUS[order.status];
  return [header(), h('main', { class: 'narrow' }, h('div', { class: 'panel stack' },
    h('div', {}, h('p', { class: 'quiet' }, `Order ${order.number}`), h('h1', {}, title), h('p', { class: 'quiet' }, detail)),
    at >= 0 && h('ol', { class: 'steps' }, STEPS.map((label, i) =>
      h('li', { class: i < at ? 'done' : i === at ? 'now' : '', 'aria-current': i === at && 'step' }, label))),
    h('hr'), h('h2', {}, order.restaurantName),
    order.items.map((i) => row(`${i.quantity} × ${i.name}`, i.lineTotal)),
    sums(order.foodTotal, order.deliveryFee, 'Total'),
    h('p', { class: 'quiet' }, `To ${order.deliveryAddress}${order.driverNote ? `. ${order.driverNote}` : ''}`)))];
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
  if (isOwner() && (back === '#/' || back === '')) history.replaceState(null, '', '#/my-menu');
}
window.addEventListener('hashchange', async () => {
  document.getElementById('message').className = '';
  const text = sayAfterMove;
  sayAfterMove = null;
  await show();
  if (text) say(text);
});
show();
