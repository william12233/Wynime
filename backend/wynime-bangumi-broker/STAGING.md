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

Build the Android staging client with `./gradlew :app:android:assembleDefaultDebug -Pwynime.staging=true`. The debug client reads the public Google web client ID from the build environment variable `WYNIME_STAGING_GOOGLE_CLIENT_ID`. Register the staging HTTPS App Link from the Wrangler configuration as the Google redirect URI. Google login remains disabled without a client ID. The staging app uses separate data stores and a separate Room database on the preview installation. Store the client secret only in the staging Worker. Check App Link verification on the phone before starting Google sign-in.
