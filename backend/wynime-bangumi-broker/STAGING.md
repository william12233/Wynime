# Isolated account broker staging

Use `wrangler.staging.jsonc` for `wynime-bangumi-broker-staging` only. Both Durable Object bindings resolve within the staging Worker and have independent SQLite storage. The production Worker configuration and its migration history are independent.

Local checks:

```sh
npm ci
npm run typecheck
npm test
npx wrangler deploy --config wrangler.staging.jsonc --dry-run
```

For an approved staging deployment, first confirm the Cloudflare account and target worker name. After deployment, GET `/healthz`; expect `environment: "staging"`. Check `/.well-known/assetlinks.json` for only `com.wynime.app.debug2` and the preview fingerprint.

Use test identities, a separate staging `SESSION_ENCRYPTION_KEY`, and separate OAuth clients. Store the OAuth secrets as Worker Secrets and use the staging HTTPS callback for Bangumi. Do not reuse or copy production secrets or data. Real Android OAuth also requires a preview client configured for the staging broker and its preview-only return scheme; the Worker smoke check alone does not verify app login. The unconfigured staging Worker does not process authenticated account operations.

Run `npm run smoke:staging` after `npm ci` to exercise the staging configuration and SQLite Durable Objects locally. The test uses ephemeral storage, a random encryption key and mocked Google responses. It verifies the preview package, account login, conflicting and repeated collection writes, device revocation and account deletion.

Build the Android staging client with `./gradlew :app:android:assembleDefaultDebug -Pwynime.staging=true`. The debug client optionally reads the public Google web client ID from the build environment variable `WYNIME_STAGING_GOOGLE_CLIENT_ID`. Register the staging HTTPS App Link from the Wrangler configuration as the Google redirect URI. Without a build-time ID, staging opens the Worker Google authorization route. It uses the configured web client ID and a fixed staging callback. The staging app uses separate data stores and a separate Room database on the preview installation. Store the client secret only in the staging Worker. Check App Link verification on the phone before starting Google sign-in.

### Check and initialize staging OAuth

With Node 24.5+ and an authenticated Wrangler, run `npm run oauth:staging` here. It checks the live staging health, preview App Links and secret names. Exit 2 indicates absent OAuth settings. To initialize missing names only, supply the corresponding staging-only environment variables through a secure secret manager and run `npm run oauth:staging -- --apply`.

- `WYNIME_STAGING_GOOGLE_CLIENT_ID` (same web client ID as the preview build)
- `WYNIME_STAGING_GOOGLE_CLIENT_SECRET`
- `WYNIME_STAGING_BANGUMI_CLIENT_ID`
- `WYNIME_STAGING_BANGUMI_CLIENT_SECRET`

The script sends missing values to Wrangler on stdin. Avoid concurrent updates during initialization. A successful check verifies presence only. Use test accounts to verify provider redirects and login afterward.
