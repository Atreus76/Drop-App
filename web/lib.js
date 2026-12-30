import { login, token } from './auth.js';

/** Builds an element. Text is always set as text, never as HTML, so data cannot inject a script. */
export function h(tag, props = {}, ...children) {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(props)) {
    if (value === undefined || value === null || value === false) continue;
    if (name.startsWith('on')) element.addEventListener(name.slice(2), value);
    else element.setAttribute(name, value === true ? '' : value);
  }
  element.append(...children.flat().filter((c) => c !== null && c !== undefined && c !== false));
  return element;
}

export const money = (amount) => amount.toLocaleString('en-US') + ' ₫';

export class ApiError extends Error {
  constructor(status, problem) {
    super(problem?.detail ?? 'Something went wrong. Please try again.');
    this.status = status;
    this.code = problem?.code;
    this.problem = problem;
  }
}

export async function api(method, path, body, headers = {}) {
  const access = await token();
  if (access) headers.Authorization = `Bearer ${access}`;
  if (body) headers['Content-Type'] = 'application/json';
  let reply;
  try {
    reply = await fetch(`/api${path}`, { method, headers, body: body && JSON.stringify(body) });
  } catch {
    throw new ApiError(0, { detail: 'We can’t reach Mâm. Check your connection and try again.' });
  }
  if (reply.status === 401) {
    await login();
    return new Promise(() => {}); // the browser is leaving this page
  }
  if (!reply.ok) {
    const problem = await reply.json().catch(() => null);
    throw new ApiError(reply.status, problem ?? (reply.status === 403 ? { detail: 'Your account can’t do this.' } : null));
  }
  const text = await reply.text();
  return text ? JSON.parse(text) : null;
}

let hide;
export function say(text) {
  const box = document.getElementById('message');
  box.textContent = text;
  box.className = 'shown';
  clearTimeout(hide);
  hide = setTimeout(() => { box.className = ''; }, 6000);
}
