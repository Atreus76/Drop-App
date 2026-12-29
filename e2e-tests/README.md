# End-to-end tests

They call the running platform through the gateway. The cases are listed in [TEST_CASES.md](TEST_CASES.md).

Start the platform from the repository root, then:

```
cd e2e-tests
mvn test                                  # everything
mvn test -Dtest='Phase0*'                 # one phase
mvn test -DexcludedGroups=outage          # leave the containers alone (the others kill and restart them)
```

The web pages are tested in a real browser:

```
cd e2e-tests/web
npm install && npx playwright install chromium
npm test
```

Addresses, users, paths and field names are all in `Api.java`.
Set `GATEWAY_URL`, `KEYCLOAK_URL`, `KEYCLOAK_REALM`, `KEYCLOAK_CLIENT` or `TEST_PASSWORD` to override the defaults.
