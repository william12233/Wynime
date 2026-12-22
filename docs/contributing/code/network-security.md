# 網路與更新安全

## Android cleartext

Android 版預設禁止 cleartext HTTP（`usesCleartextTraffic=false` 加
`network_security_config.xml`），唯一例外是 loopback（`127.0.0.1`、
`localhost`），供本機 HLS 播放 proxy 使用。

相容性影響（明說，不假裝無影響）：

- LAN 媒體伺服器（Jellyfin／Emby／Ikaros）若以 `http://` 連線，在 Android
  上會失敗；自架伺服器需要 HTTPS，例如經反向代理加上受信任憑證。
- 來源站以 `http://` 提供的串流在 Android 上會失敗；`https://` 串流不受影響。
- Windows 版不受 Android network security config 限制。

## 更新校驗

應用內更新以 GitHub release asset 的 `digest`（`sha256:<hex>`）與 `size`
校驗下載的 APK／Windows zip，fail-closed：

- digest 存在時，下載與重用既有檔案都必須 SHA-256 相符；不符的副本會刪除
  並試下一個下載 URL，全部不符則更新失敗。
- digest 缺失或格式錯誤時，拒絕應用內下載與安裝，提示使用者到 release
  頁面手動下載。
- 未校驗（`checked=false`）的檔案不會進入可安裝狀態。

## Deep link scheme

目前 scheme 為 `wynime://`（preview 為 `wynime-preview://`），legacy
`ani://`（preview `ani-preview://`）在過渡期同時註冊與接受：Android
manifest 兩者都註冊 subjects 與 bangumi-oauth-callback（google-oauth-callback
亦保留雙註冊），broker 白名單接受同 flavour 的兩個精確字串，預設 redirect
使用 `wynime://`。

## Log 脫敏

Log 出口統一遮罩 URL query、Authorization／Cookie 值、Bearer token 與
token 類 `key=value`：`utils/logging` 的 Logger 擴充函式先遮罩，Android
logback converter 與 desktop log4j2 `%replace` 再覆蓋第三方 logger 與
throwable 文字。Release build 的 root log 等級為 INFO，TRACE／DEBUG 只在
debug build。
