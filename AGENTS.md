# AGENTS.md — 語音總控（APK-VoiceHub）

> 給接手的 AI（Claude、Antigravity、Codex、DeepSeek Harness、B 電腦）。不看對話紀錄也要能接手。

## 專案目的
倬的「賈維斯」手機入口：像 Gemini Live 一樣叫出對話畫面（底部極光光影＋對話泡泡），對手機說話，
APP 把話轉成動作，去操作**倬自己開發的 APP**（Hoonsor Agent API）與**手機上的其他 APP**（Android 標準 Intent），
再用文字＋語音回報結果；做不到就直說做不到。另外把開發需求「語音派工」到利姆路（40-利姆路／raphael-dispatch）。

## 技術棧
- Kotlin、Jetpack Compose＋Material3；minSdk 30／targetSdk 35；AGP 8.7.3、Kotlin 2.1.0、Gradle 8.11.1
- 版本集中在 `gradle/libs.versions.toml`；版號只改 `app/build.gradle.kts` 的 `appVersion`（versionCode 自動推導 1.2.3→10203）
- 兩個 flavor：`prod`（tw.hoonsor.voicehub，「語音總控」）、`lab`（tw.hoonsor.voicehub.lab，「語音總控 LAB」）
- 沒有資料庫；設定用 SharedPreferences `settings`；API key 用 Keystore AES-GCM 存在 `vault`

## 建置與安裝
- 本機：JDK 21（`C:\Users\hoonsor\.jdks\jbr-21.0.11`），**不要用 Android Studio 內附的 JBR 25**（Gradle 8.11 不支援）
  ```powershell
  $env:JAVA_HOME="C:\Users\hoonsor\.jdks\jbr-21.0.11"; .\gradlew.bat testProdDebugUnitTest assembleRelease
  ```
  產出 `app/build/outputs/apk/{prod,lab}/release/*.apk`（本機沒有簽章 Secrets 時為 debug 簽章）
- CI：`.github/workflows/build.yml`，main → `latest` 預先發行版；`vX.Y.Z` tag → Release；先跑單元測試
- 共用簽章：倬用 `36-Claude使用流程改善/setup-hoonsor-signing.ps1` 寫入 Secrets（repo 要先加進腳本的 `$Repos` 清單）
- `docs/agent-manifest.json` 與內建動作不一致時測試會失敗；改動作後執行：
  `$env:UPDATE_MANIFEST="1"; .\gradlew.bat testProdDebugUnitTest`

