import { api, h, say } from './lib.js';

const CENTRE = { lat: 21.0285, lng: 105.8542 }; // Hoàn Kiếm lake
const STEP_KM = 0.25; // per 3 seconds: as fast as the simulated drivers

/**
 * The driver's page. This is a demo without a map, so the position is made up: it starts in the city centre and
 * moves to wherever the job needs it. A real app would send the phone's GPS position here.
 *
 * @param every starts a repeated task that ends when the user leaves this page
 */
export async function driverPage(me, every) {
  const panel = h('div', { class: 'panel stack', 'aria-live': 'polite' });
  const clock = h('strong');
  let here = { ...CENTRE };
  let view = { status: 'OFFLINE', job: null };
  let shown = '';
  let arrived = false;

  const report = () => api('PUT', '/driver/location', here).catch((e) => {
    if (e.code === 'NOT_ONLINE') return { status: 'OFFLINE', job: null };
    throw e;
  });

  async function act(method, path, body) {
    try {
      await api(method, path, body);
    } catch (e) {
      say(e.message);
    }
    await update();
  }

  async function update() {
    const target = view.job?.status === 'ASSIGNED' ? view.job.pickup : view.job?.status === 'PICKED_UP' ? view.job.dropoff : null;
    if (target) arrived = moveTo(target);
    view = await report();
    draw();
  }

  function moveTo(target) {
    const km = distance(here, target);
    const part = km <= STEP_KM ? 1 : STEP_KM / km;
    here = { lat: here.lat + (target.lat - here.lat) * part, lng: here.lng + (target.lng - here.lng) * part };
    return part === 1;
  }

  function draw() {
    const { status, job } = view;
    tick();
    // Drawn again only when something changed, or a press on a button could be lost.
    const now = JSON.stringify([status, job?.orderId, job?.status, job?.foodReady, arrived]);
    if (now === shown) return;
    shown = now;
    panel.replaceChildren(...(job ? jobView(job) : status === 'OFFLINE' ? offlineView() : waitingView()).filter(Boolean));
  }

  function tick() {
    const ends = view.job?.status === 'OFFERED' && view.job.offerExpiresAt;
    clock.textContent = ends ? `${Math.max(0, Math.ceil((new Date(ends) - Date.now()) / 1000))} s left` : '';
  }

  const offlineView = () => [h('h1', {}, 'You’re offline'), h('p', { class: 'quiet' }, 'Go online to get delivery offers.'),
    h('button', { class: 'primary', onclick: () => act('PUT', '/driver/online', { name: me.name, location: here }) }, 'Go online')];

  const waitingView = () => [h('h1', {}, 'Waiting for an offer'), h('p', { class: 'quiet' }, 'Keep this page open. The nearest driver is asked first.'),
    h('button', { class: 'outline', onclick: () => act('POST', '/driver/offline') }, 'Go offline')];

  function jobView(job) {
    const path = `/driver/job/${job.orderId}`;
    const pressed = (what) => ({ onclick: () => { arrived = false; act('POST', `${path}/${what}`); } });
    const route = h('dl', { class: 'route' },
      h('dt', {}, 'Collect from'), h('dd', {}, job.restaurantName),
      h('dt', {}, 'Bring to'), h('dd', {}, job.deliveryAddress, job.driverNote && h('div', { class: 'quiet' }, job.driverNote)));
    const top = (title, text) => h('div', {}, h('p', { class: 'quiet' }, `Order ${job.orderNumber}`), h('h1', {}, title), h('p', { class: 'quiet' }, text));
    switch (job.status) {
      case 'OFFERED': return [h('div', { class: 'row' }, h('span', { class: 'quiet' }, 'New offer'), clock),
        top('Take this delivery?', `${distance(here, job.pickup).toFixed(1)} km to the restaurant, then ${distance(job.pickup, job.dropoff).toFixed(1)} km to the customer.`), route,
        h('div', { class: 'answers' }, h('button', { class: 'outline', ...pressed('decline') }, 'Decline'), h('button', { class: 'primary', ...pressed('accept') }, 'Accept'))];
      case 'ASSIGNED': return [top(job.foodReady ? 'The food is ready' : 'Go to the restaurant',
          !arrived ? 'You’re on your way to the restaurant.' : job.foodReady ? 'You’re at the restaurant.' : 'You’re here. The kitchen is still busy.'), route,
        arrived && job.foodReady && h('button', { class: 'primary', ...pressed('pickup') }, 'I have the food')];
      default: return [top('Bring the food', arrived ? 'You’re at the customer’s address.' : 'You’re on your way to the customer.'), route,
        arrived && h('button', { class: 'primary', ...pressed('deliver') }, 'Delivered')];
    }
  }

  view = await report();
  draw();
  let ticks = 0;
  every(1, () => {
    tick();
    if (++ticks % 3 === 0 && view.status !== 'OFFLINE') update().catch(() => {}); // the next one tries again
  });
  return panel;
}

function distance(a, b) {
  const north = (a.lat - b.lat) * 111.2;
  const east = (a.lng - b.lng) * 111.2 * Math.cos(a.lat * Math.PI / 180);
  return Math.hypot(north, east);
}
