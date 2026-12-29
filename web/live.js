import { token } from './auth.js';

const NOTHING_TO_FOLLOW = 4404;
const TOO_QUIET = 12_000; // a driver reports every 3 seconds

/**
 * Follows the driver of an order. Connects again by itself after every interruption, also when the login token runs
 * out, until stop() is called or the delivery ends. A phone that loses its network often gets no sign of it, so a
 * connection on which nothing new arrives counts as interrupted too.
 *
 * @param onPosition gets {lat, lng, at}
 * @param onState gets true when a new position arrives and false when we lose sight of the driver
 */
export function follow(orderId, onPosition, onState) {
  let socket = null;
  let stopped = false;
  let wait = 1000;
  let timer;
  let newest = '';

  async function connect() {
    const access = await token().catch(() => null);
    if (stopped) return;
    if (!access) {
      again();
      return;
    }
    listen();
    socket = new WebSocket(`${location.origin.replace(/^http/, 'ws')}/api/tracking/orders/${orderId}/live`);
    socket.onopen = () => socket.send(JSON.stringify({ token: access }));
    socket.onmessage = (event) => {
      const position = JSON.parse(event.data);
      onPosition(position);
      // After a new connection, the first one can be the last one we know: the driver may be the silent one.
      if (position.at === newest) return;
      newest = position.at;
      wait = 1000;
      onState(true);
      listen();
    };
    socket.onclose = (event) => {
      if (stopped || event.code === 1000) return;
      // Right after the charge, tracking-service may not have heard of the order yet. That is no interruption.
      if (event.code !== NOTHING_TO_FOLLOW) onState(false);
      again();
    };
  }

  function listen() {
    clearTimeout(timer);
    timer = setTimeout(() => {
      onState(false);
      hangUp();
      connect();
    }, TOO_QUIET);
  }

  /** Without waiting for the other side, which may never answer. */
  function hangUp() {
    if (!socket) return;
    socket.onopen = socket.onmessage = socket.onclose = null;
    socket.close();
    socket = null;
  }

  function again() {
    clearTimeout(timer);
    timer = setTimeout(connect, wait);
    wait = Math.min(wait * 2, 10_000);
  }

  connect();
  return {
    stop() {
      stopped = true;
      clearTimeout(timer);
      hangUp();
    },
  };
}
