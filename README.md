<div align="center">

![Wynime](https://socialify.git.ci/william12233/Wynime/image?description=1&descriptionEditable=%E9%9B%86%E6%89%BE%E7%95%AA%E3%80%81%E8%BF%BD%E7%95%AA%E3%80%81%E7%9C%8B%E7%95%AA%E7%9A%84%E4%B8%80%E7%AB%99%E5%BC%8F%E5%BC%B9%E5%B9%95%E8%BF%BD%E7%95%AA%E5%B9%B3%E5%8F%B0&font=Jost&logo=https%3A%2F%2Fraw.githubusercontent.com%2Fwilliam12233%2FWynime%2Frefs%2Fheads%2Fmain%2F.github%2Fassets%2Flogo.png&name=1&owner=1&pattern=Plus&theme=Light)

| 正式版 | 測試版 |
|---|---|
| [![Stable](https://img.shields.io/github/release/william12233/Wynime.svg?maxAge=3600&label=Stable&labelColor=06599d&color=043b69)](https://github.com/william12233/Wynime/releases/latest) | [![Beta](https://img.shields.io/github/v/release/william12233/Wynime.svg?maxAge=3600&label=Beta&labelColor=2c2c47&color=1c1c39&include_prereleases)](https://github.com/william12233/Wynime/releases) |

</div>

[Bangumi]: http://bangumi.tv

[Compose Multiplatform]: https://www.jetbrains.com/compose-multiplatform/

[Ikaros]: https://ikaros.run/

[Kotlin Multiplatform]: https://kotlinlang.org/docs/multiplatform.html

[ExoPlayer]: https://developer.android.com/media/media3/exoplayer

[VLC]: https://www.videolan.org/vlc/

Wynime 支援雲端同步觀看記錄（[Bangumi][Bangumi]）、多影片來源、快取以及更多功能，提供盡可能簡單且舒適的追番體驗。

[立即下載](https://github.com/william12233/Wynime)

https://github.com/user-attachments/assets/e63636c9-30b7-411c-aa6b-e5b78b900726

> 註：下方截圖為上游專案時期圖片，待換成 Wynime 實際截圖（`.readme/images/`）。

## 主要功能

### 瀏覽來自 [Bangumi][Bangumi] 的番劇資訊以及社群評價

| <img src=".readme/images/features/subject-details.png" alt="" width="200"/> | <img src=".readme/images/features/subject-rating.png" alt="" width="200"/> | 
|:---------------------------------------------------------------------------:|:--------------------------------------------------------------------------:|

### 豐富的檢索方式：新番時間表、標籤搜尋

> 新番時間表與季番資料由 Bangumi 提供。

| <img src=".readme/images/features/anime-schedule.png" alt="" width="200"/> | <img src=".readme/images/features/search-by-tag.png" alt="" width="200"/> | 
|:--------------------------------------------------------------------------:|:-------------------------------------------------------------------------:|

### 雲端同步追番進度

- 省心的追番進度管理，看完影片自動更新進度
- 打開 APP 立即繼續觀看，無需回想上次看到了哪

| <img src=".readme/images/features/subject-collection.png" alt="" width="200"/> | <img src=".readme/images/features/home.png" alt="" width="200"/> | 
|:------------------------------------------------------------------------------:|:----------------------------------------------------------------:|

### 聚合資料來源

- [來源外掛](source/plugins)，依實際線路與媒體要求自動選擇
  > 還支援 Jellyfin、Emby、以及自訂來源

| <img src=".readme/images/features/mediaselector-simple.png" alt="" width="200"/> | <img src=".readme/images/features/mediaselector-detailed.png" alt="" width="200"/> |
|:--------------------------------------------------------------------------------:|:----------------------------------------------------------------------------------:|

| <img src=".readme/images/features/episode.png" alt="" width="200"/> | <img src=".readme/images/features/episode-scrolled.png" alt="" width="200"/> |
|:-------------------------------------------------------------------:|:----------------------------------------------------------------------------:|

### 離線快取

- 所有資料來源都能快取

| <img src=".readme/images/features/cache-episode.png" alt="" width="200"/> | <img src=".readme/images/features/cache-list.png" alt="" width="200"/> |
|:-------------------------------------------------------------------------:|:----------------------------------------------------------------------:|

### 精美介面

| <img src=".readme/images/features/player-fullscreen.png" alt="" width="600"/> |
|:-----------------------------------------------------------------------------:|

- 適配平板和大螢幕裝置

| <img src=".readme/images/features/pc-home.png" alt="" width="600"/> |
|:-------------------------------------------------------------------:|

| <img src=".readme/images/features/pc-search.png" alt="" width="600"/> |
|:---------------------------------------------------------------------:|

| <img src=".readme/images/features/pc-search-detail.png" alt="" width="600"/> |
|:----------------------------------------------------------------------------:|

### 更多個性設定

| <img src=".readme/images/features/theme-settings.png" alt="" width="200"/> | <img src=".readme/images/features/media-preferences.png" alt="" width="200"/> |
|:--------------------------------------------------------------------------:|:-----------------------------------------------------------------------------:|

## 下載

Wynime 支援 Android 手機／平板及 Windows。

- 穩定版本：功能穩定  
  [下載穩定版本](https://github.com/william12233/Wynime/releases)

通常建議使用穩定版本。如果你願意參與測試並擁有一定的 bug 處理能力，也歡迎使用測試版本更快體驗新功能。
具體版本類型可查看下方。

- 測試版本：體驗最新功能  
  [下載測試版本](https://github.com/william12233/Wynime/releases)

## 技術總覽

如果你是開發者，我們總是歡迎你提交 PR 參與開發！
以下幾點可以給你一個技術上的大概了解。

- [Kotlin 多平台][Kotlin Multiplatform]架構；
- 使用新一代響應式 UI 框架 [Compose Multiplatform][Compose Multiplatform] 建構
  UI；
- 使用 [Mediamp](https://github.com/open-ani/mediamp)，Android 以 [ExoPlayer][ExoPlayer] 播放，Windows 使用 mpv／FFmpeg；
- 多類型線上資料來源適配，擁有強大的自訂資料來源編輯器和自動資料來源選擇器。

### 參與開發

歡迎你提交 PR 參與開發，
有關專案技術細節請參考 [CONTRIBUTING](docs/contributing/README.md)。

## FAQ

### 資源來源是什麼？

全部影片資料都來自網路，Wynime 本身不儲存任何影片資料。
Wynime 從官方索引下載可安裝的 [v3 來源外掛](source/plugins)。索引提供 Android Dex 與 Windows JVM 套件。來源網站提供媒體，App 負責搜尋、選擇、播放及下載。
