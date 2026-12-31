# 工坊小工具（F53）：設定與網站要提供的 API

「工坊」是電腦 A 上選風格、說需求、看成品的網站。每個工坊在手機上有一個桌面小工具，全部共用同一份程式，差別只在設定。
目前有：動態影片工坊（69 號，8792）、簡報工坊（73 號，8796）、產圖風格工坊（16 號，8794）。預計：產圖風格選擇網站（16 號，上線後再加）。

## 手機端做什麼

| 位置 | 內容 |
|---|---|
| 小工具清單 | `GET /api/projects`，正在做的排最前面，最多 12 件；點一件開它的頁面 |
| 說需求 | 小卡：`GET /api/styles` 選風格 → 語音或打字 → `POST /api/drafts` |
| 完成通知 | 有東西在做時，用精準鬧鐘每 1 分鐘（剛送出 6 分鐘內）或 4 分鐘看一次 `GET /api/projects`，做好或失敗發通知；最多盯 4 小時 |
| 打開工坊 | 瀏覽器開 `/` |

只從手機送「草稿」。正式製作要二十分鐘以上、花的額度多，留在網頁上看過草稿再按。

## 網站要提供的 API（69 號已經符合）

- `GET /api/styles` → `[{"id","name","tagline"}]`
- `GET /api/projects` → 陣列，最近改過的在前。每筆用到的欄位：
  - `id`：只能是英數、`_`、`-`，64 字內（不符合的那筆會略過）；`name`；`duration`（秒，沒有就不顯示）；`at`（毫秒，最後修改）
  - `busy`：正在做或正在改；`layers`：0 代表還沒有成品；`draft`：有沒有草稿；`video`：成品檔，沒有就 `null`，有就 `{"old": 成品是不是修改前的}`
  - `job`：`null` 或 `{"kind":"draft"｜其他,"status":"queued｜running｜done｜failed","note":說明,"at":開始毫秒}`
  - `note`：製作中是進度，會接在開始時間後面顯示；失敗時是原因；草稿做完但有缺時寫「有 N 格沒畫出來…」（要用「有」加數字開頭、含「沒」），小工具與通知會照著寫。做完後的其他文字不顯示
- `POST /api/drafts`，內容 `{"style","prompt","vertical"}` → 建好就馬上回（不要等畫完），回應要有 `"project": 作品編號`；失敗回 4xx 與 `{"error": 給人看的原因}`
- 頁面：`/`、`/#mine`（作品清單，失敗原因看這裡）、草稿頁與成品頁（預設 `/draft.html?p=`、`/edit.html?p=`，可在設定改）
- 只給 Tailscale 內的裝置用，手機端不帶金鑰

## 三種比例與大量風格（2026-12-31 定案，v0.57.0 起手機端已支援）

- 比例：`POST /api/drafts` 會多一個選填欄位 `ratio`：`"square"`、`"portrait"`、`"landscape"`。網站先看 `ratio`，沒有才看 `vertical`。有方形的工坊，手機兩個都會送（方形時 `vertical` 是 `false`）。可選哪幾種在 `Studio.ratios` 設定，只有一種時小卡不顯示比例。只支援兩種的工坊（69 號）不受影響，手機也不會送 `ratio`。
- 風格：10 種以內全部列出；超過就先列前 8 種，另有「全部 N 種…」可以依分類看，或搜尋名稱、說明、分類。
  - `GET /api/styles` 一次給全部，**最近用過的排前面**，手機不會用 `limit`。
  - 名稱 8 個字內；`tagline` 一句話，搜尋也會找它。可選填 `group`（分類名稱），有給才分組。
- 不套風格：`id` 是空字串的風格手機會略過。要讓手機選得到，請給一筆有代號的，例如 `{"id":"none","name":"不套風格"}`。
- `busy` 在排隊、製作中時一定要是 `true`，不然不會發完成通知。沒列在這份文件的欄位（例如 `thumb`）手機會忽略。

## 新增一個工坊

1. `studio/Studio.kt`：`Studios` 加一筆（key、名稱、網址、東西叫什麼、圖示、例句、頁面、比例、草稿大約多久），加進 `ALL` 的**最後面**
2. `widget/StudioWidget.kt`：加一行 `class XxxStudioWidgetProvider : StudioWidgetProvider({ Studios.XXX })`
3. 資源：圖示 `ic_studio_xxx.xml`（單色，通知也用它）、字串、`xml/studio_xxx_widget_info.xml`、`layout/widget_studio_xxx_preview.xml`（複製 motion 的改）
4. Manifest：複製 `MotionStudioWidgetProvider` 那一段 receiver
5. `WidgetPreviewRenderer.SPECS` 加一筆，重產預覽圖（AGENTS.md「小工具預覽圖」）
6. 說明書、FEATURES、本檔開頭的清單

設定頁的網址欄、測試連線、加到桌面，以及通知與排程會自動多一組，不用改。

## 為什麼這樣做

- Android 小工具只能用固定的幾種元件，不能放網頁，也不能在上面打字或錄音，所以「說需求」要另外開一張小卡。
- 沒有做成「純捷徑」：看不到進度，跟瀏覽器書籤沒差別。
- 沒有做縮圖：每次更新都要多抓圖，而且只有草稿的作品沒有現成的圖檔。要做時網站先提供小縮圖網址。
- 通知用手機定時查，不用電腦推送：不必多架推送服務。代價是手機省電時可能晚幾分鐘。

## 本機測試（不花額度）

把工坊複製到別的資料夾，用它自己的假 Claude 啟動：`MOTION_HOSTS=10.0.2.2 MOTION_CLAUDE=<…>/tests/fixtures/claude-fake.mjs MOTION_MOVER=<…>/tests/fixtures/mover-fake.mjs node server.mjs --port 8797`，
模擬器的設定頁把網址改成 `http://10.0.2.2:8797`（除錯版才允許）。需求裡寫「故意失敗」可以測失敗。強制停止 APP 後，系統會蓋住它所有的小工具，打開 APP 一次就恢復。
