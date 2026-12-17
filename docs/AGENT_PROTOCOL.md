# Hoonsor Agent API 協定（唯一真實來源）

> 所有倬的 APP 都依這份實作。SOP（hoonsor-android-app 技能）、各 APP 的 `docs/AGENT_API.md` 都只引用這裡，不複製內容。
> 網址：https://github.com/hoonsor/APK-VoiceHub/blob/main/docs/AGENT_PROTOCOL.md
> 協定版本：api 1／SDK 1／最後更新 2026-12-18

## 1. 角色
- **提供者**：每個 APP。把自己的功能開放成「動作」
- **大腦**：語音總控（tw.hoonsor.voicehub）。每次打開對話畫面時呼叫各 APP 的 `describe`，把動作清單交給 AI 規劃後 `execute`
- 大腦**不寫死**任何 APP 的動作。APP 改版時，只要遵守第 5 節的相容規則，大腦就不用改，也**不需要通知語音總控專案**

## 2. 怎麼接（用共用 SDK，不要自己寫）
1. 把 `app/src/main/java/tw/hoonsor/agent/HoonsorAgent.kt` **整份複製**到 APP 的同一路徑（套件 `tw.hoonsor.agent`）。不要在 APP 裡改它；要改就改來源、遞增 `SDK_VERSION`，再複製回各 APP
2. 寫 `.agent.AgentProvider` 繼承 `HoonsorAgentProvider`，實作 `describe()`、`execute(request)`，需要時覆寫 `health()`、`timeoutMs(action)`
3. Manifest：
```xml
<permission android:name="tw.hoonsor.permission.AGENT" android:protectionLevel="signature" />
<uses-permission android:name="tw.hoonsor.permission.AGENT" />
<provider android:name=".agent.AgentProvider"
    android:authorities="${applicationId}.agent"
    android:exported="true"
    android:permission="tw.hoonsor.permission.AGENT">
    <intent-filter><action android:name="tw.hoonsor.agent.PROVIDER" /></intent-filter>
</provider>
```
4. 所有 APP **必須用共用簽章 hoonsor-release.jks**，否則拿不到 signature 權限（Android 12+ 不同簽章宣告同名權限還會安裝失敗）
5. `execute` 裡的動作一律走 APP 原本的 Repository，不另寫一份寫入邏輯
6. 複製 `tools/agent_compat_check.py` 到 APP 的 `tools/`，CI 加相容檢查（第 6 節）
7. 寫 `docs/agent-manifest.json`（與 describe 完全相同，JVM 測試比對）和 `docs/AGENT_API.md`（給人看）
8. 設定頁加「API 測試台」；健康檢查頁顯示 Agent API 狀態
9. **更新語音總控的使用說明書**（必做，見第 7 節）：在 hoonsor/APK-VoiceHub 的 `docs/manual/MANUAL.md` 為這個 APP 新增一章（標題下一行 `<!-- app: 套件名 -->`），每個動作一節（`<!-- action: 套件名:動作名 -->`），每節至少 3 句台灣口語例句，並寫出限制與要先確認的動作

## 3. 方法
`ContentProvider.call(method, null, extras)`，結果放在回傳 Bundle 的 `json`。

| 方法 | 輸入 | 回傳 |
|---|---|---|
| `describe` | — | `{api:1, app, package, version, description, actions:[{name, title, description, risk, params, examples, deprecated?, external?}]}` |
| `execute` | extras `json`＝`{api, requestId, action, params, dryRun, confirmToken, utterance}` | 成功 `{ok:true, requestId, summary, data, undo}`；失敗 `{ok:false, requestId, error:{code, message, data?}}` |
| `health` | — | `{ok, issues:[...]}` |

- `name` 只用 `[a-z0-9_]`，格式 `<物件>_<動詞>`（alarm_create、photo_list）；每個 APP 至少要有一個查詢類動作 `*_list`
- `params` 是 JSON Schema（type object、properties、required）
- **參數可選值（選填，2026-12-06 起）**：參數的值要從 APP 現有資料挑（腳本名稱、清單、相簿）時，可以在那個參數加 `x-options`，告訴大腦用哪個**唯讀、沒有必填參數**的動作讀出可選的值：
  `"name": {"type":"string", "description":"腳本名稱", "x-options": {"action":"script_list", "items":"scripts", "value":"name", "label":"name"}}`
  - `items`：結果 data 裡陣列的欄位名（不寫＝第一個陣列）；`value`：要填進參數的欄位（不寫＝跟參數同名的欄位、name、title、id 依序找）；`label`：顯示用的欄位（不寫＝name、title）
  - 不加也可以：大腦會照命名慣例找 `<參數名>_list`（album → album_list），或參數是 name／title／id 時找 `<動作的物件>_list`（script_run → script_list）；新增、改名類動作（add、create、rename…）的 name／title 不套用
  - 用途：語音總控「設定 › 自訂語音指令」按「讀取資料」時，參數改成下拉選單。這是新增選填欄位，相容檢查不受影響，api 仍是 1
