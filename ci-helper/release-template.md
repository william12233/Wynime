$RELEASE_NOTES

| 平台 | 下載 |
| --- | --- |
| Android 手機／平板（ARM64） | [APK](https://github.com/william12233/Wynime/releases/download/$GIT_TAG/wynime-$TAG_VERSION-arm64-v8a.apk) |
| Windows（x86_64） | [ZIP](https://github.com/william12233/Wynime/releases/download/$GIT_TAG/wynime-$TAG_VERSION-windows-x86_64.zip) |

Windows 請完整解壓縮後執行 Wynime/Wynime.exe。Android 更新請使用相同套件及簽章的較高 versionCode APK。

### Windows Google 登入（自 3.0.3 起）

已修復「使用 Google 登入」無法點擊的問題。請在瀏覽器完成授權後，確認網址為 Wynime 的 `/app/oauth-complete` 頁面。即使頁面顯示缺少授權結果，仍可複製網址列的完整網址，回到 Wynime 點選「貼上授權網址」。網址內含一次性授權碼，請勿分享。
