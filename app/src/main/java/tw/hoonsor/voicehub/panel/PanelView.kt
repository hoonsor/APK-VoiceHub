package tw.hoonsor.voicehub.panel

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.agent.AgentApi
import tw.hoonsor.voicehub.agent.AgentResult
import tw.hoonsor.voicehub.agent.Risk
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 按鈕面板的內容（一般 Android View，不用 Compose：overlay 裡 Compose 要自己準備 lifecycle owner）。
 *
 * 版面：標題列（◀ 群組 · 第 n/m 頁 ▶ ✕）＋ cols × rows 按鈕格。
 * - 拖曳標題列（含 ◀ ▶ ✕，縮到最窄也能拖）移動整個視窗；點中間文字在「全部」與各群組之間切換
 * - 按鈕區左右滑動也能換頁
 * - 拖右下角的斜線把手、或兩指縮放，直接調按鈕大小（面板跟著變大變小，放開後存回設定）
 * - 拖左右邊框調欄數、拖下邊框調列數（每拖過半格加減一欄／列）
 * - 標題列放不下時只留 ◀ ▶ ✕；背景透明度照設定
 * - 危險動作要 3 秒內按兩次
 * 所有方法都必須在主執行緒呼叫。
 */
@SuppressLint("ViewConstructor")
class PanelView(ctx: Context, private val host: Host) : LinearLayout(ctx) {

    /** 由視窗管理者（[PanelWindow]）實作：移動視窗、存狀態、關閉 */
    interface Host {
        /** 目前視窗左上角位置 */
        fun position(): PanelLogic.Pos
        /** 移到指定位置（實作端負責夾在螢幕內） */
        fun moveTo(x: Int, y: Int)
        /** 拖曳結束：存位置 */
        fun dragEnd()
        /** 頁碼或群組改了：存起來 */
        fun stateChanged(page: Int, group: String)
        /** 按 ✕ */
        fun close()
        /** 在面板上調完大小、欄數或列數（放開手指）：存回設定 */
        fun layoutChanged(sizeDp: Int, cols: Int, rows: Int)
    }

    /** 目前頁碼（0 起算） */
    var page = 0
        private set

    /** 目前群組（空字串＝全部） */
    var group = ""
        private set

    private var config = PanelConfig()
    private var pageCount = 1

    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
    private fun dp(v: Float): Int = (v * density).roundToInt()

    private val gapPx = dp(GAP_DP)
    /** 沒有按鈕時提示文字的最小寬度 */
    private val emptyMinWidthPx = dp(160f)

    private val bg = GradientDrawable().apply {
        cornerRadius = dp(14f).toFloat()
        setStroke(max(1, dp(1f)), PANEL_STROKE)
    }

