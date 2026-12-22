# Broker 網域設定

目前 broker 跑在個人 Cloudflare Workers 子網域
（`wynime-bangumi-broker.wzhou785.workers.dev`，staging 為
`wynime-bangumi-broker-staging.wzhou785.workers.dev`）。
換成自有網域需要 Chou 提供網域並完成 Cloudflare 綁定，程式端只改常數。

## 程式端設定點（集中三處）

1. `app/shared/app-data/.../data/network/WynimeCloudClient.kt`
   companion 的 `PRODUCTION_BROKER_HOST` / `STAGING_BROKER_HOST`。
2. 根目錄 `gradle.properties` 的 `wynime.broker.host` /
   `wynime.broker.staging.host`（Android app-link / BuildConfig 用）。
3. `cloud-client` 生成碼 `ApiClient.BASE_URL`：由
   `backend/wynime-bangumi-broker/openapi.json` 的 servers 產生，
   改 openapi 後跑 `:cloud-client:generateOpenApiForWynimeCloud` 重新生成，
   不要手改 gen/。

## Chou 需要做的綁定步驟（提供自有網域後）

1. 網域加入 Cloudflare（或既有 zone 下新增子網域，例 `broker.<你的網域>`）。
2. Cloudflare Dashboard → Workers & Pages → `wynime-bangumi-broker`
   → Settings → Domains & Routes → Add Custom Domain，填該子網域；
   staging Worker 同理綁 `broker-staging.<你的網域>`。
3. 等 DNS/憑證生效後，用 `https://broker.<你的網域>/healthz` 確認回 200。
4. 把新網域給 Muse，改上面三處設定點並發一版驗證登入/同步；
   舊 workers.dev 網域先保留並行，確認新版普及後再移除。
5. 注意：Android app-link（`.well-known/assetlinks.json`）要同步部署到新網域，
   OAuth redirect 若有登記網域也要一併更新。
