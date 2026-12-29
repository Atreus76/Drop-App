import { h } from './lib.js';

const W = 860;
const H = 640;
const EDGE = 110; // room for the labels
const KM = 111.2; // per degree of latitude

const svg = (tag, props = {}, ...children) => {
  const element = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [name, value] of Object.entries(props)) element.setAttribute(name, value);
  element.append(...children);
  return element;
};

export function kilometres(a, b) {
  return Math.hypot((a.lat - b.lat) * KM, (a.lng - b.lng) * KM * Math.cos(a.lat * Math.PI / 180));
}

/**
 * A small map: the restaurant, the customer and the driver in their true positions to each other. The streets are only
 * a pattern, because real maps are not part of this project.
 */
export function liveMap(order) {
  const { pickup, dropoff } = order;
  const streets = svg('g', { stroke: '#fff', fill: 'none' });
  const way = svg('path', { class: 'way', fill: 'none' });
  const shop = pin('#4A1942', order.restaurantName, 'M-8-11v8a5 5 0 0 0 5 5v10M-3-11v7M8-11c-5 3-5 11 0 13v10');
  const home = pin('#21131F', 'You', 'M-11 0L0-10 11 0M-8-2V10H8V-2');
  const rider = svg('g', { class: 'rider' }, svg('circle', { r: 40, fill: '#FFB81C', 'fill-opacity': .3 }), svg('circle', { r: 27, fill: '#FFB81C', stroke: '#fff', 'stroke-width': 4 }),
    svg('path', { d: 'M-14 7a5 5 0 1 0 10 0a5 5 0 1 0-10 0M5 7a5 5 0 1 0 10 0a5 5 0 1 0-10 0M-4 7H5L8-8H3M-13 0h9l3 7', fill: 'none', stroke: '#21131F', 'stroke-width': 2.6, 'stroke-linecap': 'round', 'stroke-linejoin': 'round' }));
  const riderLabel = svg('text', { y: 62 });
  rider.append(riderLabel);
  const picture = svg('svg', { viewBox: `0 0 ${W} ${H}`, role: 'img', preserveAspectRatio: 'xMidYMid meet' }, streets, way, shop, home);
  const note = h('p', { class: 'map-note', role: 'status' });
  const element = h('section', { class: 'map', 'aria-label': 'Map' }, picture, note);

  let view;
  let driver = null;
  let before = null; // where the marker still is while it glides to the new position
  let current = order;

  function fit(points) {
    const lats = points.map((p) => p.lat);
    const lngs = points.map((p) => p.lng);
    const middle = { lat: (Math.min(...lats) + Math.max(...lats)) / 2, lng: (Math.min(...lngs) + Math.max(...lngs)) / 2 };
    const perLng = KM * Math.cos(middle.lat * Math.PI / 180);
    const wide = (Math.max(...lngs) - Math.min(...lngs)) * perLng;
    const high = (Math.max(...lats) - Math.min(...lats)) * KM;
    view = { middle, perLng, scale: Math.min((W - 2 * EDGE) / Math.max(wide, .4), (H - 2 * EDGE) / Math.max(high, .4)) };
    const lines = [];
    const step = view.scale * (view.scale > 400 ? .2 : view.scale > 150 ? .5 : 1);
    for (let i = -12; i <= 12; i++) {
      const wideStreet = i % 3 === 0 ? 18 : 8;
      lines.push(svg('path', { d: `M${W / 2 + i * step} 0V${H}M0 ${H / 2 + i * step}H${W}`, 'stroke-width': wideStreet }));
    }
    streets.replaceChildren(...lines);
    place(shop, pickup);
    place(home, dropoff);
  }

  const at = (p) => [W / 2 + (p.lng - view.middle.lng) * view.perLng * view.scale, H / 2 - (p.lat - view.middle.lat) * KM * view.scale];
  const place = (thing, p) => { const [x, y] = at(p); thing.style.transform = `translate(${x}px, ${y}px)`; };
  const inside = (p) => { const [x, y] = at(p); return x > 50 && x < W - 50 && y > 50 && y < H - 80; };

  function draw() {
    const target = current.pickedUpAt ? dropoff : pickup;
    const [a, b] = [at(before ?? driver ?? pickup), at(driver ? target : dropoff)];
    way.setAttribute('d', `M${a}L${b}`);
    let label = 'Map: the restaurant and your address';
    if (driver) {
      const km = kilometres(driver, target).toFixed(1);
      riderLabel.textContent = current.pickedUpAt ? `${current.driverName}, ${km} km away` : current.driverName;
      label = `Map: ${current.driverName} is ${km} km from ${current.pickedUpAt ? 'you' : 'the restaurant'}`;
    }
    picture.setAttribute('aria-label', label);
  }

  fit([pickup, dropoff]);
  draw();

  return {
    element,
    update(o) {
      current = o;
      draw();
    },
    /** @param p the driver's position, or null to take the driver off the map */
    move(p) {
      const isNew = !driver && p;
      before = driver;
      driver = p;
      if (!p) rider.remove();
      else {
        if (!inside(p)) fit([pickup, dropoff, p]);
        place(rider, p);
        if (isNew) picture.append(rider);
      }
      draw();
    },
    say(text) {
      if (note.textContent !== text) note.textContent = text;
    },
  };
}

function pin(colour, name, icon) {
  return svg('g', {}, svg('circle', { r: 24, fill: colour }),
    svg('path', { d: icon, fill: 'none', stroke: '#fff', 'stroke-width': 2.6, 'stroke-linecap': 'round', 'stroke-linejoin': 'round' }),
    Object.assign(svg('text', { y: 50 }), { textContent: name }));
}