    private val prevBtn = barButton("◀") { turnPage(-1) }
    private val nextBtn = barButton("▶") { turnPage(1) }
    private val closeBtn = barButton("✕") { host.close() }
    private val titleView = TextView(ctx).apply {
        setTextColor(TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        gravity = Gravity.CENTER
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        setShadowLayer(dp(2f).toFloat(), 0f, 0f, SHADOW)
        setOnClickListener { cycleGroup() }
        // 寬度變了（調欄數、調大小）就重新決定標題放得下多少字
        addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) post { updateTitle() } }
    }
    private val titleBar = LinearLayout(ctx).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(32f))
    }
    private val grid = GridFrame(ctx)
    private val emptyView = TextView(ctx).apply {
        setTextColor(TEXT_DIM)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gravity = Gravity.CENTER
        setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
    }

    private val cells = mutableListOf<CellView>()
    private val iconCache = HashMap<Pair<IconSpec, Int>, Bitmap?>()

    /** 正在處理中（含抓目錄）的按鈕，避免連按重複執行 */
    private val busy = HashSet<String>()
    /** 正在執行（顯示半透明）的按鈕 */
    private val running = HashSet<String>()
    /** 結果閃色：按鈕 id → (顏色, 序號) */
    private val flashes = HashMap<String, Pair<Int, Int>>()
    private var flashSeq = 0
    /** 危險動作待確認 */
    private var arm: PanelLogic.Arm? = null
    /** 標題列暫時顯示的文字 */
    private var message: String? = null
    private var messageColor = TEXT
    private var messageSeq = 0
    private var released = false
    /** 按鈕底色（隨面板背景透明度調整） */
    private var cellFill = Color.argb(0xD9, 0x2C, 0x30, 0x3A)

    // ── 調大小／欄數 ──
    private val gripPx = dp(26f)
    private val edgePx = dp(PanelLogic.EDGE_DP.toFloat())
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TEXT_DIM
        strokeWidth = max(1f, dp(1.5f).toFloat())
        strokeCap = Paint.Cap.ROUND
    }
    /** 0＝沒在調、1＝拖右下角、2＝兩指縮放、3＝拖左邊框、4＝拖右邊框、5＝拖下邊框、6＝拖標題列移動視窗 */
    private var resizeMode = 0
    /** 按下時落在哪個調整區；手指移動超過 touchSlop 才真的開始調（只是點一下就照常按按鈕） */
    private var pending = PanelLogic.Zone.NONE
    private var resizeStartDp = 64
    private var resizeDp = 64
    private var resizeStartCols = 3
    private var resizeCols = 3
    private var resizeStartRows = 2
    private var resizeRows = 2
    private var resizeStartPos = PanelLogic.Pos(0, 0)
    private var resizeDownX = 0f
    private var resizeDownY = 0f
    private var pinchStartDist = 0f

    init {
        orientation = VERTICAL
        background = bg
        setWillNotDraw(false)
        // 最窄也要放得下 ◀ ▶ ✕ 三顆
        minimumWidth = 3 * dp(BAR_BTN_DP) + 2 * dp(PAD_DP)
        // 內距盡量窄（倬 2026-12-08）：按鈕離外框只剩 內距＋半個間距
        setPadding(dp(PAD_DP), 0, dp(PAD_DP), dp(PAD_BOTTOM_DP))

        // 拖曳移動改由面板本身判斷（onInterceptTouchEvent）：按在 ◀ ▶ ✕ 上拖也能移動，
        // 縮到只剩三顆鈕時才不會沒地方可以抓（倬 2026-12-09 回報）
        titleBar.addView(prevBtn)
        titleBar.addView(titleView)
        titleBar.addView(nextBtn)
        titleBar.addView(closeBtn)
        addView(titleBar)
        addView(grid, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(emptyView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    /** 套用設定並重畫 */
    fun bind(cfg: PanelConfig, page: Int, group: String) {
        config = cfg
        this.group = group
        this.page = page
        if (iconCache.size > 96) iconCache.clear()
        render()
    }

    /** 視窗移除時呼叫：停掉計時器，之後的執行結果不再更新畫面 */
    fun release() {
        released = true
        handler.removeCallbacksAndMessages(null)
    }

    // ── 調大小：拖右下角或兩指縮放 ──

    // 右下角、左右下邊框、標題列：按下時只記住「可能要調／要拖」，手指移動超過 touchSlop 才搶走觸控，
    // 所以邊緣的按鈕照樣點得到（內距變窄後邊框區會蓋到按鈕的邊）。
    // 兩指：第二根手指放下就開始縮放。

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> markPending(e)
            MotionEvent.ACTION_POINTER_DOWN ->
                if (e.pointerCount == 2) { beginResize(2, e); return true }
            MotionEvent.ACTION_MOVE ->
                if (resizeMode == 0 && shouldStart(e)) { beginResize(modeOf(pending), e); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pending = PanelLogic.Zone.NONE
        }
        return resizeMode != 0
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            // 按在面板空白處（內距、標題列以外）：也可能接著拖或第二指縮放
            MotionEvent.ACTION_DOWN -> { markPending(e); return true }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && resizeMode != 2) beginResize(2, e)
            MotionEvent.ACTION_MOVE -> {
                if (resizeMode == 0) {
                    if (shouldStart(e)) beginResize(modeOf(pending), e) else return true
                }
                onResizeMove(e)
            }
            MotionEvent.ACTION_POINTER_UP -> if (resizeMode == 2 && e.pointerCount <= 2) endResize()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (resizeMode != 0) endResize()
                pending = PanelLogic.Zone.NONE
            }
        }
        return true
    }

    private fun markPending(e: MotionEvent) {
        pending = PanelLogic.zoneAt(e.x, e.y, width, height, gripPx, edgePx, titleBar.bottom)
        resizeDownX = e.rawX
        resizeDownY = e.rawY
    }

    /** 按在調整區、而且手指已經移動超過 touchSlop（左右邊框以水平為主、下邊框以垂直為主） */
    private fun shouldStart(e: MotionEvent): Boolean =
        e.pointerCount == 1 && PanelLogic.dragStarts(pending, e.rawX - resizeDownX, e.rawY - resizeDownY, touchSlop)

    private fun modeOf(zone: PanelLogic.Zone): Int = when (zone) {
        PanelLogic.Zone.GRIP -> 1
        PanelLogic.Zone.LEFT -> 3
        PanelLogic.Zone.RIGHT -> 4
        PanelLogic.Zone.BOTTOM -> 5
        PanelLogic.Zone.MOVE -> 6
        PanelLogic.Zone.NONE -> 0
    }

    private fun onResizeMove(e: MotionEvent) {
        val layout = config.layout
        when (resizeMode) {
            1, 2 -> {
                val next = if (resizeMode == 1) {
                    PanelLogic.resizeByDrag(resizeStartDp, (e.rawX - resizeDownX) / density, (e.rawY - resizeDownY) / density, layout.cols, layout.rows)
                } else if (e.pointerCount >= 2 && pinchStartDist > 0f) {
                    PanelLogic.resizeByPinch(resizeStartDp, pinchDist(e) / pinchStartDist)
                } else resizeDp
                if (next != resizeDp) previewSize(next)
            }
            3, 4 -> {
                val screenWdp = resources.displayMetrics.widthPixels / density
                val maxCols = PanelLogic.maxColsFor(screenWdp, layout.sizeDp, GAP_DP, 2 * PAD_DP + 2 * PanelLogic.EDGE_DP)
                val next = PanelLogic.colsByDrag(
                    resizeStartCols, (e.rawX - resizeDownX) / density, layout.sizeDp + GAP_DP,
                    fromLeft = resizeMode == 3, maxCols = max(maxCols, resizeStartCols),
                )
                if (next != resizeCols) previewCols(next)
            }
            5 -> {
                val screenHdp = resources.displayMetrics.heightPixels / density
                val chrome = 32f + PAD_BOTTOM_DP + 2 * PanelLogic.EDGE_DP + STATUS_BAR_DP
                val maxRows = PanelLogic.maxColsFor(screenHdp, layout.sizeDp, GAP_DP, chrome)
                val next = PanelLogic.colsByDrag(
                    resizeStartRows, (e.rawY - resizeDownY) / density, layout.sizeDp + GAP_DP,
                    fromLeft = false, maxCols = max(maxRows, resizeStartRows),
                )
                if (next != resizeRows) previewRows(next)
            }
            6 -> host.moveTo(resizeStartPos.x + (e.rawX - resizeDownX).roundToInt(), resizeStartPos.y + (e.rawY - resizeDownY).roundToInt())
        }
    }

    private fun beginResize(mode: Int, e: MotionEvent) {
        if (mode == 0) return
        resizeMode = mode
        pending = PanelLogic.Zone.NONE
        resizeStartDp = config.layout.sizeDp
        resizeDp = resizeStartDp
        resizeStartCols = config.layout.cols
        resizeCols = resizeStartCols
        resizeStartRows = config.layout.rows
        resizeRows = resizeStartRows
        resizeStartPos = host.position()
        if (mode == 2) {
            resizeDownX = e.rawX
            resizeDownY = e.rawY
        }
        pinchStartDist = if (mode == 2 && e.pointerCount >= 2) pinchDist(e) else 0f
        parent?.requestDisallowInterceptTouchEvent(true)
        if (mode == 6) return // 移動視窗：不顯示提示、不震動
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        showMessage(resizeText(), TEXT, 60_000L)
        invalidate()
    }

    private fun resizeText(): String =
        if (resizeMode >= 3) PanelLogic.colsText(resizeCols, resizeRows) else PanelLogic.sizeText(resizeDp)

    private fun endResize() {
        if (resizeMode == 6) {
            resizeMode = 0
            host.dragEnd()
            return
        }
        val changed = resizeDp != resizeStartDp || resizeCols != resizeStartCols || resizeRows != resizeStartRows
        val text = resizeText()
        resizeMode = 0
        pinchStartDist = 0f
        message = null
        messageSeq++
        updateTitle()
        invalidate()
        if (changed) {
            showMessage(text, GREEN, PanelLogic.MESSAGE_MS)
            host.layoutChanged(resizeDp, resizeCols, resizeRows)
        }
    }

    private fun pinchDist(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** 調大小時即時重畫（還沒存檔） */
    private fun previewSize(sizeDp: Int) {
        resizeDp = sizeDp
        config = config.copy(layout = config.layout.copy(sizeDp = sizeDp))
        if (iconCache.size > 96) iconCache.clear()
        render()
        message = PanelLogic.sizeText(sizeDp)
        updateTitle()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** 拖左右邊框時即時改欄數（還沒存檔）；拖左邊框時右邊框固定不動 */
    private fun previewCols(cols: Int) {
        val old = resizeCols
        resizeCols = cols
        config = config.copy(layout = config.layout.copy(cols = cols))
        if (resizeMode == 3) {
            val pitchPx = dp(config.layout.sizeDp.toFloat()) + gapPx
            val p = host.position()
            host.moveTo(p.x - (cols - old) * pitchPx, p.y)
        }
        render()
        message = PanelLogic.colsText(cols, config.layout.rows)
        updateTitle()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** 拖下邊框時即時改列數（還沒存檔）；上緣位置不動 */
    private fun previewRows(rows: Int) {
        resizeRows = rows
        config = config.copy(layout = config.layout.copy(rows = rows))
        render()
        message = PanelLogic.colsText(config.layout.cols, rows)
        updateTitle()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // 右下角三條斜線：調大小的把手（內距變窄，畫小一點貼著角落）
        val r = width - dp(3.5f).toFloat()
        val b = height - dp(3f).toFloat()
        gripPaint.alpha = if (resizeMode == 1 || resizeMode == 2) 0xFF else 0x99
        for (i in 1..3) {
            val o = dp(2.6f * i).toFloat()
            canvas.drawLine(r - o, b, r, b - o, gripPaint)
        }
        // 左右邊框中間的短直線：提示可以拖來調欄數
        val top = titleBar.bottom.toFloat()
        val cy = (top + height) / 2f
        val half = dp(9f).toFloat()
        val inset = max(1f, dp(1.5f).toFloat())
        gripPaint.alpha = if (resizeMode == 3) 0xFF else 0x66
        canvas.drawLine(inset, cy - half, inset, cy + half, gripPaint)
        gripPaint.alpha = if (resizeMode == 4) 0xFF else 0x66
        canvas.drawLine(width - inset, cy - half, width - inset, cy + half, gripPaint)
        // 下邊框中間的短橫線：提示可以往下拖加列數
        val cx = width / 2f
        val by = height - inset
        gripPaint.alpha = if (resizeMode == 5) 0xFF else 0x66
        canvas.drawLine(cx - half, by, cx + half, by, gripPaint)
    }

    // ── 畫面 ──

    private fun items(): List<PanelButton> = config.visible(group)

    private fun render() {
        val layout = config.layout
        val cols = layout.cols.coerceIn(1, PanelLayout.MAX)
        val rows = layout.rows.coerceIn(1, PanelLayout.MAX)
        val per = layout.perPage
        val items = items()
        pageCount = PanelPaging.pageCount(items.size, per)
        page = page.coerceIn(0, pageCount - 1)

        val opacity = layout.opacity.coerceIn(PanelLayout.MIN_OPACITY, 1f)
        bg.setColor(Color.argb((opacity * 255).roundToInt(), 0x1C, 0x1F, 0x26))
        // 背景很透明時按鈕底色深一點，桌布再花也看得到按鈕
        cellFill = Color.argb(((0.35f + 0.55f * opacity) * 255).roundToInt(), 0x2C, 0x30, 0x3A)
        val multi = pageCount > 1
        listOf(prevBtn, nextBtn).forEach {
            it.alpha = if (multi) 1f else 0.3f
            it.isEnabled = multi
        }
        updateTitle()

        val cellPx = dp(layout.sizeDp.toFloat())
        val gridW = cols * (cellPx + gapPx)
        val gridH = rows * (cellPx + gapPx)

        grid.removeAllViews()
        cells.clear()
        if (items.isEmpty()) {
            grid.visibility = GONE
            emptyView.visibility = VISIBLE
            emptyView.text = if (config.visible("").isEmpty()) "還沒有按鈕，到語音總控的「按鈕」分頁新增"
            else "「${PanelLogic.groupName(group)}」群組沒有按鈕，點上方文字切換群組"
            emptyView.layoutParams = (emptyView.layoutParams as LayoutParams).apply { width = max(gridW, emptyMinWidthPx) }
            emptyView.minHeight = gridH
            return
        }
        emptyView.visibility = GONE
        grid.visibility = VISIBLE

        val pageItems = PanelPaging.page(items, page, per)
        for (r in 0 until rows) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (c in 0 until cols) {
                val b = pageItems.getOrNull(r * cols + c)
                val lp = LayoutParams(cellPx, cellPx).apply { setMargins(gapPx / 2, gapPx / 2, gapPx / 2, gapPx / 2) }
                if (b == null) {
                    // 頁面不滿：空格保留位置，面板尺寸不跳動
                    row.addView(View(context), lp)
                } else {
                    val cell = CellView(context, b, cellPx, layout.showLabels)
                    cells += cell
                    applyState(cell)
                    row.addView(cell, lp)
                }
            }
            grid.addView(row)
        }
    }

    private fun updateTitle() {
        val m = message
        // 暫時訊息（結果、再按一次確認、調整中的大小）一律顯示，放不下就截斷；
        // 平常的「群組 · 第幾頁」放得下才顯示，窄的時候只留 ◀ ▶ ✕
        val avail = (titleView.width - titleView.paddingLeft - titleView.paddingRight).toFloat()
        titleView.text = m ?: if (titleView.width == 0) "" else PanelLogic.fitTitle(group, page, pageCount, avail) { titleView.paint.measureText(it) }
        titleView.setTextColor(if (m != null) messageColor else TEXT)
    }

    private fun showMessage(text: String, color: Int, durationMs: Long) {
        message = text
        messageColor = color
        val seq = ++messageSeq
        updateTitle()
        handler.postDelayed({
            if (messageSeq == seq) {
                message = null
                updateTitle()
            }
        }, durationMs)
    }

    private fun turnPage(delta: Int) {
        if (pageCount <= 1) return
        page = PanelPaging.next(page, items().size, config.layout.perPage, delta)
        host.stateChanged(page, group)
        render()
    }

    private fun cycleGroup() {
        val next = PanelLogic.nextGroup(group, config.groups())
        if (next == group && page == 0) return
        group = next
        page = 0
        host.stateChanged(page, group)
        // 切群組時清掉暫時訊息，讓使用者立刻看到切到哪一組
        message = null
        messageSeq++
        render()
    }

    private fun cellOf(id: String): CellView? = cells.firstOrNull { it.button.id == id }

    private fun applyState(cell: CellView) {
        val id = cell.button.id
        cell.alpha = if (id in running) 0.45f else 1f
        cell.border = when {
            PanelLogic.isArmed(arm, id, SystemClock.elapsedRealtime()) -> YELLOW
            else -> flashes[id]?.first
        }
        cell.invalidate()
    }

    private fun refreshCell(id: String) {
        if (released) return
        cellOf(id)?.let(::applyState)
    }

    // ── 按下按鈕 ──

    private fun press(cell: CellView) {
        val b = cell.button
        if (released || b.id in busy) return
        cell.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        busy += b.id
        Graph.appScope.launch {
            try {
                handlePress(b)
            } finally {
                busy -= b.id
                running -= b.id
                refreshCell(b.id)
            }
        }
    }

    private suspend fun handlePress(b: PanelButton) {
        val reg = Graph.registry
        // 目錄還沒抓到這個 APP（剛開機、APP 剛裝好）：先重抓一次
        if (reg.resolve(b.target, b.action) == null) {
            try { reg.refresh() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "refresh failed", e) }
        }
        val current = arm
        val destructive = reg.riskOf(b.target, b.action) == Risk.DESTRUCTIVE
        when (PanelLogic.decide(destructive, current, b.id, SystemClock.elapsedRealtime())) {
            PanelLogic.Decision.ARM -> armButton(b, null)
            PanelLogic.Decision.EXECUTE -> execute(b, confirmed = false, token = null)
            PanelLogic.Decision.EXECUTE_CONFIRMED -> {
                clearArm()
                execute(b, confirmed = true, token = current?.token)
            }
        }
    }

    private suspend fun execute(b: PanelButton, confirmed: Boolean, token: String?) {
        running += b.id
        refreshCell(b.id)
        var used = token
        var r = safeExecute(b, used)
        if (!r.ok && r.errorCode == AgentApi.NEEDS_CONFIRMATION) {
            val newToken = r.errorData?.optString("confirmToken")?.takeIf { it.isNotBlank() }
            when (PanelLogic.onNeedsConfirmation(confirmed, used, newToken)) {
                PanelLogic.Followup.RETRY_WITH_TOKEN -> {
                    // 使用者已經按兩次確認，直接帶 token 再送一次
                    used = newToken
                    r = safeExecute(b, used)
                }
                PanelLogic.Followup.ASK_AGAIN -> {
                    running -= b.id
                    armButton(b, newToken)
                    return
                }
                PanelLogic.Followup.FAIL -> Unit
            }
        }
        running -= b.id
        showResult(b, r)
    }

    private suspend fun safeExecute(b: PanelButton, token: String?): AgentResult = try {
        Graph.registry.execute(b.target, b.action, b.params, confirmToken = token)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "execute ${b.action} failed", e)
        AgentResult.fail(AgentApi.INTERNAL, "${b.label}：${e.message ?: e.javaClass.simpleName}")
    }

    private fun armButton(b: PanelButton, token: String?) {
        if (released) return
        val old = arm
        val a = PanelLogic.Arm(b.id, SystemClock.elapsedRealtime(), token)
        arm = a
        old?.let { if (it.id != b.id) refreshCell(it.id) }
        refreshCell(b.id)
        showMessage(PanelLogic.confirmText(b.label), YELLOW, PanelLogic.CONFIRM_WINDOW_MS)
        handler.postDelayed({
            if (arm === a) {
                arm = null
                refreshCell(b.id)
            }
        }, PanelLogic.CONFIRM_WINDOW_MS + 50)
    }

    private fun clearArm() {
        val old = arm ?: return
        arm = null
        refreshCell(old.id)
    }

    private fun showResult(b: PanelButton, r: AgentResult) {
        if (released) return
        val color = if (r.ok) GREEN else RED
        val seq = ++flashSeq
        flashes[b.id] = color to seq
        refreshCell(b.id)
        handler.postDelayed({
            if (flashes[b.id]?.second == seq) {
                flashes.remove(b.id)
                refreshCell(b.id)
            }
        }, PanelLogic.FLASH_MS)
        showMessage(PanelLogic.resultText(r.ok, b.label, r.summary, r.errorMessage, r.errorCode), if (r.ok) GREEN else RED, PanelLogic.MESSAGE_MS)
    }

    private fun iconFor(spec: IconSpec, sizePx: Int): Bitmap? = iconCache.getOrPut(spec to sizePx) {
        try {
            PanelIcons.render(context, spec, sizePx)
        } catch (e: Exception) {
            Log.w(TAG, "icon render failed: ${spec.kind}:${spec.ref}", e)
            null
        }
    }

    // ── 子元件 ──

    private fun barButton(text: String, onClick: () -> Unit) = TextView(context).apply {
        this.text = text
        setTextColor(TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gravity = Gravity.CENTER
        setShadowLayer(dp(2f).toFloat(), 0f, 0f, SHADOW)
        layoutParams = LayoutParams(dp(BAR_BTN_DP), LayoutParams.MATCH_PARENT)
        setOnClickListener { onClick() }
    }

    /** 按鈕格外框：攔截水平滑動換頁，其他觸控交給按鈕 */
    private inner class GridFrame(ctx: Context) : LinearLayout(ctx) {
        private var sx = 0f
        private var sy = 0f
        private val swipeThreshold = dp(48f)

        init {
            orientation = VERTICAL
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.x; sy = e.y }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - sx
                    val dy = e.y - sy
                    if (pageCount > 1 && abs(dx) > touchSlop && abs(dx) > abs(dy)) return true
                }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.x; sy = e.y }
                MotionEvent.ACTION_UP -> {
                    val d = PanelLogic.swipeDelta(e.x - sx, e.y - sy, swipeThreshold)
                    if (d != 0) turnPage(d)
                }
            }
            return true
        }
    }

    /** 一顆按鈕：圓角底、圖示、（可選）一行標籤；外框顏色表示待確認／成功／失敗 */
    private inner class CellView(ctx: Context, val button: PanelButton, private val sizePx: Int, private val showLabel: Boolean) : View(ctx) {
        var border: Int? = null

        private val iconPx = (sizePx * if (showLabel) 0.56f else 0.68f).roundToInt()
        private val icon: Bitmap? = iconFor(button.icon, iconPx)
        private val radius = dp(12f).toFloat()
        private val rect = RectF()
        private val dst = Rect()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cellFill }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val bmpPaint = Paint().apply { isFilterBitmap = !button.icon.pixelate }
        private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, ctx.resources.displayMetrics)
            setShadowLayer(dp(1.5f).toFloat(), 0f, 0f, SHADOW)
        }
        private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = iconPx * 0.6f
        }
        private val labelText: String =
            TextUtils.ellipsize(button.label, labelPaint, (sizePx - dp(6f)).toFloat(), TextUtils.TruncateAt.END).toString()

        init {
            isClickable = true
            isHapticFeedbackEnabled = true
            contentDescription = button.label
            setOnClickListener { press(this) }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val b = border
            val sw = if (b != null) dp(2.5f).toFloat() else max(1f, density)
            rect.set(sw / 2, sw / 2, w - sw / 2, h - sw / 2)
            canvas.drawRoundRect(rect, radius, radius, fill)
            stroke.strokeWidth = sw
            stroke.color = b ?: CELL_STROKE
            canvas.drawRoundRect(rect, radius, radius, stroke)

            val left = ((w - iconPx) / 2).roundToInt()
            val top = if (showLabel) (h * 0.12f).roundToInt() else ((h - iconPx) / 2).roundToInt()
            val bmp = icon
            if (bmp != null) {
                dst.set(left, top, left + iconPx, top + iconPx)
                canvas.drawBitmap(bmp, null, dst, bmpPaint)
            } else {
                // 圖示畫不出來：顯示標籤第一個字
                val ch = button.label.trim().take(1).ifBlank { "?" }
                val fm = fallbackPaint.fontMetrics
                canvas.drawText(ch, w / 2, top + iconPx / 2f - (fm.ascent + fm.descent) / 2, fallbackPaint)
            }
            if (showLabel && labelText.isNotEmpty()) {
                val fm = labelPaint.fontMetrics
                val labelTop = top + iconPx + (h - top - iconPx - (fm.descent - fm.ascent)) / 2
                canvas.drawText(labelText, w / 2, labelTop - fm.ascent, labelPaint)
            }
        }
    }

    private companion object {
        const val TAG = "PanelView"
        val TEXT = Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
        val TEXT_DIM = Color.argb(0xB3, 0xFF, 0xFF, 0xFF)
        val PANEL_STROKE = Color.argb(0x40, 0xFF, 0xFF, 0xFF)
        val SHADOW = Color.argb(0xAA, 0x00, 0x00, 0x00)
        /** 面板內距（左右、下方）與按鈕間距，dp */
        const val PAD_DP = 2f
        const val PAD_BOTTOM_DP = 4f
        const val GAP_DP = 6f
        /** 標題列 ◀ ▶ ✕ 每顆的寬度 */
        const val BAR_BTN_DP = 30f
        /** 算最多幾列時預留的狀態列高度 */
        const val STATUS_BAR_DP = 48f
        val CELL_STROKE = Color.argb(0x1F, 0xFF, 0xFF, 0xFF)
        val GREEN = Color.rgb(0x4A, 0xDE, 0x80)
        val RED = Color.rgb(0xF8, 0x71, 0x71)
        val YELLOW = Color.rgb(0xFA, 0xCC, 0x15)
    }
}