## 目錄與架構
```
app/src/main/java/tw/hoonsor/voicehub/
├─ App.kt                 Graph 單例（settings、registry、orchestrator、dispatch、speaker）
├─ assistant/             對話畫面
│  ├─ AssistantActivity    半透明疊層；桌面圖示／ACTION_ASSIST／快速設定磚都進這裡
│  ├─ AssistantViewModel   狀態機 IDLE→LISTENING→TRANSCRIBING→THINKING→EXECUTING→SPEAKING
│  ├─ AssistantScreen      極光光影（Canvas＋blur）、泡泡、動作晶片、確認列、文字輸入
│  ├─ VoiceServices        VoiceInteractionService/Session（預設數位助理）、Stub RecognitionService、TileService
│  └─ VolumeGesture*       音量鍵：VolumeGestureCore（廣播＋無障礙按鍵兩個來源）同時偵測「叫出語音總控」與各組快捷動作，
│                          快捷動作由 VolumeShortcutRunner 直接執行 Agent 動作（NEEDS_UI 用無障礙服務開畫面，失敗發通知）
├─ voice/                 MicRecorder（AudioRecord 16k＋Vad）、SystemStt、Speaker（TTS）、Vad／Wav（純邏輯）；
│                         VolumeGesture（按法、單一偵測器）、VolumeBindings（快捷動作設定＋多偵測器分派，純邏輯，VolumeBindingsTest）
├─ ai/                    LlmClient（OpenAI 相容 chat、/models、Whisper 轉錄）、Planner（提示詞＋JSON 解析，純邏輯）
├─ agent/                 AgentModels（協定）、BuiltinCatalog（內建動作規格）、BuiltinActions（Intent 執行）、
│                         ToolRegistry（探索其他 APP＋分派）、Orchestrator（一句話的完整流程）、
│                         OfflineParser／AppMatcher（離線句型與 APP 名稱比對，純邏輯）、AgentProvider（本 APP 的 Agent API）
├─ (tw/hoonsor/agent/HoonsorAgent.kt)  共用提供者 SDK：各 APP 整份複製使用，本 APP 的 AgentProvider 也用它
├─ command/               指令模式（F32）：CommandService（麥克風前台服務＋VAD 切句＋轉文字）、CommandBubble（浮動圓點）、
│                         CommandMode（開關、快速設定磚、透明跳板 CommandToggleActivity）、CommandRules（純邏輯）、
│                         ZhConvert（簡轉繁，assets/s2t.txt）、OfflineAsr（lab：sherpa-onnx 串流 CTC；prod：空殼）
├─ indicator/             錄音指示（v0.43.0）：RecordingIndicatorReceiver（有序廣播 tw.hoonsor.action.RECORDING_INDICATOR）、
│                         RecordingIndicator（每個來源一顆膠囊、逾時、讓位指令膠囊）、RecordingCapsule（無障礙疊加層 View）、
│                         RecordingIndicatorLogic（純邏輯，RecordingIndicatorLogicTest）；契約見 docs/AGENT_PROTOCOL.md 附錄 A
├─ bridge/                語音總機（電腦 A 的 40 號 session-bridge）：SessionBridge（句型判斷＋HTTP 用戶端）、
│                         SessionJump（對話跳轉 F47 的純邏輯：清單解析、篩選排序、開啟回應判斷，SessionJumpTest）、
│                         ClaudeLink（開 claude.ai/code 網址：先指定 Claude App，不行才交給瀏覽器；語音與跳轉畫面共用）
├─ dispatch/              語音派工：DispatchTrigger（觸發詞）、DispatchClient（HTTP）、DispatchQueue（離線暫存）、DispatchService
├─ data/                  Settings、KeyVault
├─ manual/                Manual：說明書解析、搜尋、依手機實際偵測結果判斷「可用／規劃中／未安裝」（純邏輯，ManualTest）
├─ widget/                桌面小工具「暱稱按鈕」（F48）：JumpWidget（AppWidgetProvider＋清單服務＋更新與快取，純邏輯在 bridge/JumpWidgetModel，JumpWidgetModelTest）、
│                         JumpOpenActivity（按鈕的跳板：半透明，問到網址交給 ClaudeLink 就關掉，開不了才顯示說明卡）；版面在 res/layout/widget_jump*.xml，色票在 res/values/colors.xml 的 widget_*（RemoteViews 不能用 Compose 的 C，改色要兩邊一起改）
│                         OutcomeWidget（F49）：桌面小工具「分享成果」＋跳板 OutcomeOpenActivity（開 101 號成果網頁）；純邏輯在 share/OutcomeWidgetModel（OutcomeWidgetModelTest），
│                         RadarWidget（F51）：桌面小工具「新知雷達」＋跳板 RadarOpenActivity；外框共用 widget_outcome 版面，純邏輯在 share/RadarWidgetModel。來源標籤（F54）：分類由語音總機給、不寫死，選擇存 radar_widget 的 filter_<小工具 id>；RemoteViews 換背景會重設留白，要再 setViewPadding；判斷高度不能用 MIN_HEIGHT（那是橫放的高度）。分享入口 share/PodcastShareActivity（F52）送出期間要留著畫面，Android 15 起畫面一關就擋網路
│                         狀態規則要跟 101 號 `src/tasteinbox/web/outcomes.html` 的 `routeProg` 一致；版面 res/layout/widget_outcome*.xml、色票 colors.xml 的 outcome_*
│                         StudioWidget（F53）：工坊小工具，每個工坊共用；設定在 studio/Studio.kt、純邏輯 studio/StudioModel（StudioModelTest）、語音小卡 studio/StudioAskActivity；新增工坊照 docs/STUDIO_WIDGET.md
└─ ui/                    MainActivity（動作／說明書／測試台／健康檢查／設定）、JumpActivity（對話跳轉畫面，需求與分步計畫見 docs/SESSION_JUMP.md）、Screens、ManualScreen、Common、Icons（手繪向量）、theme（唯一色票）
docs/manual/MANUAL.md     使用說明書的唯一來源，build.gradle.kts 直接打包成 assets/MANUAL.md
```

