# 插件索引簽章

`index.json` 旁的 `index.json.sig.json` 是索引的簽章檔，格式：

```json
{
  "algorithm": "ecdsa-p256-sha256",
  "keyId": "official-2026",
  "signature": "<base64 DER ECDSA 簽章，over index.json 原始 bytes>"
}
```

- 演算法：ECDSA P-256 + SHA-256（`SHA256withECDSA`）。Android（minSdk 27）
  與 Desktop JDK 的 `java.security` 皆內建，不需額外依賴；Ed25519 需要
  Android API 33+，故不採用。
- 公鑰以 X.509 SubjectPublicKeyInfo DER 的 base64 內建於 App
  （`SourcePluginIndexTrust.officialTrustedKeys`），指紋為 SPKI bytes 的
  SHA-256 前 16 hex。
- 私鑰只放在離線環境，永不進 repo。`scripts/sign-plugin-index.py`
  會拒絕把私鑰寫進 repo 目錄樹。

## 產生金鑰（一次性）

```sh
python3 scripts/sign-plugin-index.py genkey \
  --key-id official-2026 --private-key ~/.wynime/plugin-index-key.pem
```

把輸出的 `TrustedIndexKey(...)` 填入
`SourcePluginIndexTrust.officialTrustedKeys`。填入前 App 以「未簽章
降級」模式運作（hash 信任 + UI 明示）；填入後，簽章缺失或不符的索引
會被拒絕，App 沿用快取索引。

## 簽章（每次改 index.json 後）

```sh
python3 scripts/sign-plugin-index.py sign \
  --index source/plugins/index.json \
  --private-key ~/.wynime/plugin-index-key.pem --key-id official-2026
```

`index.json` 與 `index.json.sig.json` 必須在同一個 commit 更新，
否則已設定公鑰的 App 會拒絕新索引。

## 驗證

```sh
python3 scripts/sign-plugin-index.py verify \
  --index source/plugins/index.json --public-key <base64-spki>
```

## 金鑰輪換

1. 產生新金鑰（新 keyId），App 內建清單同時列新舊兩把公鑰並發布。
2. 改用新私鑰簽章，keyId 換成新的。
3. 下一個 App 版本移除舊公鑰。

使用者端：已安裝插件記錄了安裝時的簽章指紋；指紋變更時商店會在
更新前要求重新確認信任。