- 逾時：預設 5 秒；要連網的動作可覆寫 `timeoutMs`，最多 30 秒

### risk
| 值 | 大腦的行為 | APP 該做的 |
|---|---|---|
| `read` | 直接執行 | 不改任何資料 |
| `reversible` | 直接執行 | 盡量回 `undo:{action, params}` |
| `destructive` | 一律先確認 | 沒帶有效 `confirmToken` 時回 `NEEDS_CONFIRMATION`（data.confirmToken）；帶了才執行 |

### 錯誤碼
`INVALID_PARAMS`、`NOT_FOUND`、`AMBIGUOUS`（data.candidates：字串陣列）、`NEEDS_CONFIRMATION`（data.confirmToken）、`NEEDS_UI`（data.intentUri，`Intent.toUri(URI_INTENT_SCHEME)`）、`PERMISSION`、`INTERNAL`。大腦自用：`UNAVAILABLE`。

### data 的約定
- `leavesApp: true`：這個動作會開啟畫面，大腦唸完結果後自動收起對話視窗
- 查詢結果放 data，大腦會讓 AI 整理後唸出

### 約定：浮動視窗開關（2026-12-18 起，api 仍是 1）
給 Hoonsor Launcher 的「儀表板」一鍵開關各 APP 的浮動視窗並顯示開或關。APP 有浮動視窗（按鈕面板、浮動球、懸浮字幕…）時實作這兩個動作，儀表板就會自動找到，不用改桌面。

- **`external: true`（describe／manifest 的動作物件新增的選填欄位）**：這個動作是給桌面儀表板等**其他 APP** 呼叫的。語音總控不給 AI 看、使用說明書不收錄（`manual_coverage_check.py` 與說明書的「尚未收錄」都略過）、自訂語音指令的動作選擇器也不列。examples 仍照第 4 節寫至少 2 句（寫成「（儀表板）…」）。用共用 SDK 的 APP 在 SDK 產生的 action JSONObject 上自己 `.put("external", true)`，不用改 SDK
- **`overlay_list`**：risk `read`，params `{}`（type object、沒有必填）
  - data：`{"overlays":[{"id":"panel","title":"按鈕面板","on":true,"ready":true}, {"id":"command_mode","title":"指令模式","on":false,"ready":false,"reason":"要先允許語音總控使用麥克風"}]}`
  - `id` 只用 `[a-z0-9_]`；`title` 4–8 字中文；`on` 目前開或關；`ready` 現在能不能開；`ready=false` 時一定要有 `reason`：還不能開的原因與要開哪個權限（會直接顯示給倬）
  - summary 一句話，例如「按鈕面板開著、指令模式關著」
- **`overlay_set`**：risk `reversible`，params `{"id": string（必填，enum 列出本 APP 的 id）, "on": boolean（選填，不給＝切換）}`
  - 成功：data `{"id","on"}`，`on` 是**執行後的真實狀態**；undo `{"action":"overlay_set","params":{"id":…,"on":<相反>}}`。要等服務啟動、一時還沒跟上時可以加 `"pending": true`
  - 已經是要求的狀態：直接回成功（不重做，undo 為 null）
  - 未知 id 回 `NOT_FOUND`；缺「顯示在其他應用程式上層」或無障礙等權限回 `PERMISSION`，message 說要開什麼（**不要自己跳出授權頁**，儀表板在背景呼叫）；一定要開畫面才能做時回 `NEEDS_UI`（data.intentUri）
  - 關閉一律可以做，不用檢查 ready
- 呼叫來自別的 APP（Binder 執行緒）：加或移除浮動視窗要 post 到主執行緒並等結果（最多 2 秒），不要在 Binder 執行緒直接動 WindowManager
- 相容規則照第 5 節：id 只能往後加（enum 不能縮小），已發佈的 id 不能改名