### 使用說明書
- 內容只寫在 `docs/manual/MANUAL.md`；格式（章、節、`<!-- action: 套件:動作 -->` 標記、`- 「例句」→ 說明`）寫在該檔開頭的註解
- 點例句會用 `AssistantActivity.EXTRA_DRAFT` 打開對話畫面並放進輸入框，**不會自動送出**（所以正式版也開放這個入口）
- 狀態標籤即時偵測（ToolRegistry 的 describe 結果＋PackageManager），說明書文字裡不寫死「已完成」
- 檢查：`ManualTest`（內建動作都要收錄）；`tools/manual_coverage_check.py`（所有 APK-* repo 的動作都要收錄，CI 每天跑）
  - 本機：`python tools/manual_coverage_check.py --local D:\dev`

### 一句話的處理流程（Orchestrator）
1. **待回答的追問**（看上一句留下的狀態，一定最優先）：接續對話等確認、語音總機問第幾個、「好了嗎」重問、行事曆等確定、動作等確定、只說「派工」後的內容
2. **本機句型路由表** `agent/IntentRouter.kt` 的 `RULES`（v0.45.1）：由上往下比對，第一條對上的接手；處理器（`Orchestrator.routeTo`）做不了就回 null「放手」，換下一條也對上的規則。目前順序：查派工單 → 列派工單 → 語音總機四條（切換、接續、查狀況、問電腦；自訂指令完全符合時讓給它）→ 派工／專案規劃 → 行事曆新增修改刪除 → 查行程 → 常用地點 → 去＋地點 → 開關指令模式 → 自訂語音指令 → 方格 → 常用簡單指令。每條的理由寫在規則的 `note`
   - **改順序、加句型只改 `RULES`，並在 `IntentRouterTest` 補「例句 → 規則」**；搶到別的規則測試會紅。歷史上搶錯的句子都在那裡
3. AI 規劃：主力 MiniMax → 備援 Groq → 離線句型（`OfflineParser`）。模型只輸出 `{"say","calls":[{target,action,params}]}`
4. 依序執行 calls；`NEEDS_CONFIRMATION` 先問、`NEEDS_UI` 開畫面、`AMBIGUOUS` 請倬選、失敗就停
5. 全部成功且是簡單動作 → 直接用各動作 summary 回覆（省一次 AI 呼叫）；有失敗或要解讀查詢資料 → 再給 AI 一輪
6. 有跳到其他 APP（`data.leavesApp`）→ 唸完後自動收起對話視窗

### 指令模式（Orchestrator.command）
背景一直收音，每句都會進來，所以很保守：方格／FastPath 本機比對 → 線上轉出來而且句首是動作詞（`CommandRules.looksLikeCommand`）才問 AI（加 `AI_HINT`，不確定就回空 calls）→ 只執行 read／reversible，要確認、destructive、派工一律不做（回 Blocked，圓點黃）。不寫對話紀錄、不出聲。說「嘿賈維斯」照樣叫出對話畫面；說「關閉指令模式」就關。對話畫面開著、通話中讓出麥克風；指令模式開著時 LAB 的喚醒詞服務讓出麥克風。

## Agent API 協定的唯一來源
- `docs/AGENT_PROTOCOL.md`：協定、SDK 用法、撰寫指南、**相容規則**。其他 APP 與 SOP 技能都引用這裡，改協定只改這裡
- `app/src/main/java/tw/hoonsor/agent/HoonsorAgent.kt`：提供者 SDK 的來源，改了要遞增 `SDK_VERSION`，再複製到各 APP
- `tools/agent_compat_check.py`：破壞性變更檢查（CI 會跑；各 APP 複製使用）。測試：`python -m unittest discover -s tools`
- 其他 APP 改版不需要通知本專案；只有協定升版、需要大腦特別處理、新增 data 約定時才要改這裡

