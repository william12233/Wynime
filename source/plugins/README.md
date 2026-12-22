# Wynime source plugins

這個公開倉庫提供 Wynime 的可執行影片來源套件。每個站點都是獨立的外掛 JAR，透過 Wynime 的 `plugin-api` 在執行時載入；站點搜尋、番劇詳情、分集頁與短期媒體地址都在使用時重新取得。

## 設計約束

- 套件只使用站點目前公開頁面與正常公開播放服務。
- 不保存固定影片直連，不使用任意第三方解析器，不繞過 DRM、驗證碼、Cloudflare 或登入限制。
- 外掛回傳的媒體地址是短期結果；穩定識別由站點 ID、來源線與分集 ID 組成。
- 只能載入 `https` 的倉庫 manifest/artifact URL；每個 artifact 都以 SHA-256 驗證。

## 建置

```powershell
./gradlew :source:plugins:test :source:plugins:packageAllPlugins :source:plugins:packageAndroidPlugins
```

JAR 會輸出到 `build/plugins/`，並同步寫入主專案的 `source/plugins/artifacts/`。插件透過主專案內的 `:source:plugin-api` 編譯，不複製或發行獨立的 API JAR。

Android artifact 使用 Android SDK Build Tools `37.0.0` 的 D8 建置，只含供 `DexClassLoader` 載入的 `classes.dex`。桌面 artifact 保留 JVM class。

`index.json` 與各 `manifests/*.json` 是公開倉庫的機器可讀索引，更新 artifact 後必須同步更新 SHA-256。App 不會把這些 manifest 或 JAR 打包進安裝檔；新安裝與更新都從遠端倉庫下載並驗證。

插件 API 第 4 版為純新增（browse/catalog、`mature` 標記、封面 transform），既有插件維持宣告第 3 版、不需改版；使用第 4 版功能的插件宣告 4，索引項目與 manifest 各自帶 `pluginApiVersion` 與 `mature` 欄位，商店依模式與 API 版本過濾。

每個插件版本由 `versions/<id>.properties` 獨立管理；App 版本更新不會自動替換插件版本。版本常數只會編譯進對應插件的 artifact，不會由共用 runtime 映射決定。正式 artifact 使用 `source-plugin-<id>-v<version>` 的 immutable Git tag，與 App release tag 分離；官方索引只提供每個插件的最新版，App 不內置任何來源插件。

版本號依該插件的程式碼修訂次數計算；修訂次數包含插件專屬程式碼，以及該插件實際打包的共用 `SitePluginBase` 程式碼。正式 artifact 使用 `source-plugin-<id>-v<version>` 的 immutable Git tag，App 只讀取遠端索引並下載對應平台 artifact；插件使用 `1.<修訂次數>.0`：

| ID | 程式碼修訂次數 | 版本 |
| --- | ---: | --- |
| `next` | 10 | `1.10.0` |
| `girigiri` | 11 | `1.11.0` |
| `2rk` | 11 | `1.11.0` |
| `bfzy` | 4 | `1.4.0` |
| `dmbus` | 9 | `1.9.0` |
| `dyttzy` | 7 | `1.7.0` |
| `baimao` | 6 | `1.6.0` |
| `akianime` | 5 | `1.5.0` |
| `mxdm` | 4 | `1.4.0` |
| `huangguo` | 3 | `1.3.0` |

## 目前來源與人工煙霧測試

| ID | 網站 | 搜尋規則 | 驗證要求 |
| --- | --- | --- | --- |
| `next` | [Xifan Next](https://next.xifanacg.com/) | `re0` | 播放一集、下載一集後刪除 |
| `girigiri` | [Girigiri Love](https://ani.girigirilove.com/) | `re0` | 播放一集、下載一集後刪除 |
| `2rk` | [2RK](https://www.2rk.cc/) | `关于我转生变成史莱姆这档事` | 播放一集、下載一集後刪除 |
| `dmbus` | [DMBUS](https://dmbus.cc/) | `re0` | 播放一集、下載一集後刪除 |
| `dyttzy` | [電影天堂](https://caiji.dyttzyapi.com/) | `哪吒之魔童鬧海` | 只使用 `dyttm3u8` 直接 HLS；播放一集、下載一集後刪除 |
| `baimao` | [白猫動漫](https://www.bmddm.com/) | `新网球王子` | 只顯示首集探測可播放的線路 |
| `akianime` | [AkiAnime](https://www.akianime.cc/) | `新网球王子 U-17 世界杯 半决赛` | 公開 HLS 優先，其他線路由站方播放器處理 |
| `mxdm` | [MX動漫](https://www.dcc3.com/) | `黑子的篮球第二季` | 播放頁由站方播放器處理 |
| `bfzy` | [暴風資源](https://bfzy.tv/) | `遮天动画版` | 由站方 API 取得 `bfzym3u8` HLS；播放一集、下載一集後刪除 |
| `huangguo` | [黃果](https://huangguoai.com/) | 站內任一作品名 | `mature: true`、插件 API 第 4 版，只在第二模式顯示；首頁分區/分類/搜尋/詳情/播放，封面 AES-128-CBC 宣告解密；鏡像線路未實作，固定主站 |

線路名稱直接使用網站回傳的初始名稱。煙霧測試只驗證站點正常提供的媒體請求；遇到 TLS 憑證錯誤、破損 playlist、網盤或圖片偽裝串流時，必須記錄為未通過，不能用繞過驗證或替換第三方來源冒充成功。電影天堂只接受 API 回傳的 `dyttm3u8` 直接 HLS，`dytt` 分享網址與 `vod_down_url` 不作為播放或下載來源。

詳細的 host-side 驗證紀錄位於 Wynime 的 `docs/source-plugins/common-smoke-test.md`。
