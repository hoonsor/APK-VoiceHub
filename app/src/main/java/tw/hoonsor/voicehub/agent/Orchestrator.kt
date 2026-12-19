package tw.hoonsor.voicehub.agent

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import tw.hoonsor.voicehub.ai.AiException
import tw.hoonsor.voicehub.ai.ChatMessage
import tw.hoonsor.voicehub.ai.LlmClient
import tw.hoonsor.voicehub.ai.Plan
import tw.hoonsor.voicehub.ai.PlanParseException
import tw.hoonsor.voicehub.ai.PlannedCall
import tw.hoonsor.voicehub.ai.Planner
import tw.hoonsor.voicehub.data.Settings
import tw.hoonsor.voicehub.dispatch.DispatchTrigger
import tw.hoonsor.voicehub.calendar.CalendarVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

/**
 * 一句話的完整處理流程：
 * 1. AI 把話轉成動作（主力 MiniMax → 備援 Groq → 離線句型）
 * 2. 依序執行；destructive 先問、AMBIGUOUS 請倬選、NEEDS_UI 開畫面
 * 3. 有失敗或需要解讀資料時，把結果再給 AI 一輪，產生口語回報
 */
class Orchestrator(
    private val context: Context,
    private val settings: Settings,
    private val registry: ToolRegistry,
) {
    enum class Phase { THINKING, EXECUTING }

    sealed interface Event {
        data class PhaseChanged(val phase: Phase) : Event
        data class ActionDone(val title: String, val result: AgentResult) : Event
        data class Notice(val text: String) : Event
        /**
         * 等很久之前先唸的過場（問電腦約 30～90 秒：「我去查一下，大概一分鐘」）。
         * 對話畫面顯示並用手機內建聲音唸，不等唸完；最後的回覆會等過場唸完才唸。
         */
        data class Interim(val text: String) : Event
    }

    data class Reply(
        val text: String,
        /** 有動作跳到其他 APP，對話視窗可以收起 */
        val leavesApp: Boolean = false,
        /** 回覆是問句，應自動再聽 */
        val expectsAnswer: Boolean = false,
        /** 正在等確認 */
        val confirming: Boolean = false,
        /** 內容含個人資料（行事曆）：只用手機內建聲音唸、不記進給 AI 的對話紀錄 */
        val private: Boolean = false,
        /** APP 稍後要點畫面（方格點擊、滑動）：對話視窗要立刻收起、不唸回覆，不然點到的是對話視窗 */
        val closeNow: Boolean = false,
        /** 電腦 A 語音總機的回覆（可能含公務內容）：強制只用手機內建 TTS，不管「行程用雲端聲音」開關；不進給 AI 的對話紀錄 */
        val localOnly: Boolean = false,
    )

    private data class Pending(val call: PlannedCall, val token: String, val utterance: String)

    private var pending: Pending? = null
    /** 用說的新增／修改／刪除行程，等倬說「確定」 */
    private var calPending: CalendarVoice.Op? = null
    private val calendarVoice = CalendarVoice(context, settings)
    private val bridge = tw.hoonsor.voicehub.bridge.SessionBridgeClient({ settings.bridgeBaseUrl }, onLog = { tw.hoonsor.log.HLog.i("總機", it) })
    /** 語音總機反問「第一個還是第二個？」後的 2 分鐘待選 */
    private val bridgePick = tw.hoonsor.voicehub.bridge.SessionBridgePick()
    /** 接續對話：電腦端唸回要傳的話後 2 分鐘內等「確定」 */
    private val bridgeConfirm = tw.hoonsor.voicehub.bridge.SessionBridgeConfirm()
    /** 最近一次「跟〈對象〉說…」的對象：反問第幾個、選完才回 awaiting_confirm 時，用來組「〈對象〉最新回應」提示 */
    private var messageTarget: String? = null
    /**
     * 切換／打開視窗時電腦端反問第幾個：選完之後要接著做的事（切換後送訊息、打開 Claude App）。
     * 只在緊接著的「第幾個」用一次；說了別的話就清掉。
     */
    private var afterPick: AfterPick? = null
    /**
     * 短期記憶（倬 2026-12-15：剛問完電腦 A，接著問「現在可以回覆了嗎」，AI 不知道剛剛在問什麼就亂答）：
     * 記住最近一次語音總機查詢怎麼重問；5 分鐘內說「好了嗎／現在呢／結果呢／再問一次」就本機重問，不經 AI。
     * 只重問「讀」的查詢；接續對話不會重送訊息，改成問那個對話的狀況。
     */
    private var lastBridge: (suspend () -> tw.hoonsor.voicehub.bridge.SessionBridgeClient.Answer)? = null
    private var lastBridgeAt = 0L
    /** 剛剛那個是「問電腦」（要等很久）：重問前先唸過場 */
    private var lastBridgeSlow = false
    /** 電腦端附的目前對話內容（v0.41.0）：30 分鐘內有效，切換就換新，給 AI 追問用、也決定「問它」成不成立 */
    private val sessionCtx = tw.hoonsor.voicehub.bridge.SessionContextMemory()

    private sealed interface AfterPick {
        data class Message(val text: String, val target: String) : AfterPick
        data object Open : AfterPick
        /** 問電腦時電腦端反問第幾個：選完電腦端會接著回答，要等比較久 */
        data object Ask : AfterPick
    }
    /** 只說了「派工」或「專案規劃」沒講內容，下一句話就是內容；記住是哪一種 */
    private var awaitingDispatch: DispatchTrigger.Request? = null
    private val history = ArrayDeque<ChatMessage>()

    val hasPending get() = pending != null || calPending != null || bridgeConfirm.active

    fun reset() {
        pending = null
        calPending = null
        awaitingDispatch = null
        bridgePick.clear()
        bridgeConfirm.clear()
        messageTarget = null
        afterPick = null
        lastBridge = null
        sessionCtx.clear()
        history.clear()
    }

    private fun rememberBridge(slow: Boolean = false, retry: (suspend () -> tw.hoonsor.voicehub.bridge.SessionBridgeClient.Answer)?) {
        lastBridge = retry
        lastBridgeSlow = slow && retry != null
        lastBridgeAt = System.currentTimeMillis()
    }

    /**
     * 電腦對話內容能不能給 AI：設定開著、而且主力與備援都不是大陸廠牌雲端（AI-PROFILE §4）。
     * 不能時：不附內容、不提供 bridge_ask、語音總機的回覆照舊用佔位字記進對話紀錄。
     */
    private fun aiSeesBridge(): Boolean = tw.hoonsor.voicehub.ai.ProviderPolicy.sessionContextAllowed(
        settings.bridgeAiContext,
        settings.llmBaseUrl,
        if (settings.fallbackEnabled) settings.groqBaseUrl else null,
    )

    private fun statusQuery(target: String?) =
        tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Query(tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Kind.STATUS, target?.takeIf { it.isNotBlank() })

    /** 打開對話視窗時呼叫：先叫醒電腦 A 的語音總機（沒設定網址就什麼都不做） */
    suspend fun warmBridge() = bridge.warm()

    suspend fun handle(utterance: String, onEvent: (Event) -> Unit): Reply {
        // 接續對話等確認中（2 分鐘）：肯定才送出；短句否定不打電腦；說別的話就放棄確認、照常處理
        bridgeConfirm.take(utterance)?.let { d ->
            if (!d.confirmed) {
                messageTarget = null
                return remember(utterance, Reply(tw.hoonsor.voicehub.bridge.SessionBridgeClient.MESSAGE_CANCEL_SPEECH, private = true, localOnly = true))
            }
            onEvent(Event.PhaseChanged(Phase.EXECUTING))
            val q = statusQuery(d.target)
            rememberBridge { bridge.askForAnswer(q) }
            return bridgeReply(utterance, bridge.confirmMessage(d.target))
        }
        // 語音總機剛反問「第一個還是第二個？」：2 分鐘內說「第一個」就回答它；說別的話待選就清掉、照常處理
        val picked = bridgePick.take(utterance)
        if (picked != null && customCall(utterance) == null) return askBridge(utterance, picked, onEvent)
        afterPick = null
        lastBridge?.let { retry ->
            if (System.currentTimeMillis() - lastBridgeAt <= BRIDGE_RETRY_MS &&
                tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.isRetry(utterance) && customCall(utterance) == null
            ) {
                onEvent(Event.PhaseChanged(Phase.EXECUTING))
                if (lastBridgeSlow) onEvent(Event.Interim(tw.hoonsor.voicehub.bridge.SessionBridgeClient.ASK_WAIT_SPEECH))
                lastBridgeAt = System.currentTimeMillis()
                return bridgeReply(utterance, retry())
            }
        }
        calPending?.let { op ->
            calPending = null
            when {
                // 「取消後天的朝會」是新指令，不是回答；只有短句才算否定
                OfflineParser.isNegative(utterance) && OfflineParser.normalize(utterance).length <= 6 ->
                    return remember(utterance, Reply("好，行事曆沒有變動。", private = true))
                OfflineParser.isAffirmative(utterance) -> {
                    onEvent(Event.PhaseChanged(Phase.EXECUTING))
                    val r = withContext(Dispatchers.IO) { calendarVoice.run(op) }
                    val result = r.fold({ AgentResult.ok(it) }, { AgentResult.fail(AgentApi.INTERNAL, it.message ?: it.javaClass.simpleName) })
                    onEvent(Event.ActionDone(op.label, result))
                    val text = r.getOrElse { "沒辦法寫入行事曆：${it.message}" }
                    return remember(utterance, Reply(text, private = true))
                }
                else -> Unit // 講了別的事：放棄確認，當新指令處理
            }
        }
        pending?.let { p ->
            when {
                OfflineParser.isNegative(utterance) -> {
                    pending = null
                    return remember(utterance, Reply("好，已取消。"))
                }
                OfflineParser.isAffirmative(utterance) -> {
                    pending = null
                    return confirm(p, onEvent)
                }
                else -> pending = null // 講了別的事：放棄確認，當新指令處理
            }
        }

        // 語音派工：本機規則判斷、原話直送，不經 AI（規格要求不在 APP 端改寫）
        awaitingDispatch?.let { waiting ->
            awaitingDispatch = null
            if (OfflineParser.isNegative(utterance) && utterance.length <= 6) {
                return remember(utterance, Reply(if (waiting.planning) "好，先不規劃。" else "好，不派工了。"))
            }
            // 專案規劃：直接請電腦 A 開新專案（連不到才退回收件匣）
            if (waiting.planning) return planProject(utterance, utterance.trim(), onEvent)
            val text = waiting.copy(text = utterance.trim()).payload
            return runDirect(utterance, "dispatch_send", JSONObject().put("text", text), onEvent)
        }
        // 本機句型：順序與理由都寫在路由表 IntentRouter.RULES。處理器放手（回 null）就換下一條對上的規則，全部放手才問 AI
        val cur = sessionCtx.current
        val input = IntentRouter.Input(
            utterance = utterance,
            now = LocalDateTime.now(),
            places = Places.parse(settings.places),
            customMatched = customCall(utterance) != null,
            hasCurrentSession = sessionCtx.hasCurrent,
            currentSessionNames = cur?.let { listOf(it.title) + it.aliases }.orEmpty(),
        )
        for (hit in IntentRouter.matches(input)) {
            routeTo(utterance, hit.route, onEvent)?.let { return it }
        }

        onEvent(Event.PhaseChanged(Phase.THINKING))
        val base = mutableListOf(ChatMessage("system", Planner.systemPrompt(registry.catalogs.value, LocalDateTime.now(), Places.parse(settings.places).keys)))
        base += history
        base += ChatMessage("user", utterance)
        // 倬剛剛在看的電腦 A 對話內容：每次臨時加，不存進 history（v0.41.0 第一層）
        val aiCtx = aiSeesBridge()
        val messages = Planner.withSessionContext(base, if (aiCtx) sessionCtx.current else null, aiCtx, registry.selfPackage).toMutableList()

        var offline = false
        var plan: Plan = try {
            val raw = complete(messages)
            messages += ChatMessage("assistant", raw)
            Planner.parsePlan(raw)
        } catch (e: Exception) {
            if (e !is AiException && e !is PlanParseException) throw e
            val call = OfflineParser.parse(utterance)
                ?: return Reply("AI 目前連不上（${e.message}），這句話離線模式也聽不懂。")
            offline = true
            onEvent(Event.Notice("AI 連不上，改用離線模式"))
            Plan("", listOf(PlannedCall(registry.selfPackage, call.action, call.params)))
        }
        plan = adjusted(plan, utterance)

        var leaves = false
        var round = 0
        var dispatchRetried = false
        while (true) {
            // AI 想派工但倬沒說「派工」：退回請 AI 重想一次；還是要派工就拿掉，不送單
            if (plan.calls.any { it.action == "dispatch_send" } && !DispatchTrigger.aiMayDispatch(utterance)) {
                if (!dispatchRetried && !offline) {
                    dispatchRetried = true
                    messages += ChatMessage("user", Planner.NO_DISPATCH_HINT)
                    plan = try {
                        val raw = complete(messages)
                        messages += ChatMessage("assistant", raw)
                        adjusted(Planner.parsePlan(raw), utterance)
                    } catch (e: Exception) {
                        Plan("", emptyList())
                    }
                    continue
                }
                val rest = plan.calls.filter { it.action != "dispatch_send" }
                plan = if (rest.isEmpty()) Plan("這句我不確定要做什麼。要送派工單的話，請在句子裡說「派工」。", emptyList()) else plan.copy(calls = rest)
            }
            // AI 要問電腦（第二層）：只在可以給 AI 看對話內容時接受；一次只做這一件（要等 30～90 秒）
            plan.calls.firstOrNull { it.action == Planner.BRIDGE_ASK }?.let { c ->
                val q = Planner.bridgeAskQuestion(c)
                if (aiCtx && q != null) return askComputer(utterance, q, "", onEvent)
                plan = plan.copy(calls = plan.calls.filter { it.action != Planner.BRIDGE_ASK })
            }
            if (plan.calls.isEmpty()) {
                val text = plan.say.ifBlank { "嗯，我沒聽懂，可以再說一次嗎？" }
                return remember(utterance, Reply(text, leaves, expectsAnswer = isQuestion(text)))
            }
            onEvent(Event.PhaseChanged(Phase.EXECUTING))
            val results = mutableListOf<Pair<PlannedCall, AgentResult>>()
            for (call in plan.calls) {
                val r = registry.execute(call.target, call.action, call.params, utterance = utterance).let { r ->
                    val note = if (r.ok) AlarmRouting.fallbackNote(call.action, registry.resolve(call.target, call.action)?.builtin == true, utterance) else null
                    if (note == null) r else r.copy(summary = r.summary.ifBlank { "${titleOf(call)}完成" } + "；" + note)
                }
                onEvent(Event.ActionDone(titleOf(call), r))
                results += call to r
                if (r.data?.optBoolean("leavesApp") == true && !waitsNext(call, r)) leaves = true
                when (r.errorCode) {
                    AgentApi.NEEDS_CONFIRMATION -> {
                        val token = r.errorData?.optString("confirmToken").orEmpty()
                        pending = Pending(call, token, utterance)
                        val q = r.errorMessage?.ifBlank { null } ?: "「${titleOf(call)}」無法復原"
                        return remember(utterance, Reply("$q，確定要執行嗎？", leaves, expectsAnswer = true, confirming = true))
                    }
                    AgentApi.NEEDS_UI -> if (openUi(r)) leaves = true
                }
                if (!r.ok && r.errorCode != AgentApi.NEEDS_UI) break // 前一步失敗就不做後面的
            }

            // 派工的回覆一律照伺服器的 message 唸，不再交給 AI 改寫
            val private = results.any { it.first.action in BuiltinCatalog.PRIVATE_ACTIONS }
            val needsFollowUp = !offline && !private && round < 2 && results.none { it.first.action in BuiltinCatalog.DISPATCH_ACTIONS } && results.any { (c, r) ->
                (!r.ok && r.errorCode != AgentApi.NEEDS_UI) ||
                    (registry.riskOf(c.target, c.action) == Risk.READ && registry.catalogFor(c.target)?.builtin != true) ||
                    c.action == "app_list"
            }
            if (!needsFollowUp) {
                return remember(utterance, Reply(localSummary(results), leaves, expectsAnswer = results.any { !it.second.ok || waitsNext(it.first, it.second) }, private = private, closeNow = results.any { GridPhrase.closesNow(it.second.ok, it.second.data) }))
            }

            onEvent(Event.PhaseChanged(Phase.THINKING))
            messages += ChatMessage("user", Planner.resultsMessage(results))
            plan = try {
                val raw = complete(messages)
                messages += ChatMessage("assistant", raw)
                adjusted(Planner.parsePlan(raw), utterance)
            } catch (e: Exception) {
                return remember(utterance, Reply(localSummary(results), leaves))
            }
            round++
        }
    }

    /** 指令模式（背景收音、不出聲）處理一句話的結果 */
    sealed interface CommandOutcome {
        /** 不是指令（聊天、聽不懂）：什麼都不做 */
        data object Ignored : CommandOutcome
        /** [speak]：全部都是查詢型（Risk.READ，例如查行程）的動作，結果是要給人聽的，指令模式會唸出來 */
        data class Done(val summary: String, val speak: Boolean = false) : CommandOutcome
        data class Failed(val message: String) : CommandOutcome
        /** 聽懂了，但不是安全可復原的動作（或要確認）：不執行 */
        data class Blocked(val reason: String) : CommandOutcome
    }

    /**
     * 指令模式：背景一直收音，聽到的每一句都會進來，所以要很保守。
     * 1. 方格、常用簡單指令在手機上比對（不問 AI）。
     * 2. [allowAi] 而且句子看起來像指令（[tw.hoonsor.voicehub.command.CommandRules.looksLikeCommand]）才問 AI；
     *    提示 AI 這可能只是聊天，不確定就不要做事。
     * 3. 只執行 read／reversible 的動作；要確認、會刪資料、派工一律不做（回 Blocked）。
     * 不寫進對話紀錄、不改對話中的待確認狀態，跟對話畫面互不影響。
     */
    suspend fun command(utterance: String, allowAi: Boolean): CommandOutcome {
        val custom = customCall(utterance)
        val local = custom ?: gridCall(utterance) ?: fastCall(utterance)
        val calls: List<PlannedCall> = if (local != null) listOf(local) else {
            if (!tw.hoonsor.voicehub.command.CommandRules.looksLikeCommand(utterance)) return CommandOutcome.Ignored
            // 刪除、送出這類：離線也要亮黃燈讓倬知道聽到了但不做（不問 AI）
            if (tw.hoonsor.voicehub.command.CommandRules.isDestructive(utterance)) {
                return CommandOutcome.Blocked("聽起來會刪除或送出東西，指令模式不做；要做請叫出語音總控對話")
            }
            if (!allowAi) return CommandOutcome.Ignored
            val messages = listOf(
                ChatMessage("system", Planner.systemPrompt(registry.catalogs.value, LocalDateTime.now(), Places.parse(settings.places).keys)),
                ChatMessage("system", tw.hoonsor.voicehub.command.CommandRules.AI_HINT),
                ChatMessage("user", utterance),
            )
            val plan = try {
                adjusted(Planner.parsePlan(complete(messages)), utterance)
            } catch (e: Exception) {
                if (e is PlanParseException) return CommandOutcome.Blocked("AI 沒給出可以執行的動作，沒做")
                if (e !is AiException) throw e
                return CommandOutcome.Failed("AI 連不上（${e.message}）")
            }
            plan.calls
        }
        if (calls.isEmpty()) return CommandOutcome.Ignored
        if (custom != null && registry.resolve(custom.target, custom.action) == null) {
            return CommandOutcome.Failed("自訂指令綁的動作找不到（APP 沒裝、沒開放或改版了）")
        }
        calls.firstOrNull { !commandAllowed(it) }?.let { c ->
            return CommandOutcome.Blocked("「${titleOf(c)}」不是可以復原的動作，指令模式不執行")
        }
        val results = mutableListOf<Pair<PlannedCall, AgentResult>>()
        for (call in calls) {
            val r = registry.execute(call.target, call.action, call.params, utterance = utterance)
            results += call to r
            when {
                r.errorCode == AgentApi.NEEDS_CONFIRMATION -> return CommandOutcome.Blocked("「${titleOf(call)}」要先確認，指令模式不執行")
                r.errorCode == AgentApi.NEEDS_UI -> openUi(r)
                !r.ok -> return CommandOutcome.Failed(r.errorMessage?.ifBlank { null } ?: "${titleOf(call)}失敗")
            }
        }
        val readOnly = calls.all { registry.riskOf(it.target, it.action) == Risk.READ }
        return CommandOutcome.Done(localSummary(results), speak = readOnly)
    }

    /**
     * 路由表（[IntentRouter.RULES]）對上的規則在這裡執行。回 null＝放手：句子對上了但現在做不了，交給下一條對上的規則。
     * 語音總機的回覆可能含公務內容：只用內建 TTS、不進對話紀錄（D3，見 bridgeReply）。
     */
    private suspend fun routeTo(utterance: String, route: IntentRouter.Route, onEvent: (Event) -> Unit): Reply? = when (route) {
        is IntentRouter.Route.DispatchStatus -> runDirect(utterance, "dispatch_status", JSONObject().put("id", route.id), onEvent)
        IntentRouter.Route.DispatchList -> runDirect(utterance, "dispatch_status", JSONObject(), onEvent)
        // 「切換至鍵盤視窗，告訴我目前狀況」「打開鍵盤視窗」「把它的暱稱設成鍵盤」（v0.40.0）
        is IntentRouter.Route.BridgeCommand -> bridgeCommand(utterance, route.command, onEvent)
        // 「跟語音總控說：把測試跑一遍」「跟它說…」（它＝目前對話）：接續電腦 A 上的對話（電腦端會先唸回、等確認才送）
        is IntentRouter.Route.BridgeMessage -> {
            val m = route.message
            onEvent(Event.PhaseChanged(Phase.EXECUTING))
            messageTarget = m.target
            val q = statusQuery(m.target)
            rememberBridge { bridge.askForAnswer(q) }      // 不重送訊息，只問狀況
            bridgeReply(utterance, bridge.sendMessage(m))
        }
        is IntentRouter.Route.BridgeQuery -> askBridge(utterance, route.query, onEvent)
        // 「問它〈問題〉」：電腦上的 Claude 讀檔回答（第二層，v0.41.0）。不受「讓 AI 看電腦對話內容」開關影響（回答的是電腦上的 Claude）
        is IntentRouter.Route.BridgeAsk -> askComputer(utterance, route.ask.question, route.ask.target, onEvent)
        is IntentRouter.Route.Dispatch -> {
            val req = route.request
            when {
                req.text.isEmpty() -> {
                    awaitingDispatch = req
                    val ask = if (req.planning) "好，請說你的想法，想做什麼、給誰用都可以。" else "好，要派什麼工？請直接說需求。"
                    remember(utterance, Reply(ask, expectsAnswer = true))
                }
                // 專案規劃：直接請電腦 A 開新專案（連不到才退回收件匣）
                req.planning -> planProject(utterance, req.text, onEvent)
                else -> runDirect(utterance, "dispatch_send", JSONObject().put("text", req.payload), onEvent)
            }
        }
        // 「行事曆新增明天下午兩點考績會」「把明天的考績會改到三點」「取消後天的朝會」：手機上解析，先確認再寫入
        IntentRouter.Route.CalendarEdit -> when (val p = withContext(Dispatchers.IO) { calendarVoice.plan(utterance) }) {
            is CalendarVoice.Ask -> {
                calPending = p.op
                remember(utterance, Reply(p.text, expectsAnswer = true, confirming = true, private = true))
            }
            is CalendarVoice.Say -> remember(utterance, Reply(p.text, expectsAnswer = p.retry, private = true))
            null -> null    // 沒權限而且沒講「行事曆」：放手
        }
        is IntentRouter.Route.CalendarAgenda -> runDirect(utterance, "calendar_agenda", JSONObject().put("day", route.day), onEvent)
        is IntentRouter.Route.PlaceShortcut -> runDirect(utterance, "map_navigate", JSONObject().put("destination", route.name), onEvent)
        is IntentRouter.Route.PlaceGoTo -> runDirect(utterance, "map_navigate", JSONObject().put("destination", route.place), onEvent)
        is IntentRouter.Route.CommandMode -> runDirect(utterance, if (route.on) "command_mode_on" else "command_mode_off", JSONObject(), onEvent)
        // 要確認的自訂動作照樣會問（runFast 遇到 NEEDS_CONFIRMATION 走一般流程）
        IntentRouter.Route.Custom -> customCall(utterance)?.let { runFast(utterance, it, onEvent) }
        is IntentRouter.Route.Grid -> gridCallFor(route.call)?.let { runFast(utterance, it, onEvent) }
        is IntentRouter.Route.Fast -> fastCallFor(route.call, utterance)?.let { runFast(utterance, it, onEvent) }
    }

    /** 自訂語音指令（設定 › 自訂語音指令）：說法完全符合才算 */
    private fun customCall(utterance: String): PlannedCall? {
        val c = tw.hoonsor.voicehub.command.CustomCommands.match(utterance, tw.hoonsor.voicehub.command.CustomCommands.parse(settings.customCommands))
            ?: return null
        return PlannedCall(c.target, c.action, JSONObject(c.params.toString()))
    }

    /** 指令模式只做唯讀與可復原的動作；派工會送出去、叫出對話畫面另有開關，都不在這裡做 */
    private fun commandAllowed(c: PlannedCall): Boolean =
        tw.hoonsor.voicehub.command.CommandRules.riskAllowed(registry.riskOf(c.target, c.action)) &&
            c.action !in BuiltinCatalog.DISPATCH_ACTIONS && c.action !in tw.hoonsor.voicehub.command.CommandRules.NOT_IN_COMMAND_MODE

    /** 鬧鐘／計時改送倬的鬧鐘、套用一次性規則（AlarmRouting） */
    private fun adjusted(plan: Plan, utterance: String): Plan =
        plan.copy(calls = plan.calls.map { AlarmRouting.adjust(it, registry.catalogs.value, utterance) })

    /** 本機就能確定的指令；開 APP 要找得到很像的 APP 才算 */
    private fun fastCall(utterance: String): PlannedCall? = FastPath.match(utterance)?.let { fastCallFor(it, utterance) }

    private fun fastCallFor(c: OfflineParser.Call, utterance: String): PlannedCall? {
        if (c.action == "app_open") {
            val entry = FastPath.confidentApp(c.params.getString("name"), runCatching { registry.builtin.launchableApps() }.getOrDefault(emptyList()))
                ?: return null
            // 直接用找到的 APP 名稱開，避免同一個名稱再比對一次出現不同結果
            return PlannedCall(registry.selfPackage, "app_open", JSONObject().put("name", entry.label))
        }
        return AlarmRouting.adjust(PlannedCall(registry.selfPackage, c.action, c.params), registry.catalogs.value, utterance)
    }

    /**
     * 方格句型：手機上有開放 grid_* 動作的 APP（手勢精靈）才走這裡，沒有就照常交給 AI。
     * 正式版與 LAB 版都裝時用正式版。
     */
    private suspend fun gridCall(utterance: String): PlannedCall? = GridPhrase.match(utterance)?.let { gridCallFor(it) }

    private suspend fun gridCallFor(c: OfflineParser.Call): PlannedCall? {
        fun owner() = registry.catalogs.value.filter { !it.builtin && it.action(c.action) != null }
            .sortedBy { if (it.packageName.endsWith(".lab") || it.packageName.endsWith(".debug")) 1 else 0 }
            .firstOrNull()
        // 剛叫出來時各 APP 的動作清單可能還沒載完（第一句就說方格會被當成開 APP），先重抓一次
        val o = owner() ?: run { runCatching { registry.refresh() }; owner() } ?: return null
        return PlannedCall(o.packageName, c.action, c.params)
    }

    private suspend fun runFast(utterance: String, call: PlannedCall, onEvent: (Event) -> Unit): Reply {
        onEvent(Event.PhaseChanged(Phase.EXECUTING))
        val r = registry.execute(call.target, call.action, call.params, utterance = utterance).let { r ->
            val note = if (r.ok) AlarmRouting.fallbackNote(call.action, registry.resolve(call.target, call.action)?.builtin == true, utterance) else null
            if (note == null) r else r.copy(summary = r.summary.ifBlank { "${titleOf(call)}完成" } + "；" + note)
        }
        onEvent(Event.ActionDone(titleOf(call), r))
        if (r.errorCode == AgentApi.NEEDS_UI) openUi(r)
        val next = waitsNext(call, r)
        return remember(utterance, Reply(localSummary(listOf(call to r)), r.data?.optBoolean("leavesApp") == true && !next, expectsAnswer = !r.ok || next, closeNow = GridPhrase.closesNow(r.ok, r.data)))
    }

    /**
     * 做完要接著聽下一句的動作：叫出方格後使用者一定接著說「點擊 5 之 9」，
     * 所以就算 APP 回 leavesApp 也不收起對話視窗（方格疊在最上層，看得到編號）。
     * 其他 APP 也可以在結果的 data 放 expectsAnswer=true 要求接著聽（選用，舊版 APP 不受影響）。
     */
    private fun waitsNext(call: PlannedCall, r: AgentResult): Boolean = GridPhrase.waitsNext(call.action, r.ok, r.data)

    /** 不經 AI 直接執行一個內建動作，回覆就是動作的 summary（派工時＝伺服器的 message） */
    private suspend fun runDirect(utterance: String, action: String, params: JSONObject, onEvent: (Event) -> Unit): Reply {
        onEvent(Event.PhaseChanged(Phase.EXECUTING))
        val call = PlannedCall(registry.selfPackage, action, params)
        val r = registry.execute(call.target, action, params, utterance = utterance)
        onEvent(Event.ActionDone(titleOf(call), r))
        return remember(utterance, Reply(localSummary(listOf(call to r)), r.data?.optBoolean("leavesApp") == true, private = action in BuiltinCatalog.PRIVATE_ACTIONS))
    }

    private suspend fun confirm(p: Pending, onEvent: (Event) -> Unit): Reply {
        onEvent(Event.PhaseChanged(Phase.EXECUTING))
        val r = registry.execute(p.call.target, p.call.action, p.call.params, confirmToken = p.token, utterance = p.utterance)
        onEvent(Event.ActionDone(titleOf(p.call), r))
        val leaves = r.data?.optBoolean("leavesApp") == true || (r.errorCode == AgentApi.NEEDS_UI && openUi(r))
        return remember("確定", Reply(localSummary(listOf(p.call to r)), leaves))
    }

    /** 不再問 AI，直接用各動作的 summary 組回覆 */
    private fun localSummary(results: List<Pair<PlannedCall, AgentResult>>): String {
        val parts = results.map { (c, r) ->
            when {
                r.ok -> r.summary.ifBlank { "${titleOf(c)}完成" }
                // 派工的錯誤訊息已是規格指定的完整句子
                c.action in BuiltinCatalog.DISPATCH_ACTIONS -> r.errorMessage.orEmpty()
                r.errorCode == AgentApi.AMBIGUOUS -> {
                    val cands = r.errorData?.optJSONArray("candidates")
                    val list = cands?.let { a -> (0 until a.length()).joinToString("、") { i -> a.optJSONObject(i)?.optString("name") ?: a.optString(i) } }
                    "${r.errorMessage}" + (list?.let { "：$it，要哪一個？" } ?: "")
                }
                r.errorCode == AgentApi.NEEDS_UI -> r.errorMessage?.ifBlank { null } ?: "已打開畫面，請在畫面上完成"
                else -> "沒辦法${titleOf(c)}：${r.errorMessage}"
            }
        }
        return parts.joinToString("；").ifBlank { "完成" }
    }

    private fun openUi(r: AgentResult): Boolean {
        val uri = r.errorData?.optString("intentUri")?.takeIf { it.isNotBlank() } ?: return false
        return runCatching {
            context.startActivity(Intent.parseUri(uri, Intent.URI_INTENT_SCHEME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    private fun titleOf(call: PlannedCall): String =
        registry.resolve(call.target, call.action)?.action(call.action)?.title ?: call.action

    private fun isQuestion(text: String) = text.trimEnd().let { it.endsWith("？") || it.endsWith("?") || it.endsWith("嗎") }

    /**
     * 打語音總機並唸回覆。回覆可能含公務內容：一律 private＋localOnly（只用內建 TTS、不進對話紀錄、不寫 Log 內容）。
     * 伺服器反問第幾個時記住待選 2 分鐘，並自動再聽。
     */
    private suspend fun askBridge(utterance: String, q: tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Query, onEvent: (Event) -> Unit): Reply {
        onEvent(Event.PhaseChanged(Phase.EXECUTING))
        // 只有「選第幾個」可能是接續對話的後續；其他查詢就跟之前的「跟〈對象〉說」無關
        if (q.kind != tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Kind.PICK) {
            messageTarget = null
            afterPick = null
            rememberBridge { bridge.askForAnswer(q) }
        }
        val pickForAsk = q.kind == tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Kind.PICK && afterPick == AfterPick.Ask
        if (pickForAsk) onEvent(Event.Interim(tw.hoonsor.voicehub.bridge.SessionBridgeClient.ASK_WAIT_SPEECH))
        val a = if (pickForAsk) bridge.askForAnswer(q, tw.hoonsor.voicehub.bridge.SessionBridgeClient.ASK_TIMEOUT_MS) else bridge.askForAnswer(q)
        val next = afterPick
        if (q.kind == tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Kind.PICK && next != null) {
            // 說了不存在的號碼：電腦端還在等，繼續記著要接著做的事
            if (a.awaitingPick) return bridgeReply(utterance, a)
            afterPick = null
            when (next) {
                // 切換選好了：接著走接續對話的確認流程（q 空白＝剛切換的目前對話）
                is AfterPick.Message -> if (a.ok) return sendToCurrent(utterance, next.text, next.target)
                AfterPick.Open -> return openReply(utterance, a)
                AfterPick.Ask -> Unit
            }
        }
        return bridgeReply(utterance, a)
    }

    /**
     * 切換對話、打開視窗、暱稱（電腦端 session-bridge v0.5.0）。回覆一律 private＋localOnly。
     * - 切換＋「跟它說〈內容〉」：切換成功才送 message（q 空白），電腦端唸回「要跟…送出嗎？」等確認；反問第幾個時選完再送。
     * - 打開視窗：電腦端回 url 才打開 Claude App；沒有 url（沒開 Remote Control）只唸 speak。
     */
    private suspend fun bridgeCommand(utterance: String, c: tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Command, onEvent: (Event) -> Unit): Reply {
        onEvent(Event.PhaseChanged(Phase.EXECUTING))
        messageTarget = null
        afterPick = null
        return when (c) {
            is tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Command.Switch -> {
                val status = c.follow == tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Follow.STATUS
                val a = bridge.switchTo(c.target, status)
                // 切換成功：換成新對話的內容（沒附內容＝舊的不能再用，但「問它」仍指這個對話）
                if (a.ok) sessionCtx.replace(a.context)
                // 切換成功：之後重問＝問目前對話狀況；沒成功（逾時）：重問＝再切換一次（切換本身可以重複做）
                val target = c.target
                rememberBridge(retry = if (a.ok) ({ bridge.askForAnswer(statusQuery(null)) }) else ({ bridge.switchTo(target, true) }))
                val text = c.text
                when {
                    text == null -> bridgeReply(utterance, a)
                    a.awaitingPick -> {
                        afterPick = AfterPick.Message(text, c.target)
                        bridgeReply(utterance, a)
                    }
                    a.ok -> sendToCurrent(utterance, text, c.target)
                    else -> bridgeReply(utterance, a)
                }
            }
            is tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Command.Open -> {
                rememberBridge(retry = null)
                val a = bridge.openSession(c.target)
                if (a.awaitingPick) afterPick = AfterPick.Open
                openReply(utterance, a)
            }
            is tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Command.Alias -> {
                rememberBridge { bridge.alias(c) }               // 加同一個暱稱兩次電腦端會說「本來就有」
                bridgeReply(utterance, bridge.alias(c))
            }
        }
    }

    /** 切換後「跟它說〈內容〉」：送 q 空白（目前對話）；[target] 只用來組「〈對象〉最新回應」提示 */
    private suspend fun sendToCurrent(utterance: String, text: String, target: String): Reply {
        messageTarget = target
        return bridgeReply(utterance, bridge.sendMessage(tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Message("", text)))
    }

    /**
     * 問電腦（第二層）：POST /sessions/ask，電腦上的 Claude 讀對話紀錄＋專案檔案（只讀）回答，約 30～90 秒。
     * 先用 [Event.Interim] 唸「我去查一下，大概一分鐘」再等；結果 private＋localOnly。只讀，「好了嗎／再問一次」可以重問。
     */
    private suspend fun askComputer(utterance: String, question: String, target: String, onEvent: (Event) -> Unit): Reply {
        onEvent(Event.PhaseChanged(Phase.EXECUTING))
        messageTarget = null
        afterPick = null
        onEvent(Event.Interim(tw.hoonsor.voicehub.bridge.SessionBridgeClient.ASK_WAIT_SPEECH))
        rememberBridge(slow = true) { bridge.askQuestion(question, target) }
        val a = bridge.askQuestion(question, target)
        if (a.awaitingPick) afterPick = AfterPick.Ask
        return bridgeReply(utterance, a)
    }

    /** 打開視窗的回覆：有 url 就打開 Claude App（跟專案規劃以前一樣，優先 Claude App） */
    private fun openReply(utterance: String, a: tw.hoonsor.voicehub.bridge.SessionBridgeClient.Answer): Reply {
        val url = a.url
        if (a.awaitingPick || !a.ok || url == null) return bridgeReply(utterance, a)
        bridgePick.clear()
        bridgeConfirm.clear()
        messageTarget = null
        val opened = openSessionUrl(url)
        return remember(utterance, Reply(a.speech, leavesApp = opened, private = true, localOnly = true))
    }

    /**
     * 語音總機回應 → 回覆：反問第幾個時記住待選、要確認時記住等確認（各 2 分鐘），兩種都自動再聽。
     * 一律 private＋localOnly（只用內建 TTS、不進對話紀錄）。
     */
    private fun bridgeReply(utterance: String, a: tw.hoonsor.voicehub.bridge.SessionBridgeClient.Answer): Reply {
        a.context?.let { sessionCtx.replace(it) }
        if (a.awaitingPick) bridgePick.arm() else bridgePick.clear()
        if (a.awaitingConfirm) bridgeConfirm.arm(messageTarget) else bridgeConfirm.clear()
        if (!a.awaitingPick && !a.awaitingConfirm) messageTarget = null
        return remember(
            utterance,
            Reply(a.speech, expectsAnswer = a.awaitingPick || a.awaitingConfirm, confirming = a.awaitingConfirm, private = true, localOnly = true),
        )
    }

    /**
     * 專案規劃（倬 2026-12-12：用語音總控直接下指令就代表要直接做，不要再經過派工收件匣；規劃稿 M2）：
     * POST /projects/open 請電腦 A 建資料夾、啟動 Claude。[idea] 是去掉觸發詞的想法原文，不加【專案規劃】前綴。
     * - 成功：只唸電腦端的 speak（會告訴倬之後怎麼問進度），**不再自動打開 Claude App**
     *   （倬 2026-12-15：最終目標是全程語音；想看自己開或說「打開〈對話〉視窗」）。url 保留不用。
     * - 連得到但失敗（CLI 登出、太多專案…）：只唸 speak，不改送收件匣（收件匣一樣會失敗）。
     * - 連不到電腦 A：退回原本的派工收件匣（加前綴），先唸「已改送派工收件匣」再接收件匣的結果（決定 D5）。
     * 電腦端回覆可能含公務內容：private＋localOnly，跟語音總機一致。
     */
    private suspend fun planProject(utterance: String, idea: String, onEvent: (Event) -> Unit): Reply {
        onEvent(Event.PhaseChanged(Phase.EXECUTING))
        val r = bridge.openProject(idea)
        return when (tw.hoonsor.voicehub.bridge.SessionBridgeClient.routeFor(r)) {
            tw.hoonsor.voicehub.bridge.SessionBridgeClient.OpenRoute.OPEN_URL,
            tw.hoonsor.voicehub.bridge.SessionBridgeClient.OpenRoute.SPEAK ->
                remember(utterance, planSpeakReply(r))
            tw.hoonsor.voicehub.bridge.SessionBridgeClient.OpenRoute.FALLBACK_INBOX -> {
                val payload = DispatchTrigger.Request(idea, planning = true).payload
                val inbox = runDirect(utterance, "dispatch_send", JSONObject().put("text", payload), onEvent)
                inbox.copy(text = tw.hoonsor.voicehub.bridge.SessionBridgeClient.OPEN_FALLBACK_SPEECH + inbox.text)
            }
        }
    }

    /**
     * 打開電腦 A 回的 Claude 對話網址：先指定 Claude App（com.anthropic.claude）接手，
     * 沒裝或它不處理這個網址就交給一般 ACTION_VIEW（瀏覽器）；都失敗回 false（只唸 speak，不當掉）。
     * 跟 [openUi] 一樣用 context.startActivity＋FLAG_ACTIVITY_NEW_TASK。
     */
    private fun openSessionUrl(url: String): Boolean {
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return false
        fun view() = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(view().setPackage(CLAUDE_PACKAGE)) }.isSuccess) return true
        return runCatching { context.startActivity(view()) }.isSuccess
    }

    /** 記住最近幾輪對話（「再加五分鐘」這種接續指令需要上下文） */
    private fun remember(utterance: String, reply: Reply): Reply {
        history += ChatMessage("user", utterance)
        if (!reply.localOnly) lastBridge = null       // 中間講了別的事，「好了嗎」就不是在問電腦 A
        val said = when {
            // 連線結果這類固定句子不含對話內容，照實記下，AI 才不會以為已經回覆了
            reply.localOnly && tw.hoonsor.voicehub.bridge.SessionBridgeClient.isTransportSpeech(reply.text) -> reply.text
            // 可以給 AI 看電腦對話內容時（v0.41.0），語音總機唸了什麼照實記，AI 才接得上追問；仍只用內建 TTS 唸
            reply.localOnly && aiSeesBridge() -> reply.text
            reply.localOnly -> "（已在手機上唸出電腦 A 的對話狀況，內容不保留）"
            reply.private -> "（已在手機上唸出行程，內容不保留）"
            else -> reply.text
        }
        history += ChatMessage("assistant", JSONObject().put("say", said).put("calls", JSONArray()).toString())
        while (history.size > MAX_HISTORY * 2) history.removeFirst()
        return reply
    }

    /** 主力 → 備援；全部失敗丟 AiException */
    private suspend fun complete(messages: List<ChatMessage>): String {
        val errors = mutableListOf<String>()
        settings.llmKey?.takeIf { it.isNotBlank() }?.let { key ->
            try {
                return LlmClient.chat(settings.llmBaseUrl, settings.llmModel, key, messages)
            } catch (e: AiException) {
                errors += "主力 ${e.message}"
            }
        }
        if (settings.fallbackEnabled) {
            settings.groqKey?.takeIf { it.isNotBlank() }?.let { key ->
                try {
                    return LlmClient.chat(settings.groqBaseUrl, settings.fallbackModel, key, messages)
                } catch (e: AiException) {
                    errors += "備援 ${e.message}"
                }
            }
        }
        throw AiException(errors.joinToString("；").ifBlank { "尚未設定 AI 的 API key" })
    }

    companion object {
        /** 語音總機查詢後幾毫秒內說「好了嗎」算重問（5 分鐘） */
        const val BRIDGE_RETRY_MS = 5 * 60 * 1000L
        /** 專案規劃連得到電腦 A 時的回覆（純函式，單元測試用）：只唸，不跳 App（v0.40.0） */
        fun planSpeakReply(r: tw.hoonsor.voicehub.bridge.SessionBridgeClient.OpenResult): Reply =
            Reply(r.speech, leavesApp = false, private = true, localOnly = true)

        private const val MAX_HISTORY = 6
        /** Claude App 的套件名稱（由它接手 claude.ai/code 網址這點未實機確認） */
        private const val CLAUDE_PACKAGE = "com.anthropic.claude"
    }
}
