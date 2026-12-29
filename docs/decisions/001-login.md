# 1. Login: Keycloak, with the token held by the web page

**Chose:** the page logs in at Keycloak (authorization code flow with PKCE) and sends the token in a header. The gateway
checks it, and each service checks it again and decides what the user may do.

**Rejected:**
- *A login session in the gateway.* It keeps tokens away from JavaScript, which is safer against injected scripts, but the
  gateway would need shared session storage before it could run as two copies, and protection against forged requests.
- *Checking only in the gateway.* Anything that reached a service directly would be trusted.

**Costs:** a script injected into the page could read the token. The pages never build HTML from data, and tokens last
15 minutes.
