// Login with Keycloak: OAuth2 authorization code flow with PKCE.
// 1. Make a random secret, send the user to Keycloak with only its hash.
// 2. Keycloak sends the user back with a code.
// 3. Swap code + secret for tokens. A stolen code is useless without the secret.
const REALM = 'http://localhost:8180/realms/drop/protocol/openid-connect';
const CLIENT = 'drop-web';
const HOME = location.origin + '/';

const load = (key) => JSON.parse(sessionStorage.getItem(key) ?? 'null');
const save = (key, value) => sessionStorage.setItem(key, JSON.stringify(value));

const base64url = (bytes) =>
  btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const random = () => base64url(crypto.getRandomValues(new Uint8Array(32)));

export async function login() {
  const attempt = { secret: random(), state: random(), returnTo: location.hash };
  save('login', attempt);
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(attempt.secret));
  location.assign(`${REALM}/auth?` + new URLSearchParams({
    client_id: CLIENT, response_type: 'code', scope: 'openid', redirect_uri: HOME, state: attempt.state,
    code_challenge: base64url(hash), code_challenge_method: 'S256',
  }));
}

/** Call once when the page opens. Returns the address to show after a login, or null. */
export async function finishLogin() {
  const answer = new URLSearchParams(location.search);
  if (!answer.has('state')) return null;
  const attempt = load('login');
  sessionStorage.removeItem('login');
  const back = attempt?.returnTo || '#/';
  history.replaceState(null, '', HOME + back);
  if (answer.has('code') && attempt?.state === answer.get('state')) {
    await requestTokens({ grant_type: 'authorization_code', code: answer.get('code'), redirect_uri: HOME, code_verifier: attempt.secret });
  }
  return back;
}

export const isLoggedIn = () => load('tokens') !== null;

export function logout() {
  const idToken = load('tokens')?.idToken;
  sessionStorage.clear();
  location.assign(`${REALM}/logout?` + new URLSearchParams({
    client_id: CLIENT, post_logout_redirect_uri: HOME, ...(idToken && { id_token_hint: idToken }),
  }));
}

/** A token that is valid for at least 20 more seconds, or null when the user has to log in again. */
export async function token() {
  const tokens = load('tokens');
  if (!tokens) return null;
  if (tokens.expiresAt - Date.now() > 20_000) return tokens.access;
  refreshing ??= requestTokens({ grant_type: 'refresh_token', refresh_token: tokens.refresh })
    .finally(() => { refreshing = null; });
  await refreshing;
  return load('tokens')?.access ?? null;
}
let refreshing = null;

async function requestTokens(form) {
  const reply = await fetch(`${REALM}/token`, { method: 'POST', body: new URLSearchParams({ client_id: CLIENT, ...form }) });
  if (!reply.ok) {
    sessionStorage.removeItem('tokens');
    return;
  }
  const t = await reply.json();
  save('tokens', { access: t.access_token, refresh: t.refresh_token, idToken: t.id_token, expiresAt: Date.now() + t.expires_in * 1000 });
}