## 關鍵設計決策（＋原因）
- **不用各家 tool calling，改要求固定 JSON**：MiniMax／Groq 相容程度不一，換模型不用改程式
- **一律走「預設數位助理」VoiceInteractionService，但 UI 在自己的 Activity**：桌面圖示、快速設定磚、電源鍵共用同一畫面；session 只負責 `startAssistantActivity` 後 `hide()`
- **第三方 APP 只用 Android 標準 Intent，不用無障礙自動點擊**（倬 2026-10-17 選定）：穩定、免特殊權限；無障礙列為 P2
- **撥號、簡訊、行事曆只開畫面填好內容，由倬按最後一下**：避免語音誤判直接打出去／傳出去
- **派工不經 AI**：規格（40-利姆路 `raphael-dispatch/docs/voice-dispatch-api.md`）要求原話直送、伺服器 message 直接唸
- **派工連不上不立即重送，只暫存**：規格要求失敗自動重送不超過 1 次以免重複開單；補送時機＝打開對話畫面、下一次派工成功、健康檢查頁按「立即補送」
- **大腦也宣告 `tw.hoonsor.permission.AGENT`**：先裝大腦、後裝其他 APP 時，signature 權限才拿得到（所有 APP 必須同一把簽章）
- **錄音膠囊由語音總控代畫、獨立 package `indicator/`**（v0.43.0）：一般 APP 的上層視窗蓋不住狀態列，只有無障礙疊加層可以；它不是指令模式的一部分（沒有收音、狀態機、觸控），放進 `command/` 會混在一起，只共用 `command/CapsuleScreen`（找鏡頭孔）與 `CapsuleGeometry.frame`（垂直位置）
- **LAB 版可用 adb 注入文字**（`--es text "…"`）：方便自動化測試整條流程；正式版關閉

## Log（android-logkit）
- `tw/hoonsor/log/HLog.java` 是 hoonsor-kit 模組檔，不要改；要改先改模組庫再 `kit-add.ps1 android-logkit <repo> -Update`
- 新功能的排程觸發、服務啟停、播放開始／結束／被中斷、catch 到的例外都要 `HLog.i/w/e`；偵測紀錄（`VolumeGestureService.log`）已同步寫進 HLog，不要再加一套
- 不把對話全文、行程內容全文寫進 Log（遮罩只擋固定樣式）
- 1.1.0「傳給 Claude」：`HLog.upload` 寫進備份資料夾、只留 5 份；內建動作 `log_upload` 在主執行緒執行，所以用 `uploadAsync`（不要在主執行緒呼叫 `upload`）；電腦端用技能 hoonsor-applog（#抓Log）讀

## 小工具預覽圖（2026-12-28 倬要求，必做）
- 每個桌面小工具都要同時有 `previewImage`（PNG）和 `previewLayout`。倬的桌面只讀 `previewImage`，沒有就只顯示 APP 圖示；`WidgetPreviewImageTest` 會擋下漏掉的
- 新增小工具或改了預覽版面，同一版重產圖：在 `app/src/debug/java/tw/hoonsor/voicehub/dev/WidgetPreviewRenderer.kt` 的 `SPECS` 加一筆，裝 prod debug 版到測試機後執行
  `adb shell am instrument -w tw.hoonsor.voicehub/tw.hoonsor.voicehub.dev.WidgetPreviewRenderer`，
  再把 `/sdcard/Android/data/tw.hoonsor.voicehub/files/*_preview_image.png` 拉回 `app/src/main/res/drawable-xxhdpi/`（Git Bash 要先 `export MSYS_NO_PATHCONV=1`）
- 其他 APP 的共同規則在 `D:\01-Project\36-Claude使用流程改善\skills\hoonsor-android-app\SKILL.md`「桌面小工具」

