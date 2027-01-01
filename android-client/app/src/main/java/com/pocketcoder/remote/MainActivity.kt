package com.pocketcoder.remote

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*

/** Kotlin-only Android remote-development console: no WebView, ads, tracking, or analytics. */
class MainActivity : Activity() {
    private val navy = Color.rgb(9, 13, 21)
    private val panel = Color.rgb(17, 25, 39)
    private val keyBg = Color.rgb(34, 49, 70)
    private val gold = Color.rgb(255, 202, 105)
    private val white = Color.rgb(230, 237, 245)
    private val muted = Color.rgb(144, 161, 184)
    private lateinit var client: RemoteClient
    private lateinit var screen: RemoteScreenView
    private lateinit var address: EditText
    private lateinit var secret: EditText
    private lateinit var legacyMode: CheckBox
    private lateinit var typed: EditText
    private lateinit var status: TextView
    private lateinit var config: LinearLayout
    private lateinit var connectButton: TextView
    private lateinit var headerButton: TextView
    private lateinit var monitorRow: LinearLayout
    private lateinit var workspace: RemoteWorkspace
    private lateinit var settingsOverlay: FrameLayout
    private lateinit var fullscreenButton: TextView
    private lateinit var mousePane: LinearLayout
    private lateinit var moreKeys: LinearLayout
    private lateinit var moreButton: TextView
    private lateinit var fitButton: TextView
    private lateinit var restoreButton: TextView
    private lateinit var mouseToggleButton: TextView
    private var mouseExpanded = true
    private lateinit var clearDraftButton: TextView
    private val landscape get() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private lateinit var scrollStrip: ScrollStripView
    private lateinit var trackpad: TrackPadView
    private lateinit var dragButton: TextView
    private lateinit var controlButton: TextView
    private lateinit var metricsDetail: TextView
    private var controlling = true
    private var controllerLabel = ""
    private val prefs get() = getSharedPreferences("pocketcoder", MODE_PRIVATE)
    private var connected = false
    private val modifiers = linkedSetOf<String>()
    private val diagnostics by lazy { DiagnosticLog(filesDir) }
    private val hardwareKeys = HardwareKeys { type, vk -> client.send(mapOf("type" to type, "vk" to "$vk")) }
    private val modifierButtons = mutableMapOf<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = navy
        window.navigationBarColor = navy
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        client = RemoteClient(
            onState = { on, message -> runOnUiThread { showState(on, message) } },
            onFrame = { bitmap -> runOnUiThread { screen.show(bitmap) } },
            onLoginConnected = { host ->
                getSharedPreferences("pocketcoder", MODE_PRIVATE).edit().putString("autoAddress", host).apply()
            },
            videoSurface = { if (::screen.isInitialized) screen.videoSurface else null },
            onVideoSize = { w, h -> screen.showVideo(w, h) },
            onDisplays = { count, selected -> updateMonitors(count, selected) },
            displayFps = { (windowManager.defaultDisplay.refreshRate + .5f).toInt().coerceIn(30, 120) },
            onDisplayChanging = { screen.beginDisplaySwitch() },
            profile = { com.pocketcoder.protocol.VideoProfile(prefs.getInt("videoFps", 120), prefs.getString("quality", "native")!!, prefs.getInt("mbps", 40)) },
            onMetrics = { updateMetrics(it) },
            onControl = { mine, label ->
                controlling = mine; controllerLabel = label
                controlButton.visibility = if (mine) View.GONE else View.VISIBLE
                if (!mine) { trackpad.cancelDrag(); trackpad.dragMode = false; scrollStrip.cancelTouch(); updateDragButton() }
                scrollStrip.isEnabled = mine
            },
            audioEnabled = { prefs.getBoolean("audioEnabled", true) },
            audioVolume = { prefs.getFloat("audioVolume", .7f) },
            autoBitrate = { prefs.getBoolean("autoBitrate", true) },
            allowHevc = { prefs.getBoolean("hevc", true) },
            log = { diagnostics.write(it) }
        )
        buildLayout()
        checkForUpdates(false)
        typed.setText(savedInstanceState?.getString("draft", "") ?: "")
        setMouseExpanded(savedInstanceState?.getBoolean("mouseExpanded", true) ?: true)
        val remembered = getSharedPreferences("pocketcoder", MODE_PRIVATE).getString("autoAddress", null)
        if (!remembered.isNullOrBlank()) {
            address.setText(remembered)
            client.connect(remembered)
        }
    }

    private fun buildLayout() {
        val outer = FrameLayout(this).apply { tag = "appRoot"; setBackgroundColor(navy); fitsSystemWindows = true; isFocusableInTouchMode = true }
        status = text("●  연결 안 됨", 11f, muted).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        fullscreenButton = tile("", white, keyBg, 42, 36) { toggleExpanded() }.apply { icon(R.drawable.ic_fullscreen); contentDescription = "PC 화면만 크게 보기" }
        headerButton = tile("연결", navy, gold, 44, 36) { settingsOverlay.visibility = View.VISIBLE }.apply { tag = "settingsButton"; contentDescription = "연결 · 설정" }
        monitorRow = LinearLayout(this).apply { orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        screen = RemoteScreenView(this) { x, y -> returnKeyboardToPc(); send("tap", "x" to "$x", "y" to "$y") }.apply { tag = "remoteScreen"; onPresentedFrame = { client.framePresented() } }
        trackpad = TrackPadView(this,
            onMove = { dx, dy -> send("move", "dx" to "$dx", "dy" to "$dy") },
            onClick = { button -> send(if (button == "double") "double" else "click", "button" to if (button == "double") "left" else button) },
            onWheel = { send("wheel", "amount" to "$it") },
            onButton = { down -> send(if (down) "down" else "up", "button" to "left") }
        ).apply { tag = "mouseTrackpad"; contentDescription = "마우스 이동: 탭으로 클릭, 길게 눌러 우클릭"; sensitivity = prefs.getFloat("sensitivity", 2.1f); acceleration = prefs.getBoolean("acceleration", false) }
        scrollStrip = ScrollStripView(this) { send("wheel", "amount" to "$it") }.apply { tag = "mouseScroll" }
        dragButton = tile("드래그", white, keyBg, 62, 48) {
            if (!controlling) toast("먼저 조작권을 가져오세요")
            else { trackpad.cancelDrag(); trackpad.dragMode = !trackpad.dragMode; updateDragButton() }
        }.apply { tag = "mouseDrag"; textSize = 13f; contentDescription = "드래그 끔: 켜면 이동할 때 왼쪽 버튼을 누릅니다" }
        val leftClick = tile("좌클릭", navy, gold, 62, 48) { send("click", "button" to "left") }.apply { textSize = 14f }
        val rightClick = tile("우클릭", white, keyBg, 62, 48) { send("click", "button" to "right") }.apply { textSize = 14f }
        buildMoreKeys()
        mousePane = object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val bounded = if (landscape) View.MeasureSpec.getSize(widthMeasureSpec) else minOf(View.MeasureSpec.getSize(widthMeasureSpec), dp(600))
                super.onMeasure(View.MeasureSpec.makeMeasureSpec(bounded, View.MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply { orientation = LinearLayout.VERTICAL; tag = "mouseControls" }

        val deck = LinearLayout(this).apply { tag = "controlDeck"; orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        val overlay = FrameLayout(this).apply { tag = "screenOverlay" }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(root, FrameLayout.LayoutParams(match, match))
        setContentView(outer)
        if (landscape) {
            screen.pad = trackpad.apply { tapClicks = false }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(6)) }
            fun rail(view: View, weight: Float = 1f) = left.addView(view.apply { minimumHeight = dp(34) },
                LinearLayout.LayoutParams(match, 0, weight).apply { if (left.childCount > 0) topMargin = dp(5) })
            rail(headerButton)
            rail(monitorRow)
            rail(keyButton("ESC")); rail(keyButton("복사")); rail(keyButton("붙여넣기"))
            rail(moreButton)
            rail(tile("", white, keyBg, -1, 34) { startTyping() }.apply { icon(R.drawable.ic_keyboard); tag = "openInput"; contentDescription = "글자 입력" })
            val leftRail = ScrollView(this).apply { tag = "leftRail"; isFillViewport = true; isVerticalScrollBarEnabled = false; addView(left) }
            mousePane.setPadding(dp(6), dp(6), dp(6), dp(6))
            listOf<Pair<View, Float>>(scrollStrip to 2.6f, dragButton to 1.1f, rightClick to 1.4f, leftClick to 2f).forEachIndexed { index, (view, weight) ->
                mousePane.addView(view, LinearLayout.LayoutParams(match, 0, weight).apply { if (index > 0) topMargin = dp(6) })
            }
            deck.addView(buildComposer())
            overlay.addView(status.apply { background = round(Color.argb(190, 17, 25, 39), 8); setPadding(dp(8), dp(4), dp(8), dp(4)) },
                FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(8), dp(8), 0) })
            overlay.addView(moreKeys.apply { background = round(Color.argb(235, 17, 25, 39), 12); setPadding(dp(6), dp(6), dp(6), dp(6)); isClickable = true },
                FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM).apply { setMargins(dp(6), 0, dp(6), dp(6)) })
            workspace = RemoteWorkspace(this, screen, deck, overlay, leftRail, mousePane)
        } else {
            val header = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(10), 0) }
            header.addView(status, LinearLayout.LayoutParams(0, wrap, 1f).apply { rightMargin = dp(6) })
            header.addView(object : HorizontalScrollView(this) {
                // One or two monitors fit as they are; more of them scroll instead of pushing the status away.
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                    super.onMeasure(View.MeasureSpec.makeMeasureSpec(dp(132), View.MeasureSpec.AT_MOST), heightMeasureSpec)
            }.apply { isHorizontalScrollBarEnabled = false; addView(monitorRow) }, LinearLayout.LayoutParams(wrap, dp(36)))
            header.addView(fullscreenButton)
            header.addView(headerButton, LinearLayout.LayoutParams(dp(44), dp(36)).apply { leftMargin = dp(5) })
            root.addView(header, LinearLayout.LayoutParams(match, dp(48)))
            fun keys(vararg views: View) = row().also { line ->
                views.forEachIndexed { index, view -> line.addView(view, LinearLayout.LayoutParams(0, dp(36), 1f).apply { if (index > 0) leftMargin = dp(5) }) }
                deck.addView(line, LinearLayout.LayoutParams(match, dp(36)).apply { bottomMargin = dp(6) })
            }
            keys(keyButton("ESC"), keyButton("TAB"), keyButton("Ctrl"), keyButton("Alt"), keyButton("Shift"), keyButton("Win"))
            keys(keyButton("복사"), keyButton("붙여넣기"), keyButton("취소"), keyButton("PC→폰"), keyButton("폰→PC"), moreButton)
            deck.addView(moreKeys)
            val padRow = row()
            padRow.addView(trackpad, LinearLayout.LayoutParams(0, match, 1f))
            padRow.addView(scrollStrip, LinearLayout.LayoutParams(dp(46), match).apply { leftMargin = dp(6) })
            mousePane.addView(padRow, LinearLayout.LayoutParams(match, 0, 1f))
            val clicks = row()
            clicks.addView(leftClick, LinearLayout.LayoutParams(0, match, 1.5f))
            clicks.addView(dragButton, LinearLayout.LayoutParams(0, match, 1f).apply { leftMargin = dp(6); rightMargin = dp(6) })
            clicks.addView(rightClick, LinearLayout.LayoutParams(0, match, 1.5f))
            mousePane.addView(clicks, LinearLayout.LayoutParams(match, dp(50)).apply { topMargin = dp(6); bottomMargin = dp(6) })
            deck.addView(mousePane, LinearLayout.LayoutParams(match, 0, 1f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            deck.addView(buildComposer())
            workspace = RemoteWorkspace(this, screen, deck, overlay)
        }
        // Shown only when they apply, so they cost no permanent space.
        controlButton = tile("이 기기로 조작", navy, gold, 120, 40) { client.claimControl() }.apply { tag = "mouseControl"; visibility = View.GONE }
        overlay.addView(controlButton, FrameLayout.LayoutParams(dp(120), dp(40), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })
        val corner = row()
        fitButton = tile("맞춤", white, keyBg, 52, 36) { screen.resetZoom() }.apply { visibility = View.GONE; contentDescription = "확대 취소하고 전체 보기" }
        restoreButton = tile("복귀", white, keyBg, 52, 36) { toggleExpanded() }.apply { visibility = View.GONE; contentDescription = "버튼 다시 보기" }
        corner.addView(fitButton); corner.addView(restoreButton, leftMargin(6).apply { width = dp(52); height = dp(36) })
        overlay.addView(corner, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(8), dp(8), 0) })
        screen.onZoomChanged = { zoomed -> fitButton.visibility = if (zoomed) View.VISIBLE else View.GONE }
        workspace.tag = "workspace"
        root.addView(workspace, LinearLayout.LayoutParams(match, 0, 1f))
        updateMonitors(1, 0)

        settingsOverlay = FrameLayout(this).apply {
            tag = "settingsOverlay"; setBackgroundColor(Color.argb(210, 0, 0, 0)); visibility = View.GONE
            setOnClickListener { visibility = View.GONE }
        }
        config = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(panel, 16)
            setPadding(dp(16), dp(16), dp(16), dp(16)); setOnClickListener { }
        }
        val settingsTitle = row()
        settingsTitle.addView(text("PC 연결 설정", 17f, white, true), LinearLayout.LayoutParams(0, dp(38), 1f))
        settingsTitle.addView(tile("닫기", white, keyBg, 48, 34) { settingsOverlay.visibility = View.GONE })
        config.addView(settingsTitle, bottomMargin(10))
        config.addView(text("PC와 휴대폰의 Tailscale에 같은 계정으로 로그인", 11f, muted), bottomMargin(10))
        address = entry("PC Tailscale IP:포트", false)
        address.setText(getSharedPreferences("pocketcoder", MODE_PRIVATE).getString("address", ""))
        config.addView(address, stacked(48, 4))
        secret = entry("PC 서버에 표시된 인증 토큰", true).apply {
            visibility = View.GONE; isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        legacyMode = CheckBox(this).apply {
            text = "고급: LAN / 이전 서버 연결"; textSize = 11f; setTextColor(muted)
            setOnCheckedChangeListener { _, checked -> secret.visibility = if (checked) View.VISIBLE else View.GONE; if (!checked) secret.text.clear() }
        }
        config.addView(legacyMode)
        config.addView(secret, stacked(48, 8))
        // QR scan and connect are the two ways to connect, so they share one row at the same size.
        val connectRow = row()
        connectRow.addView(tile("QR 스캔 연결", white, keyBg, -1, 48) {
            com.google.zxing.integration.android.IntentIntegrator(this)
                .setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
                .setPrompt("PC 제어 창의 연결 QR을 비춰주세요")
                .setBeepEnabled(false).setOrientationLocked(false).initiateScan()
        }.apply { textSize = 13f }, LinearLayout.LayoutParams(0, dp(48), 1f))
        connectButton = tile("PC 연결", navy, gold, -1, 48) { toggleConnection() }.apply { textSize = 13f }
        connectRow.addView(connectButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(8) })
        config.addView(connectRow, stacked(48, 0))
        addRemoteSettings()
        settingsOverlay.addView(ScrollView(this).apply { tag = "settingsScroll"; addView(config) }, FrameLayout.LayoutParams(match, wrap, Gravity.CENTER).apply { setMargins(dp(16), dp(16), dp(16), dp(16)) })
        outer.addView(settingsOverlay, FrameLayout.LayoutParams(match, match))
        setMouseExpanded(true)
        outer.requestFocus()
    }

    /** A PC key. Keys that toggle or combine look the same everywhere, so both orientations share this. */
    private fun keyButton(label: String): TextView {
        val modifier = mapOf("Ctrl" to "CTRL", "Alt" to "ALT", "Shift" to "SHIFT", "Win" to "CMD")[label]
        val shortcut = mapOf("복사" to "C", "붙여넣기" to "V", "취소" to "Z", "잘라내기" to "X", "전체선택" to "A")[label]
        val button = tile(label, white, keyBg, -1, 36) {
            when {
                modifier != null -> toggleModifier(modifier)
                shortcut != null -> client.send(mapOf("type" to "key", "key" to shortcut, "ctrl" to "1"))
                label == "PC→폰" -> copyFromPc()
                label == "폰→PC" -> copyToPc()
                else -> pressKey(when (label) { "⌫" -> "BACKSPACE"; "↵" -> "ENTER"; "←" -> "LEFT"; "↑" -> "UP"; "↓" -> "DOWN"; "→" -> "RIGHT"; "PG↑" -> "PAGEUP"; "PG↓" -> "PAGEDOWN"; else -> label.uppercase() })
            }
        }
        if (label == "⌫" || label == "↵") button.textSize = 18f else button.shrinkToFit()
        button.contentDescription = when (label) {
            "PC→폰" -> "PC에서 복사한 글을 폰 클립보드로 가져오기"
            "폰→PC" -> "폰에서 복사한 글을 PC 클립보드로 보내기"
            "취소" -> "실행 취소 (Ctrl+Z)"
            "⌫" -> "PC에서 한 글자 지우기"
            "↵" -> "Enter"
            else -> label
        }
        if (modifier != null) modifierButtons[modifier] = button
        return button
    }
    private fun buildMoreKeys() {
        val lines = if (landscape) listOf(
            listOf("TAB", "Ctrl", "Alt", "Shift", "Win", "취소", "잘라내기", "전체선택", "Delete"),
            listOf("←", "↑", "↓", "→", "PG↑", "PG↓", "Home", "End", "PC→폰", "폰→PC"))
        else listOf(listOf("←", "↑", "↓", "→", "PG↑", "PG↓"), listOf("잘라내기", "전체선택", "Delete", "Home", "End"))
        moreKeys = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "moreKeys"; visibility = View.GONE }
        lines.forEachIndexed { lineIndex, labels ->
            val line = row()
            val views = labels.map { keyButton(it) as View }.toMutableList()
            if (landscape && lineIndex == 0) views += fullscreenButton
            views.forEachIndexed { index, view -> line.addView(view, LinearLayout.LayoutParams(0, dp(38), 1f).apply { if (index > 0) leftMargin = dp(5) }) }
            moreKeys.addView(line, LinearLayout.LayoutParams(match, dp(38)).apply { if (landscape) { if (lineIndex > 0) topMargin = dp(5) } else bottomMargin = dp(6) })
        }
        moreButton = tile(if (landscape) "키 더보기" else "더보기", muted, keyBg, -1, 36) { showMoreKeys(moreKeys.visibility != View.VISIBLE) }.apply {
            tag = "moreButton"; contentDescription = "키 더보기"
            shrinkToFit()
        }
    }
    private fun showMoreKeys(show: Boolean) {
        moreKeys.visibility = if (show) View.VISIBLE else View.GONE
        moreButton.background = round(if (show) gold else keyBg, 9)
        moreButton.setTextColor(if (show) navy else muted)
    }
    private fun buildComposer(): View {
        typed = entry("여기에 입력", false).apply {
            setSingleLine(false); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 3; imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(10), dp(6), dp(34), dp(6)); showSoftInputOnFocus = true
            tag = "phoneInput"
            setOnFocusChangeListener { _, focused -> if (focused) setMouseExpanded(false) }
            setOnClickListener { setMouseExpanded(false) }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { }
                override fun afterTextChanged(s: android.text.Editable?) { clearDraftButton.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE }
            })
        }
        clearDraftButton = tile("✕", muted, Color.TRANSPARENT, 34, 46) { typed.text.clear() }.apply { visibility = View.GONE; contentDescription = "입력창 비우기" }
        val field = FrameLayout(this)
        field.addView(typed, FrameLayout.LayoutParams(match, match))
        field.addView(clearDraftButton, FrameLayout.LayoutParams(dp(34), match, Gravity.END))
        mouseToggleButton = tile("", white, keyBg, 44, 46) { toggleMouse() }.apply { icon(R.drawable.ic_mouse); tag = "mouseToggle"; visibility = View.GONE; contentDescription = "입력 마치고 마우스로 돌아가기" }
        return row().apply {
            tag = "composer"
            addView(mouseToggleButton, LinearLayout.LayoutParams(dp(44), dp(46)).apply { rightMargin = dp(5) })
            addView(field, LinearLayout.LayoutParams(0, dp(46), 1f))
            addView(keyButton("⌫"), LinearLayout.LayoutParams(dp(42), dp(46)).apply { leftMargin = dp(5) })
            addView(keyButton("↵"), LinearLayout.LayoutParams(dp(42), dp(46)).apply { leftMargin = dp(5) })
            addView(tile("전송", navy, gold, 54, 46) { sendTyped() }.apply { textSize = 13f }, LinearLayout.LayoutParams(dp(54), dp(46)).apply { leftMargin = dp(5) })
            layoutParams = LinearLayout.LayoutParams(match, dp(46))
        }
    }
    private fun startTyping() {
        setMouseExpanded(false)
        typed.requestFocus()
        typed.post { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(typed, 0) }
    }

    private fun updateMetrics(metrics: LiveMetrics) {
        if (!connected) return
        // Normal states stay out of the way; only a problem or view-only mode is spelled out.
        val input = if (!controlling) " · 보기 전용" else if (metrics.inputState in listOf("대기", "정상")) "" else " · ${metrics.inputState}"
        status.text = "${if (controlling) "●" else "○"} ${metrics.fps.toInt()} FPS · ${metrics.rttMs}ms$input"
        metricsDetail.text = "표시 ${"%.1f".format(metrics.fps)} FPS · 수신 ${"%.1f".format(metrics.mbps)}Mbps (한도 ${metrics.limitMbps}) · ${metrics.codec}\n" +
            "영상 밀림 ${metrics.lagMs}ms · "  +
            "네트워크 왕복 ${metrics.rttMs}ms · 입력 응답 ${metrics.inputMs}ms · 앱 내 디코드 ${metrics.decodeMs}ms\n" +
            "동시 시청 ${metrics.viewers}대 · 소리 ${metrics.audioState}\n" +
            if (controlling) "이 기기가 조작 중" else "보기 전용 · 조작 중인 기기: $controllerLabel"
    }
    private fun addRemoteSettings() {
        config.addView(View(this).apply { setBackgroundColor(keyBg) }, LinearLayout.LayoutParams(match, dp(1)).apply { topMargin = dp(18); bottomMargin = dp(14) })
        config.addView(text("기기별 영상 · 입력 · 소리", 14f, white, true), bottomMargin(6))
        fun choice(label: String, labels: List<String>, selected: Int, apply: (Int) -> Unit) {
            val line = row().apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(text(label, 12f, muted), LinearLayout.LayoutParams(dp(92), dp(40)))
            val spinner = Spinner(this)
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
            spinner.setSelection(selected.coerceIn(labels.indices), false)
            var initial = true
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    (view as? TextView)?.setTextColor(white)
                    if (initial) { initial = false; return }
                    apply(position)
                }
                override fun onNothingSelected(parent: AdapterView<*>?) { }
            }
            line.addView(spinner, LinearLayout.LayoutParams(0, dp(40), 1f)); config.addView(line)
        }
        val qualities = listOf("native", "balanced", "data")
        choice("화질", listOf("원본 · 최고 선명도", "균형 · 최대 1920", "데이터 절약 · 최대 1280"), qualities.indexOf(prefs.getString("quality", "native"))) {
            prefs.edit().putString("quality", qualities[it]).apply(); client.refreshVideoProfile()
        }
        val fps = listOf(120, 60, 30)
        choice("목표 FPS", listOf("자동 · 최대 120", "60 FPS", "30 FPS"), fps.indexOf(prefs.getInt("videoFps", 120))) {
            prefs.edit().putInt("videoFps", fps[it]).apply(); client.refreshVideoProfile()
        }
        val bandwidth = listOf(5, 15, 40, 80)
        choice("전송 상한", bandwidth.map { "$it Mbps" }, bandwidth.indexOf(prefs.getInt("mbps", 40))) {
            prefs.edit().putInt("mbps", bandwidth[it]).apply(); client.refreshVideoProfile()
        }
        config.addView(CheckBox(this).apply {
            text = "자동 화질 조절 (느린 인터넷에서 끊김 줄이기)"; setTextColor(white); isChecked = prefs.getBoolean("autoBitrate", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("autoBitrate", on).apply(); client.restartVideo() }
        })
        config.addView(CheckBox(this).apply {
            text = "HEVC 사용 (지원하는 기기에서 데이터 절약)"; setTextColor(white); isChecked = prefs.getBoolean("hevc", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("hevc", on).apply(); client.restartVideo() }
        })
        val sensitivityLabel = text("마우스 감도: ${prefs.getFloat("sensitivity", 2.1f)}", 12f, muted)
        config.addView(sensitivityLabel)
        config.addView(SeekBar(this).apply {
            max = 35; progress = ((prefs.getFloat("sensitivity", 2.1f) - .5f) * 10).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) { val gain = .5f + value / 10f; trackpad.sensitivity = gain; prefs.edit().putFloat("sensitivity", gain).apply(); sensitivityLabel.text = "마우스 감도: ${"%.1f".format(gain)}" }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) { }
                override fun onStopTrackingTouch(bar: SeekBar?) { }
            })
        }, LinearLayout.LayoutParams(match, dp(36)))
        config.addView(CheckBox(this).apply {
            text = "마우스 가속 사용"; setTextColor(white); isChecked = prefs.getBoolean("acceleration", false)
            setOnCheckedChangeListener { _, on -> trackpad.acceleration = on; prefs.edit().putBoolean("acceleration", on).apply() }
        })
        config.addView(CheckBox(this).apply {
            text = "PC 사운드 듣기 (마이크 수음 없음)"; setTextColor(white); isChecked = prefs.getBoolean("audioEnabled", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("audioEnabled", on).apply(); client.refreshAudio() }
        })
        config.addView(text("PC 사운드 음량", 12f, muted))
        config.addView(SeekBar(this).apply {
            max = 100; progress = (prefs.getFloat("audioVolume", .7f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { if (fromUser) { prefs.edit().putFloat("audioVolume", value / 100f).apply(); client.refreshAudio() } }
                override fun onStartTrackingTouch(bar: SeekBar?) { }
                override fun onStopTrackingTouch(bar: SeekBar?) { }
            })
        }, LinearLayout.LayoutParams(match, dp(36)))
        metricsDetail = text("연결하면 실제 FPS · 왕복 지연 · 입력 상태가 표시됩니다", 11f, muted)
        config.addView(metricsDetail, bottomMargin(8))
        config.addView(tile("조작권 가져오기", white, keyBg, -1, 44) { client.claimControl() }, stacked(44, 8))
        config.addView(tile("영상 다시 표시", white, keyBg, -1, 44) { client.restartVideo(); settingsOverlay.visibility = View.GONE }, stacked(44, 8))
        config.addView(tile("진단 기록 공유", muted, keyBg, -1, 44) { shareDiagnostics() }, stacked(44, 8))
        config.addView(tile("앱 ${BuildConfig.VERSION_NAME} · 업데이트 확인", muted, keyBg, -1, 44) { checkForUpdates(true) }, stacked(44, 0))
    }
    private fun checkForUpdates(manual: Boolean) {
        if (!manual && BuildConfig.DEBUG) return
        val previous = prefs.getLong("updateChecked", 0)
        if (!manual && System.currentTimeMillis() - previous < 86400000) return
        prefs.edit().putLong("updateChecked", System.currentTimeMillis()).apply()
        Thread({
            try {
                val update = UpdateChecker.check(BuildConfig.VERSION_CODE)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (update != null) android.app.AlertDialog.Builder(this).setTitle("PocketCoder ${update.version} 업데이트")
                        .setMessage("새 버전이 있습니다. 지금 내려받아 설치할까요?\n설정은 그대로 유지됩니다.")
                        .setPositiveButton("업데이트") { _, _ -> startUpdate(update) }
                        .setNegativeButton("나중에", null).show()
                    else if (manual) Toast.makeText(this, "현재 최신 버전입니다", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) { if (manual) runOnUiThread { Toast.makeText(this, "업데이트 확인 실패 · 인터넷 연결을 확인하세요", Toast.LENGTH_SHORT).show() } }
        }, "pocketcoder-update").apply { isDaemon = true; start() }
    }
    private var pendingUpdate: AvailableUpdate? = null
    private fun startUpdate(update: AvailableUpdate) {
        if (!packageManager.canRequestPackageInstalls()) {
            // One-time Android permission; the download resumes automatically when the user comes back.
            pendingUpdate = update
            Toast.makeText(this, "‘이 출처의 앱 설치 허용’을 켠 뒤 돌아오세요", Toast.LENGTH_LONG).show()
            startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName")))
            return
        }
        pendingUpdate = null
        val progress = TextView(this).apply { setPadding(dp(24), dp(16), dp(24), dp(8)); text = "다운로드 준비 중…" }
        val dialog = android.app.AlertDialog.Builder(this).setTitle("PocketCoder ${update.version} 다운로드").setView(progress).setCancelable(false).show()
        Thread({
            val apk = java.io.File(cacheDir, "update.apk")
            try {
                UpdateChecker.download(update, apk) { percent -> runOnUiThread { progress.text = "다운로드 중… $percent%" } }
                runOnUiThread { progress.text = "설치 화면을 여는 중…" }
                UpdateInstaller.install(this, apk)
                runOnUiThread { if (!isDestroyed) dialog.dismiss() }
            } catch (e: Exception) {
                apk.delete()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    dialog.dismiss()
                    Toast.makeText(this, "업데이트 실패: ${e.message ?: "인터넷 연결을 확인하세요"}", Toast.LENGTH_LONG).show()
                }
            }
        }, "pocketcoder-update-download").apply { isDaemon = true; start() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        val result = com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result != null) {
            if (result.contents != null) try {
                val host = com.pocketcoder.protocol.parseConnectionQr(result.contents)
                address.setText(host); prefs.edit().putString("address", host).apply()
                screen.beginDisplaySwitch()
                client.connect(host)
            } catch (_: Exception) { Toast.makeText(this, "PocketCoder PC 연결 QR이 아닙니다", Toast.LENGTH_LONG).show() }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun updateDragButton() {
        dragButton.isSelected = trackpad.dragMode
        dragButton.background = round(if (trackpad.dragMode) gold else keyBg, 8)
        dragButton.setTextColor(if (trackpad.dragMode) navy else white)
        dragButton.contentDescription = if (trackpad.dragMode) "드래그 켬: 이동할 때 왼쪽 버튼 누름" else "드래그 끔: 켜면 이동할 때 왼쪽 버튼을 누릅니다"
    }

    private fun setMouseExpanded(expanded: Boolean) {
        mouseExpanded = expanded
        if (!::workspace.isInitialized) return
        if (!expanded) { trackpad.cancelDrag(); scrollStrip.cancelTouch() }
        showMoreKeys(false)
        if (!landscape) mousePane.visibility = if (expanded) View.VISIBLE else View.GONE
        mouseToggleButton.visibility = if (expanded) View.GONE else View.VISIBLE
        workspace.typing = !expanded
    }

    private fun toggleMouse() {
        val expanded = !mouseExpanded
        if (expanded) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(typed.windowToken, 0)
            typed.clearFocus()
            window.decorView.findViewWithTag<View>("appRoot").requestFocus()
        }
        setMouseExpanded(expanded)
    }

    private val clipboard get() = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun copyFromPc() = client.readClipboard { text, error ->
        if (error != null) toast(error)
        else if (text.isNullOrEmpty()) toast("PC에 복사한 글이 없습니다")
        else try {
            val clip = android.content.ClipData.newPlainText("PocketCoder", text)
            // It may be a password: keep it out of the Android clipboard preview.
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            clipboard.setPrimaryClip(clip)
            toast("PC에서 복사한 글을 가져왔습니다 (${text.length}자)")
        } catch (_: RuntimeException) { toast("글이 너무 길어 폰에 복사하지 못했습니다") }
    }
    private fun copyToPc() {
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) { toast("폰에 복사한 글이 없습니다"); return }
        client.writeClipboard(text) { _, error -> toast(error ?: "PC 클립보드에 넣었습니다 · Ctrl+V로 붙여넣기") }
    }
    private fun shareDiagnostics() {
        val text = diagnostics.recent()
        if (text.isEmpty()) { toast("아직 기록이 없습니다"); return }
        startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
            .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text), "진단 기록 공유"))
    }

    private val physicalKeyboard get() = resources.configuration.let {
        it.keyboard == android.content.res.Configuration.KEYBOARD_QWERTY && it.hardKeyboardHidden == android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO
    }
    /** With a real keyboard attached, touching the PC screen means "type there", not in the phone's text box. */
    private fun returnKeyboardToPc() {
        if (physicalKeyboard && typed.isFocused) { typed.clearFocus(); window.decorView.findViewWithTag<View>("appRoot").requestFocus() }
    }
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val physical = event.deviceId != android.view.KeyCharacterMap.VIRTUAL_KEYBOARD && event.device?.isVirtual == false &&
            event.device?.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC
        if (physical && event.action != android.view.KeyEvent.ACTION_MULTIPLE) {
            val capture = connected && controlling && settingsOverlay.visibility != View.VISIBLE && currentFocus !is EditText
            if (hardwareKeys.handle(event.keyCode, event.action == android.view.KeyEvent.ACTION_DOWN, capture)) return true
        }
        return super.dispatchKeyEvent(event)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) hardwareKeys.releaseAll()
    }

    private fun toggleExpanded() {
        workspace.expanded = !workspace.expanded
        showMoreKeys(false)
        fullscreenButton.icon(if (workspace.expanded) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        restoreButton.visibility = if (landscape && workspace.expanded) View.VISIBLE else View.GONE
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(typed.windowToken, 0)
    }

    private fun toggleConnection() {
        if (connected) { client.disconnect(); return }
        val host = address.text.toString()
        getSharedPreferences("pocketcoder", MODE_PRIVATE).edit().putString("address", host.trim()).apply()
        getSharedPreferences("pocketcoder", MODE_PRIVATE).edit().remove("autoAddress").apply()
        screen.beginDisplaySwitch()
        client.connect(host, secret.text.toString(), legacyMode.isChecked)
    }

    private fun showState(isOnline: Boolean, message: String) {
        val wasConnected = connected
        connected = isOnline
        if (!isOnline) scrollStrip.cancelTouch()
        status.text = (if (isOnline) "●  " else "○  ") + message
        status.setTextColor(if (isOnline) gold else muted)
        connectButton.text = if (isOnline) "연결 해제" else "PC 연결"
        headerButton.text = if (isOnline) "" else "연결"
        headerButton.icon(if (isOnline) R.drawable.ic_settings else null)
        headerButton.background = round(if (isOnline) keyBg else gold, 9)
        if (!isOnline) controlButton.visibility = View.GONE
        if (isOnline && !wasConnected) settingsOverlay.visibility = View.GONE
    }

    private fun toggleModifier(mod: String) {
        if (!modifiers.add(mod)) modifiers.remove(mod)
        modifierButtons.forEach { (label, view) ->
            val on = label in modifiers
            view.setTextColor(if (on) navy else white)
            view.background = round(if (on) gold else keyBg, 8)
        }
    }

    private fun pressKey(name: String) {
        val fields = mutableMapOf("key" to name)
        for ((label, field) in listOf("CTRL" to "ctrl", "ALT" to "alt", "SHIFT" to "shift", "CMD" to "meta")) {
            if (label in modifiers) fields[field] = "1"
        }
        client.send(mapOf("type" to "key") + fields)
        if (modifiers.isNotEmpty()) {
            modifiers.toList().forEach { toggleModifier(it) }
        }
    }

    private fun sendTyped() {
        if (!connected) { Toast.makeText(this, "먼저 PC를 연결하세요", Toast.LENGTH_SHORT).show(); return }
        val value = typed.text.toString()
        if (value.isBlank()) { Toast.makeText(this, "먼저 입력할 문장을 작성하세요", Toast.LENGTH_SHORT).show(); return }
        if (value.length > 1000) { Toast.makeText(this, "한 번에 1000자까지 전송할 수 있습니다", Toast.LENGTH_SHORT).show(); return }
        send("text", "value" to value)
        typed.text.clear()
    }

    private fun send(type: String, vararg values: Pair<String, String>) =
        client.send(mapOf("type" to type) + values.toMap())

    private fun updateMonitors(count: Int, selected: Int) {
        monitorRow.removeAllViews()
        val total = count.coerceIn(1, 16)
        for (index in 0 until total) {
            val button = tile(if (landscape) "모니터 ${index + 1}" else "${index + 1}", if (index == selected) navy else white,
                if (index == selected) gold else keyBg, 40, 36) { client.selectDisplay(index) }.apply { contentDescription = "모니터 ${index + 1}"; minimumHeight = dp(34) }
            monitorRow.addView(button, if (landscape) LinearLayout.LayoutParams(match, 0, 1f).apply { if (index > 0) topMargin = dp(5) }
                else LinearLayout.LayoutParams(dp(40), dp(36)).apply { rightMargin = dp(5) })
        }
        if (landscape) (monitorRow.layoutParams as? LinearLayout.LayoutParams)?.let { it.weight = total.toFloat(); monitorRow.layoutParams = it }
    }

    private fun entry(hint: String, password: Boolean): EditText = EditText(this).apply {
        setSingleLine(true)
        textSize = 13f
        setTextColor(white)
        setHintTextColor(muted)
        setPadding(dp(12), 0, dp(12), 0)
        background = round(Color.rgb(31, 44, 62), 9)
        setHint(hint)
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        layoutParams = LinearLayout.LayoutParams(match, dp(43))
    }

    private fun tile(label: String, fg: Int, bg: Int, widthDp: Int, heightDp: Int, click: () -> Unit): TextView =
        text(label, 12f, fg, true).apply {
            gravity = Gravity.CENTER
            background = round(bg, 9)
            layoutParams = LinearLayout.LayoutParams(if (widthDp < 0) match else dp(widthDp), dp(heightDp))
            setSingleLine(true)
            includeFontPadding = false
            setPadding(dp(3), 0, dp(3), 0)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { click() }
        }

    /** Single-line mode disables auto-sizing, so limit the lines instead. */
    private fun TextView.shrinkToFit() {
        setSingleLine(false); maxLines = 1; ellipsize = null
        setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
    }

    private fun TextView.icon(drawable: Int?) {
        // A centered single-line TextView scrolls its content, which would push the icon out of sight.
        setSingleLine(false); maxLines = 1
        foreground = drawable?.let { getDrawable(it)?.mutate()?.apply { setTint(white) } }
        foregroundGravity = Gravity.CENTER
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false): TextView = TextView(this).apply {
        text = s
        textSize = sp
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun round(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun row(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
    /** Fixed-height params with a bottom gap; bottomMargin() alone would collapse buttons/inputs to wrap_content. */
    private fun stacked(heightDp: Int, bottom: Int) = LinearLayout.LayoutParams(match, dp(heightDp)).apply { bottomMargin = dp(bottom) }
    private fun bottomMargin(n: Int) = LinearLayout.LayoutParams(match, wrap).apply { bottomMargin = dp(n) }
    private fun leftMargin(n: Int) = LinearLayout.LayoutParams(wrap, wrap).apply { leftMargin = dp(n) }
    private fun dp(n: Int) = (resources.displayMetrics.density * n + 0.5f).toInt()
    private val match get() = android.view.ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap get() = android.view.ViewGroup.LayoutParams.WRAP_CONTENT

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("draft", typed.text.toString())
        outState.putBoolean("mouseExpanded", mouseExpanded)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            settingsOverlay.visibility == View.VISIBLE -> settingsOverlay.visibility = View.GONE
            workspace.expanded -> toggleExpanded()
            moreKeys.visibility == View.VISIBLE -> showMoreKeys(false)
            !mouseExpanded -> toggleMouse()
            else -> super.onBackPressed()
        }
    }

    override fun onStart() {
        super.onStart()
        client.resume()
        pendingUpdate?.let { if (packageManager.canRequestPackageInstalls()) startUpdate(it) }
    }

    override fun onStop() {
        trackpad.cancelDrag()
        scrollStrip.cancelTouch()
        hardwareKeys.releaseAll()
        client.pause()
        super.onStop()
    }

    override fun onDestroy() {
        client.shutdown()
        super.onDestroy()
    }
}
