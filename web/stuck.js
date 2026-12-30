import { api, h, say } from './lib.js';

const STUCK_AT = {
  PENDING_PAYMENT: 'Holding the money', WAITING_RESTAURANT: 'Waiting for the restaurant', FINDING_DRIVER: 'Finding a driver', CHARGING: 'Charging the card',
};
const UNDOING = { DRIVER: 'Cancelling: freeing the driver', TICKET: 'Cancelling: telling the kitchen', HOLD: 'Cancelling: releasing the money' };
const MONEY = { NONE: 'No card yet', HOLDING: 'Being held', DECLINED: 'Declined', HELD: 'On hold', CHARGED: 'Charged', RELEASED: 'Released' };

function step(order) {
  if (order.status === 'CANCELLING') return UNDOING[order.undoing];
  if (order.status === 'CONFIRMED') return { NOT_COLLECTED: 'Cooking', NOT_DELIVERED: 'On the way' }[order.why.code] ?? 'Telling the kitchen';
  return STUCK_AT[order.status];
}

function since(moment) {
  const minutes = Math.floor((Date.now() - new Date(moment)) / 60_000);
  return minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

/**
 * The admin's page: orders that wait longer than their step allows.
 *
 * @param every starts a repeated task that ends when the user leaves this page
 */
export async function stuckPage(every) {
  const title = h('h1');
  const text = h('p', { class: 'quiet' });
  const checked = h('p', { class: 'quiet' });
  const place = h('div');
  let shown = '';

  async function sendAgain(order, button) {
    button.disabled = true;
    try {
      await api('POST', `/admin/orders/${order.orderId}/resend`);
      say(`Sent the message of order ${order.number} again.`);
    } catch (e) {
      say(e.message);
    }
    button.disabled = false;
    await update();
  }

  const line = (o) => {
    const button = o.canResend && h('button', { class: 'soft', 'aria-label': `Send the message of order ${o.number} again` }, 'Send message again');
    if (button) button.addEventListener('click', () => sendAgain(o, button));
    return h('tr', {},
      h('td', {}, `${o.number}`, h('div', { class: 'quiet' }, o.restaurantName)), h('td', {}, step(o)), h('td', {}, since(o.waitingSince)),
      h('td', {}, o.why.text), h('td', {}, MONEY[o.paymentState]), h('td', {}, button));
  };

  async function update() {
    draw(await api('GET', '/admin/orders/stuck'));
  }

  function draw(orders) {
    checked.textContent = `Checked at ${new Date().toLocaleTimeString()}`;
    // Drawn again only when something changed, or a press on a button could be lost.
    const now = JSON.stringify(orders.map((o) => [o, since(o.waitingSince)]));
    if (now === shown) return;
    shown = now;
    title.textContent = orders.length === 0 ? 'No order is stuck' : orders.length === 1 ? '1 order is stuck'
      : `${orders.length === 100 ? '100 or more' : orders.length} orders are stuck`;
    text.textContent = orders.length === 0 ? 'Every order is moving normally.'
      : `${orders.length === 1 ? 'It has' : 'These have'} waited longer than ${orders.length === 1 ? 'its' : 'their'} step allows. The rest are moving normally.`;
    place.replaceChildren(...(orders.length === 0 ? [] : [h('div', { class: 'scroll', tabindex: 0, role: 'region', 'aria-label': 'Stuck orders' },
      h('table', { class: 'stuck' },
        h('thead', {}, h('tr', {}, ['Order', 'Stuck at', 'Waiting', 'Why', 'Customer’s money'].map((c) => h('th', { scope: 'col' }, c)),
          h('th', { scope: 'col' }, h('span', { class: 'unseen' }, 'Action')))),
        h('tbody', {}, orders.map(line))))]));
  }

  await update();
  every(5, () => update().catch(() => {
    checked.textContent = 'We can’t reach order-service right now. This list may be old.';
  }));
  return h('main', { class: 'wide stack' }, h('div', { role: 'status' }, title, text), place, checked);
}