## 4. 撰寫指南（AI 判斷準不準就看這裡）
- **examples**：寫倬真的會講的台灣口語，至少 2 句，涵蓋不同講法（「七點叫我」「設七點的鬧鐘」）。AI 主要靠例句決定要叫哪個動作
- **title**：4–8 個字的中文動作名，會顯示在對話畫面的動作晶片上
- **description**：一句話說清楚做什麼、不做什麼、跟其他相似動作怎麼區分
- **summary**：成功後**直接被唸出來**。一句台灣口語、包含關鍵結果（「已新增明天 07:00 的鬧鐘」），不要寫「操作成功」
- **error.message**：也會被唸出來。說原因＋建議（「找不到叫運動的鬧鐘，要不要先列出全部？」）
- 參數用語意化的名稱與單位（`seconds`、`hour`），description 寫範圍與單位；能用 enum 就用 enum
- 會刪資料、覆蓋資料、對外發送的動作一律 `destructive`

## 5. 相容規則（APP 改版時必守）
動作名稱與參數是**公開契約**。大腦、未來的電腦端大腦、捷徑、自動化都可能記得它們。

| 可以直接做（相容） | 不可以做（破壞性） | 要改時的正確做法 |
|---|---|---|
| 新增動作 | 刪除或改名動作 | 新增新動作；舊的加 `deprecated: true` 保留**至少一個正式版**後才刪 |
| 新增**選填**參數 | 新增必填參數 | 新參數一律選填或有預設值 |
| 改 title、description、examples、summary 措辭 | 刪參數、改型別、改單位或意義 | 開新參數（如 `minutes` → 新增 `seconds`），舊參數保留 |
| 放寬範圍、增加 enum 選項 | 縮小範圍、移除 enum 選項 | — |
| risk 提高（reversible → destructive） | risk 降低（需說明理由） | 檢查工具會提醒 |

`deprecated: true` 的動作：仍可執行，但大腦不再把它給 AI 看。

## 6. 自動檢查（取代人工通知）
- 每個 APP 的 CI 執行 `python3 tools/agent_compat_check.py --git-baseline docs/agent-manifest.json`，與最近一個 `v*` tag 的 manifest 比對；有破壞性變更時編譯失敗
- 真的必須破壞（協定升版）時，commit 訊息加 `BREAKING-AGENT-API`，只警告不擋。**這種情況才要在語音總控的 PROJECT_STATUS.md 待辦加一筆**
- JVM 測試：`docs/agent-manifest.json` 與 describe 完全相同
- **說明書收錄檢查**：語音總控的 CI 每天執行 `tools/manual_coverage_check.py --github hoonsor`，讀所有 `APK-*` repo 的 `docs/agent-manifest.json`，有沒收錄的 APP／動作（或說明書標了已刪除的動作）就失敗，GitHub 會寄信通知。語音總控 APP 內的說明書也會在最後自動列出「說明書尚未收錄」的動作

## 7. 什麼時候要更新語音總控
**程式**（其餘情況都不用改程式）：
1. 協定升版（api 2：新增方法、新錯誤碼、傳檔案、串流）
2. 某個 APP 需要大腦做特別處理（例：語音派工要原話直送、不經 AI）
3. 新的 data 約定（例：新增 `leavesApp` 這類旗標）

**使用說明書 `docs/manual/MANUAL.md`**（一定要更新，跟著 APP 的同一次工作完成）：
1. 新的 APP 開始規劃或開放 Agent API（有了 `docs/agent-manifest.json`）→ 新增一章
2. 新增動作 → 新增一節（`external: true` 的動作不收錄）；動作標 `deprecated` 後真的刪除 → 刪掉那一節
3. 動作的行為、限制、例句有明顯改變 → 修改那一節
4. 「可用／規劃中」狀態由 APP 在手機上即時偵測，**不用**為了 APP 實作完成而改說明書

## 8. 變更紀錄
- 2026-12-18：新增「浮動視窗開關」約定（`overlay_list`、`overlay_set`，第 3 節）與動作的選填欄位 `external`（給其他 APP 呼叫，不給 AI、說明書不收錄）；給 Hoonsor Launcher 儀表板用。api 仍是 1
- 2026-12-06：參數可加選填的 `x-options`（可選值從哪個清單動作讀）；沒加時大腦依命名慣例找 `*_list`。api 仍是 1
- 2026-10-18：新增「使用說明書必須收錄每個 APP 與動作」規則（第 2 節第 9 步、第 6、7 節）與每日收錄檢查；協定本身不變（仍是 api 1）
- 2026-10-17 api 1／SDK 1：初版；加入 deprecated、相容規則、撰寫指南、相容檢查工具

