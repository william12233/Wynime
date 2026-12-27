# 正式發行

正式版本由 `.github/workflows/release.yml` 發布。Release tag 使用 `vX.Y.Z`，去除前綴 `v` 後套用到所有正式 artifact 名稱。

## 更新說明

- 發布前在根目錄 `CHANGELOG.md` 最上方新增 `## 3.0.11` 或 `## 3.0.12-preview.1` 形式的標題，版本須與 tag 去掉 v 後完全一致。
- 每行以 `- ` 開頭，用繁體中文依序寫新功能、體驗改善、問題修復。每項只描述一個使用者能感受到的變化，省略內部技術細節、網址和安裝指引。
- 執行 `python3 ci-helper/release_notes.py v3.0.11` 預覽指定版本。CI 會檢查段落唯一且包含有效條列，將條列直接用於 GitHub Release 和應用程式更新視窗。

## 手動安裝

- 在 GitHub Release 的 Assets 下載對應平台的檔案。
- Windows 請完整解壓縮後執行 `Wynime/Wynime.exe`。
- Android 更新請使用相同套件及簽章且 versionCode 較高的 APK。

## 公開 artifact allowlist

每個正式 release 只包含兩個 GitHub Release asset：

```text
wynime-<version>-arm64-v8a.apk
wynime-<version>-windows-x86_64.zip
```

正式 Release workflow 會以草稿收集兩份資產。驗證工作確認資產清單、APK ABI、APK 簽章、升級版本及 Windows ZIP 完整性後，才會公開草稿。

## 正式 build 與簽章

- Android release job 只 build `arm64-v8a`，並使用 Gradle release signing 設定。
- `SIGNING_RELEASE_STOREFILE`、`SIGNING_RELEASE_STOREPASSWORD`、`SIGNING_RELEASE_KEYALIAS` 與 `SIGNING_RELEASE_KEYPASSWORD` 都是必要的 release secrets。簽章 key 缺少或無法解碼時，workflow 直接失敗。
- Android upload task 只接受 `*-release.apk`，拒絕 `*-release-unsigned.apk`；上傳前會以 Android SDK `apksigner verify --verbose` 驗證簽章。
- Windows asset 必須由 `main-release` desktop distributable 打包，名稱固定為 `windows-x86_64.zip`。
- GitHub Release 的最後 verification job 會下載兩個 asset 重新驗證，任何多餘、缺少、錯名或驗證失敗都會使 release workflow 失敗。

一般 Build workflow 可以產生 debug 與測試 artifact；正式 Release workflow 僅產生上述兩個正式發行 artifact。

## 版本與檢查

修改 release matrix、artifact naming 或 signing 流程時，執行 `.github/workflows/validate_platform_workflows.py`，並執行打包名稱及建置檢查：

```powershell
.\gradlew.bat :build-logic:test --no-configuration-cache --no-daemon
.\gradlew.bat :ci-helper:compileKotlin --no-configuration-cache --no-daemon
```

正式 release 只接受 `release.yml` 的 verification job 成功結果；本機成功 build 不代表公開 asset 已通過簽章與 allowlist 驗證。