## 絕對不要重踩的坑
- Gradle 用 JDK 25 會失敗；中文路徑會讓 Gradle 出錯（程式碼放 `D:\dev\APK-VoiceHub`）
- `backup_rules`／`data_extraction_rules` 不能 `exclude` 沒有被 `include` 的檔案，lint 會擋 release
- Bash heredoc 在這台 Windows 的 Git Bash 偶爾解析失敗，寫檔用編輯工具
- Whisper 在無聲時會幻聽（「請不吝點贊」等），`AssistantViewModel.cleanTranscript` 會濾掉
- 模擬器不在 Tailscale 網路內，派工只能測「連不上」分支；真的送單要實機
- 測試派工不要對正式網站 POST；若真的送了，要到派工網站按「取消」
- 不同簽章的 APP 宣告同名權限，Android 12+ 會安裝失敗；換簽章前先備份再卸載
- 背景不能錄音：動作跳到別的 APP 後不要自動再聽
- 指令模式的麥克風前台服務**必須從前景啟動**（Android 14 起背景啟動會被靜音）：一律經過透明跳板 `CommandToggleActivity`；從其他 APP（Agent API）開啟時用 `AssistantLauncher.startFromBackground`（無障礙或 1 像素上層視窗）。模擬器驗證：`dumpsys audio` 要看到 `not silenced`
- 離線辨識模型輸出簡體字，要經 `ZhConvert`；常見同音錯字在 `CommandRules.fixOffline`（「應量」→「音量」）
- 除錯版的指令模式會讀 `files/command_feed/*.wav`（16 kHz 單聲道）當成聽到的話（模擬器沒辦法對麥克風講話）：`adb push` 到 /data/local/tmp 再 `run-as … cp`；release 不會執行
- 對話跳轉在模擬器上測：模擬器連不到語音總機（要 Tailscale 帳號驗證），用假服務（只綁 127.0.0.1，回 `/voice-list`、`/sessions/open`、`/sessions/pick` 的虛構 JSON）＋除錯版把 `shared_prefs/settings.xml` 的 `bridgeBaseUrl` 改成 `http://10.0.2.2:<埠>`（除錯版才允許明文連 10.0.2.2）
- 桌面小工具的清單不要用 `setRemoteAdapter(viewId, Intent)`（RemoteViewsService）：API 37 模擬器上系統不會去連那個服務，整個更新都不套用，畫面停在上一次的樣子。Android 12 以上用 `RemoteViews.RemoteCollectionItems`（見 `widget/JumpWidget.kt`）
- 桌面小工具清單的一列裡用 `addView` 放子畫面時，先 `removeAllViews`：桌面會把新的 RemoteViews 套在舊的那一列上，不清空子畫面會越加越多
- 桌面小工具的版面不能用 `<View>`（畫分隔線也不行），那一列會變成「Couldn't add widget.」；用 `<FrameLayout>` 加背景色
- 小工具的來源圖示不放圖檔進 repo：執行時讀手機上那個 APP 的圖示（`JumpWidgets.sourceIcon`），沒裝就只寫名稱
- 另一個對話可能正在用 emulator-5554：要操作畫面時另開測試機（`~/.android/avd/VHTest.avd`，`emulator -avd VHTest -port 5556`）

## 倬的偏好
繁體中文（台灣）、深色質感 UI、HSL 色票不用原色、手繪圖示、做不到要直說原因、每個設定有「測試」按鈕、
穩定可靠第一、每步可回滾。完整見 `36-Claude使用流程改善/AI-PROFILE.md`。

## Always／Ask／Never
- **Always**：改程式前 commit 快照；改動作就同步 `BuiltinCatalog`、`docs/AGENT_API.md`、`docs/agent-manifest.json`、`docs/FEATURES.md`、**`docs/manual/MANUAL.md`**；倬的任何 APP 新增 Agent API 或動作，同一次工作就補說明書（AGENT_PROTOCOL 第 7 節）；新功能先發 LAB 版；每版更新 PROJECT_STATUS.md
- **Ask**：建立／公開 GitHub repo、對外送出（派工 POST、簡訊）、改套件名、換簽章、加無障礙服務
- **Never**：把 API key、keystore、密碼寫進 repo；`--force` push；在 APP 端用 AI 改寫派工內容；用語音處理公務／個資

## 編譯與發布：GitHub Actions 不能用時改用本機（2026-12-20）

- GitHub Actions 不能用（額度用完、CI 壞掉或被擋）時，不要乾等 CI，直接在本機編譯，也可以發布：
  ```powershell
  powershell -ExecutionPolicy Bypass -File "D:\01-Project\36-Claude使用流程改善\android-build\Build-HoonsorApk.ps1" -Repo <本 repo 或 worktree 路徑> [-Publish latest|release]
  ```
- 腳本讀本 repo 的 `.github/workflows/build.yml`，跑一樣的單元測試，產生一樣檔名的 APK，放在 `build\local-dist\`。
  - `-Publish latest`：發「最新版」，commit 要先進 origin/main。
  - `-Publish release`：發 HEAD 上 `vX.Y.Z` tag 的正式版。正式 tag 仍要先問倬。
- 簽章：倬每台電腦執行一次 `Set-HoonsorSigningPassword.ps1`，密碼會用 dotenvx 加密存在本機。沒設定時只能編 debug 版，腳本會拒絕發布。AI 不讀、不解密簽章密碼，也不碰金鑰。
- 說明、檢查項目與常見坑：`D:\01-Project\36-Claude使用流程改善\android-build\README.md`。
