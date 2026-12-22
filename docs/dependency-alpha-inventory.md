# Alpha/Beta 依賴清單（第五+六期盤點，2026-12-22）

無法在該次作業中上網核對最新 stable，且這些多為 Compose/Navigation 核心，
整包跳版風險高，故本期只升 log4j，其餘保留並記錄升級條件。

| 依賴 | 目前版本 | 狀態 | 升級條件 |
|---|---|---|---|
| compose-navigation | 2.10.0-alpha02 | 保留 | 與 compose-multiplatform 同步升，跑完整 UI 迴歸 |
| compose-navigation3-ui | 1.2.0-alpha02 | 保留 | navigation3 出 stable 後與 runtime 一起升 |
| androidx-navigation3-runtime | 1.2.0-alpha04 | 保留 | 同上 |
| compose-material3 | 1.12.0-alpha03 | 保留 | 跟 CMP 版本矩陣一起升 |
| compose-material3-adaptive / androidx 版 | 1.3.0-beta02 | 保留 | 出 stable 或跟 CMP 矩陣 |
| jetpack-compose-material3 | 1.5.0-alpha22 | 保留 | Android 端 material3 stable 對齊 CMP 時 |
| libass-android | 0.5.0-beta01 | 保留 | 字幕渲染敏感，需真機驗證後升 |
| kmpalette | 4.0.0-beta02 | 保留 | 出 stable 後低風險可升 |
| log4j-core | 2.20.0 → **2.24.3** | 本期已升 | 桌面日誌，drop-in 相容；仍需桌面啟動驗證 |

原則：不整包跳版；每次只升一組（如 navigation3 一組），
升完跑 compile + unit + 真機冒煙再合併。
