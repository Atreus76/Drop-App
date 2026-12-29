import { token } from './auth.js';

const NOTHING_TO_FOLLOW = 4404;

/**
 * Follows the driver of an order. Connects again by itself after every interruption, also when the login token runs
 * out, until stop() is called or the delivery ends.
 *
 * @param onPosition gets {lat, lng, at}
 * @param onState gets true when connected and false when the connection is lost
 */
export function follow(orderId, onPosition, onState) {
  let socket = null;
  let stopped = false;
  let wait = 1000;
  let timer;

  async function connect() {
    const access = await token().catch(() => null);
    if (stopped) return;
    if (!access) {
      again();
      return;
    }
    socket = new WebSocket(`${location.origin.replace(/^http/, 'ws')}/api/tracking/orders/${orderId}/live`);
    socket.onopen = () => socket.send(JSON.stringify({ token: access }));
    socket.onmessage = (event) => {
      wait = 1000;
      onState(true);
      onPosition(JSON.parse(event.data));
    };
    socket.onclose = (event) => {
      if (stopped || event.code === 1000) return;
      // Right after the charge, tracking-service may not have heard of the order yet. That is no interruption.
      if (event.code !== NOTHING_TO_FOLLOW) onState(false);
      again();
    };
  }

  function again() {
    timer = setTimeout(connect, wait);
    wait = Math.min(wait * 2, 10_000);
  }

  connect();
  return {
    stop() {
      stopped = true;
      clearTimeout(timer);
      socket?.close();
    },
  };
}