## 附錄 A：錄音指示廣播（語音總控替其他 APP 畫錄音膠囊）

不屬於 Agent API（不走 ContentProvider、api 版本不變），是語音總控額外開的一個有序廣播。
用途：一般 APP 只能用 TYPE_APPLICATION_OVERLAY，錄音膠囊一定被狀態列圖示蓋住；語音總控有無障礙服務，
可以用 TYPE_ACCESSIBILITY_OVERLAY 把膠囊畫在和鏡頭孔同高、蓋在狀態列上面（和指令模式膠囊同一個高度）。
第一個使用者：靈感筆記（tw.hoonsor.ideanote／.lab）錄訪談時。語音總控 v0.43.0 起支援。

**送法**
- action：`tw.hoonsor.action.RECORDING_INDICATOR`
- `sendOrderedBroadcast`，明確指定 package：`tw.hoonsor.voicehub` 或 `tw.hoonsor.voicehub.lab`
- 語音總控的接收器 exported，`android:permission="tw.hoonsor.permission.AGENT"`（signature）：只有同一把簽章的 APP 送得進來

**extras**
| key | 型別 | 說明 |
|---|---|---|
| `state` | String | `start`、`heartbeat`、`stop` |
| `source` | String | 送出者套件名；同一時間可有多個來源，以它當 key，每個來源一顆膠囊 |
| `label` | String | 短字（例如「訪談」）；不顯示，當無障礙描述 |
| `startedAt` | Long | 錄音開始的 `System.currentTimeMillis()`；膠囊自己算經過時間，每秒更新，顯示 m:ss（滿一小時 h:mm:ss） |
| `offsetDp` | Int | 膠囊左緣離螢幕左邊的 dp；`-1`＝自動（鏡頭孔左邊，膠囊右緣離孔左緣 6dp；沒有孔就以螢幕寬 1/4 處置中） |
| `paused` | Boolean | 選填，預設 false。true 時時間停住、紅點改成不閃的灰點、音波條停住 |
| `elapsedMs` | Long | 選填。有給就以它為準：顯示時間＝收到時的 elapsedMs＋（沒暫停的話）收到後經過的毫秒；沒給才用 startedAt 算 |

數字欄位用 Int 或 Long 放都收。`paused`、`elapsedMs` 是後加的選填欄位，舊送法照樣能用。

**回覆（resultCode，onReceive 回傳前決定）**
- `1`：語音總控有畫（或已收起）
- `0`：畫不了 → 送出者自己畫。情況：無障礙服務沒開、加視窗失敗（之後 30 秒內同一來源都回 0，再重試）、格式不對（state 不認得或沒有 source）
- `stop` 一律回 1
- 語音總控沒安裝、或簽章不同送不進來時，對方收到的是自己送出時的初始 resultCode：**送出端初始碼請設 0**

**時序**
- 送出端每 10 秒送一次 heartbeat；暫停／繼續時立刻送一次 heartbeat
- 某來源 35 秒沒有任何訊息 → 語音總控自動收起它的膠囊（送出端被殺掉時的保險）
- heartbeat 時膠囊不存在（例如語音總控剛被重啟）→ 當 start 處理、補畫
- 無障礙服務中途被關掉：膠囊跟著消失，下一次 heartbeat 回 0，送出端最慢 10 秒內接手自己畫

**外觀與位置（語音總控這邊的行為，送出端不用管）**
- 垂直：和指令膠囊一樣，中心在鏡頭孔中心高度（沒有孔就狀態列一半），高度與設定頁的上下微調共用指令膠囊的設定
- 指令模式膠囊正在顯示時，錄音膠囊改放狀態列正下方（上緣＝狀態列高度＋2dp），指令膠囊收起後立刻回原位
- 多個來源都用自動位置時，後開始的依序往左排，不疊在一起
- 不攔觸控、不搶焦點；鎖定畫面也顯示
- 偵測紀錄只記：哪個來源 start／stop／暫停／繼續、逾時收起、畫不了的原因；廣播裡沒有錄音內容，也不記

**變更紀錄**
- 2026-12-16（語音總控 v0.43.0）：初版，含選填的 `paused`、`elapsedMs`
