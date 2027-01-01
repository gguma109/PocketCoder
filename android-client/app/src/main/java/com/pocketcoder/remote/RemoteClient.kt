package com.pocketcoder.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.pocketcoder.protocol.InputBuffer
import com.pocketcoder.protocol.MjpegReader
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** HTTP over a trusted LAN or an encrypted Tailscale tunnel. Token only in Bearer headers. */
class RemoteClient(
    private val onState: (Boolean, String) -> Unit,
    private val onFrame: (Bitmap) -> Unit,
    private val onLoginConnected: (String) -> Unit = {},
    private val videoSurface: () -> Surface? = { null },
    private val onVideoSize: (Int, Int) -> Unit = { _, _ -> },
    private val onDisplays: (Int, Int) -> Unit = { _, _ -> },
    private val displayFps: () -> Int = { 60 },
    private val onDisplayChanging: () -> Unit = {},
    private val profile: () -> com.pocketcoder.protocol.VideoProfile = { com.pocketcoder.protocol.VideoProfile() },
    private val onMetrics: (LiveMetrics) -> Unit = {},
    private val onControl: (Boolean, String) -> Unit = { _, _ -> },
    private val audioEnabled: () -> Boolean = { false },
    private val audioVolume: () -> Float = { .7f },
    private val autoBitrate: () -> Boolean = { true },
    private val allowHevc: () -> Boolean = { true },
    private val log: (String) -> Unit = {}
) {
    private data class Session(val id: Int, val base: String, val token: String, val input: InputBuffer = InputBuffer()) {
        val clientId = java.util.UUID.randomUUID().toString()
        @Volatile var controlSupported = false
        @Volatile var canControl = true
        @Volatile var audioAvailable = false
        @Volatile var clipboard = false
        var statsTask: java.util.concurrent.ScheduledFuture<*>? = null
        @Volatile var streamInput = false
        @Volatile var displayCount = 1
        @Volatile var displayRevision = -1L
        @Volatile var selectedDisplay = 0
        @Volatile var switching = false
        val videoGeneration = AtomicInteger(0)
        val inputConnection = AtomicReference<InputSocket?>()
    }
    private data class Frame(val session: Int, val generation: Int, val bitmap: Bitmap)
    private val main = Handler(Looper.getMainLooper())
    private val metrics = MetricsCounter()
    // Kept across reconnects: a dropped mobile connection should not start again at full bitrate.
    private val adaptive = com.pocketcoder.protocol.AdaptiveBitrate(profile().mbps)
    private val statusWorker = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pocketcoder-status").apply { isDaemon = true } }
    private val audioPlayer = AudioPlayer { metrics.audioState = it }
    fun framePresented() { metrics.frame() }
    private val frameWorker = Executors.newSingleThreadExecutor()
    private val inputWorker = Executors.newSingleThreadExecutor()
    private val monitorWorker = Executors.newSingleThreadExecutor()
    private val videoConnection = AtomicReference<VideoConnection?>()
    private val closeWorker = Executors.newSingleThreadExecutor()
    private val epoch = AtomicInteger(0)
    private val frameConnection = AtomicReference<HttpURLConnection?>()
    private val pendingFrame = AtomicReference<Frame?>()
    private val deliveryPosted = java.util.concurrent.atomic.AtomicBoolean(false)
    private data class Target(val host: String, val token: String, val legacy: Boolean)
    @Volatile private var target: Target? = null
    @Volatile private var foreground = false
    @Volatile private var active = false
    @Volatile private var session: Session? = null

    fun connect(rawHost: String, auth: String = "", legacyMode: Boolean = false) {
        val host = rawHost.trim().removePrefix("http://").trimEnd('/')
        if (!host.matches(Regex("[a-zA-Z0-9.:-]+")) || (legacyMode && auth.trim().length < 20)) {
            onState(false, if (legacyMode) "PC 주소 또는 인증 토큰을 확인하세요" else "PC Tailscale 주소를 확인하세요")
            return
        }
        target = Target(host, auth, legacyMode)
        disconnect(silent = true, forget = false)
        if (!foreground) return
        val current = Session(epoch.incrementAndGet(), "http://$host", if (legacyMode) auth.trim() else "")
        session = current
        state(current, false, "PC 접속 확인 중…")
        frameWorker.execute {
            try {
                var h264 = false
                var targetFps = 30
                var hevc = false
                var freezes = 0
                val streaming = withFrameConnection(open(current, "/health")) { c ->
                    if (c.responseCode == 401 && !legacyMode) {
                        val mode = c.getHeaderField("X-PocketCoder-Auth")
                        val version = c.getHeaderField("X-PocketCoder-Version")
                        throw IOException(when {
                            mode == "tailscale" -> "서버 $version 에서 기기 인증을 거부했습니다. PC Tailscale 상태를 확인하세요."
                            mode == "token" -> "서버가 LAN 토큰 모드입니다. run-tailscale-windows.bat로 실행하세요."
                            else -> "서버에서 인증을 거부했습니다. PC 서버를 0.3.1 이상으로 업데이트하세요."
                        })
                    }
                    if (c.responseCode != 200) throw IOException("서버 인증 실패 (HTTP ${c.responseCode})")
                    val json = c.inputStream.use { JSONObject(it.bufferedReader(Charsets.UTF_8).readText()) }
                    if (!legacyMode && json.optString("auth") != "tailscale") throw IOException("Tailscale 로그인 서버 0.3.0으로 업데이트하세요")
                    current.controlSupported = json.optBoolean("controlLease", false)
                    current.canControl = !current.controlSupported
                    current.audioAvailable = json.optBoolean("audio", false)
                    current.streamInput = json.optString("input") == "stream"
                    h264 = json.optString("video") == "h264"
                    hevc = h264 && json.optBoolean("hevc", false) && hardwareHevc()
                    current.clipboard = json.optBoolean("clipboard", false)
                    log("connected server=${json.optString("version")} video=${json.optString("video")} hevc=$hevc")
                    targetFps = minOf(json.optInt("videoFps", 30).coerceIn(1, 120), displayFps().coerceIn(30, 120))
                    val count = json.optInt("displays", 1)
                    val selected = json.optInt("display", 0)
                    current.displayCount = count
                    current.selectedDisplay = selected
                    current.displayRevision = json.optLong("displayRevision", -1)
                    main.post { if (isCurrent(current)) onDisplays(count, selected) }
                    json.optString("stream") == "mjpeg"
                }
                if (!isCurrent(current)) return@execute
                active = true
                if (current.controlSupported) updateControl(current, controlRequest(current, "join"))
                current.statsTask = statusWorker.scheduleAtFixedRate({ if (isCurrent(current) && active) pollStatus(current) }, 0, 1, java.util.concurrent.TimeUnit.SECONDS)
                refreshAudio()
                if (!legacyMode) main.post { if (isCurrent(current)) onLoginConnected(host) }
                state(current, true, if (h264) "연결됨 · H.264 · 목표 ${minOf(targetFps, profile().fps)}fps" else if (streaming) "연결됨 · MJPEG 스트리밍" else "연결됨 · 호환 화면 모드")
                val supportsH264 = h264
                var previousGeneration = current.videoGeneration.get()
                var failures = 0
                var networkFailures = 0
                while (isCurrent(current) && active && !Thread.currentThread().isInterrupted) {
                    if (current.switching) { Thread.sleep(10); continue }
                    val generation = current.videoGeneration.get()
                    if (generation != previousGeneration) {
                        previousGeneration = generation; failures = 0; networkFailures = 0; h264 = supportsH264
                    }
                    val videoRunning = { isCurrent(current) && active && !current.switching && current.videoGeneration.get() == generation }
                    val adapting = java.util.concurrent.atomic.AtomicBoolean(false)
                    var opened = false
                    val decodedFrame = java.util.concurrent.atomic.AtomicBoolean(false)
                    try {
                        if (h264) {
                            val surface = videoSurface()?.takeIf { it.isValid }
                            if (surface == null) { Thread.sleep(20); continue }
                            val wanted = profile()
                            val automatic = autoBitrate()
                            adaptive.limit(wanted.mbps)
                            val mbps = if (automatic) adaptive.current else wanted.mbps
                            val codec = if (hevc && allowHevc()) com.pocketcoder.protocol.VideoCodec.HEVC else com.pocketcoder.protocol.VideoCodec.H264
                            // On a very slow link sharp text matters more than smooth motion.
                            val fps = minOf(targetFps, wanted.fps, if (mbps <= 6) 30 else 120)
                            val request = wanted.copy(fps = fps, mbps = mbps, codec = codec.id)
                            metrics.limitMbps = mbps; metrics.codec = if (codec == com.pocketcoder.protocol.VideoCodec.HEVC) "HEVC" else "H.264"
                            log("video request ${request.query}")
                            val c = VideoConnection(current.base, "/video?${request.query}", current.token)
                            videoConnection.set(c)
                            try {
                                if (!videoRunning()) continue
                                val body = c.body().buffered(65536)
                                opened = true
                                adaptive.begin()
                                decodeVideo(body, surface, codec, { videoRunning() && !adapting.get() }, { w, h ->
                                    decodedFrame.set(true)
                                    main.post { if (videoRunning()) {
                                        onVideoSize(w, h)
                                        onState(true, "연결됨 · ${metrics.codec} · 목표 ${fps}fps")
                                    } }
                                }, onPacket = {
                                    metrics.packet(it.bytes.size)
                                    val before = adaptive.current
                                    if (adaptive.packet(System.nanoTime() / 1000, it.timeUs, it.bytes.size) && automatic) {
                                        log("bitrate $before -> ${adaptive.current} Mbps lag=${adaptive.lagMs}ms")
                                        adapting.set(true)
                                    }
                                    metrics.lag = adaptive.lagMs
                                }, onDecoded = { metrics.decode = it })
                            } finally { videoConnection.compareAndSet(c, null); c.close() }
                        } else if (streaming) {
                            withFrameConnection(open(current, "/stream")) { c ->
                                if (c.responseCode != 200) throw IOException("스트림 요청 실패: ${c.responseCode}")
                                if (!c.contentType.orEmpty().startsWith("multipart/x-mixed-replace")) {
                                    throw IOException("지원하지 않는 화면 스트림")
                                }
                                c.inputStream.buffered(32 * 1024).use { input ->
                                    val reader = MjpegReader(input)
                                    while (videoRunning()) {
                                        val bytes = reader.nextFrame() ?: throw IOException("화면 스트림 종료")
                                        metrics.packet(bytes.size)
                                        deliver(current, decode(bytes), generation)
                                        failures = 0
                                    }
                                }
                            }
                        } else {
                            val bitmap = withFrameConnection(open(current, "/frame")) { c ->
                                if (c.responseCode != 200) throw IOException("화면 요청 실패: ${c.responseCode}")
                                decode(c.inputStream.use { it.readBytes() })
                            }
                            deliver(current, bitmap, generation)
                            failures = 0
                            Thread.sleep(220)
                        }
                    } catch (e: Exception) {
                        if (!isCurrent(current) || e is InterruptedException) break
                        if (!videoRunning()) continue
                        if (decodedFrame.get()) failures = 0
                        if (e is VideoBusyException) { Thread.sleep(30); continue }
                        log("video error ${e.javaClass.simpleName}: ${e.message}")
                        // Losing the network says nothing about the decoder: do not fall back to a heavier format for it.
                        val network = h264 && (e is java.net.SocketException || e is java.net.SocketTimeoutException && (!opened || decodedFrame.get()))
                        if (network) {
                            if (autoBitrate()) adaptive.failed(System.nanoTime() / 1000)
                            if (++networkFailures >= 4) throw IOException("PC 화면 연결 끊김: ${e.message}")
                            Thread.sleep(450)
                            continue
                        }
                        networkFailures = 0
                        if (hevc && allowHevc() && (!decodedFrame.get() || e is VideoFrozenException && ++freezes >= 3)) {
                            hevc = false; failures = 0
                            log("HEVC disabled for this connection")
                            state(current, true, "H.264로 영상 재시도 중")
                            continue
                        }
                        if (h264 && ++failures >= 3 && targetFps > 60) {
                            targetFps = 60; failures = 0
                            state(current, true, "H.264 60fps로 영상 재시도 중")
                            continue
                        }
                        if (h264 && failures >= 3) {
                            h264 = false; failures = 0
                            state(current, true, "MJPEG 호환 모드 · 영상 디코더를 확인하세요")
                        }
                        else if (!h264 && ++failures >= 4) throw IOException("PC 화면 연결 끊김: ${e.message}")
                        Thread.sleep(450)
                    }
                }
            } catch (e: Exception) {
                if (isCurrent(current)) {
                    log("connection lost ${e.javaClass.simpleName}: ${e.message}")
                    active = false
                    state(current, false, "${e.message ?: "연결 실패"} · 자동 재연결 중")
                    main.postDelayed({
                        val retry = target
                        if (foreground && isCurrent(current) && !active && retry != null) {
                            connect(retry.host, retry.token, retry.legacy)
                        }
                    }, 1500)
                }
            }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: throw IOException("이미지 디코딩 실패")

    // The UI owns at most one pending frame. Replace old pending frames rather than queueing them.
    private fun deliver(current: Session, bitmap: Bitmap, generation: Int) {
        if (!isCurrent(current) || current.switching || current.videoGeneration.get() != generation) { bitmap.recycle(); return }
        pendingFrame.getAndSet(Frame(current.id, generation, bitmap))?.bitmap?.recycle()
        postDelivery()
    }

    private fun postDelivery() {
        if (!deliveryPosted.compareAndSet(false, true)) return
        main.post {
            val frame = pendingFrame.getAndSet(null)
            if (frame != null) {
                if (epoch.get() == frame.session && session?.videoGeneration?.get() == frame.generation && session?.switching == false) onFrame(frame.bitmap) else frame.bitmap.recycle()
            }
            deliveryPosted.set(false)
            if (pendingFrame.get() != null) postDelivery()
        }
    }

    fun send(fields: Map<String, String>) {
        val current = session ?: return
        if (!active || !isCurrent(current) || current.switching || !current.canControl) return
        if (!current.input.offer(fields + mapOf("screen" to current.selectedDisplay.toString(), "client" to if (current.controlSupported) current.clientId else ""))) {
            state(current, true, "입력 지연 · 네트워크 상태를 확인하세요")
            return
        }
        if (!current.input.startDrain()) return
        inputWorker.execute {
            while (isCurrent(current) && active) {
                val next = current.input.next() ?: break
                try {
                    val encoded = next.entries.joinToString("&") {
                        "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
                    }.toByteArray(Charsets.UTF_8)
                    if (current.streamInput) {
                        var c = current.inputConnection.get()
                        if (c == null || !c.isHealthy) {
                            c?.close()
                            metrics.inputState = "연결 중"
                            c = InputSocket(current.base, current.token, onAck = { metrics.input = it; metrics.inputState = "정상" }) { index, revision ->
                                updateDisplay(current, index, revision)
                            }
                            current.inputConnection.set(c)
                        }
                        if (!isCurrent(current)) { current.inputConnection.getAndSet(null)?.close(); break }
                        c.send(encoded)
                        continue
                    }
                    val c = open(current, "/input", "POST")
                    try {
                        c.doOutput = true
                        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                        c.setFixedLengthStreamingMode(encoded.size)
                        c.outputStream.use { it.write(encoded) }
                        if (c.responseCode != 200) throw IOException("입력 거부: HTTP ${c.responseCode}")
                        c.inputStream.use { it.readBytes() }
                    } finally { c.disconnect() }
                } catch (e: Exception) {
                    current.inputConnection.getAndSet(null)?.close()
                    metrics.inputState = "복구 중"
                    if (isCurrent(current) && active) state(current, true, "입력 오류: ${e.message}")
                }
            }
        }
    }

    fun disconnect(silent: Boolean = false, forget: Boolean = true) {
        if (forget) target = null
        active = false
        val id = epoch.incrementAndGet()
        val previous = session
        session = null
        previous?.statsTask?.cancel(true)
        if (previous?.controlSupported == true) {
            try { monitorWorker.execute { try { controlRequest(previous, "release") } catch (_: Exception) { } } } catch (_: java.util.concurrent.RejectedExecutionException) { }
        }
        audioPlayer.stop()
        previous?.inputConnection?.getAndSet(null)?.close()
        pendingFrame.getAndSet(null)?.bitmap?.recycle()
        videoConnection.getAndSet(null)?.close()
        val connection = frameConnection.getAndSet(null)
        if (connection != null) closeWorker.execute { connection.disconnect() }
        if (!silent) main.post { if (epoch.get() == id) onState(false, "연결 안 됨") }
    }

    fun selectDisplay(index: Int) {
        val current = session ?: return
        if (!active || !current.canControl || (index == current.selectedDisplay && !current.switching)) return
        current.switching = true
        val generation = current.videoGeneration.incrementAndGet()
        pendingFrame.getAndSet(null)?.bitmap?.recycle()
        videoConnection.getAndSet(null)?.close()
        frameConnection.getAndSet(null)?.let { c -> closeWorker.execute { c.disconnect() } }
        onDisplayChanging()
        state(current, true, "모니터 ${index + 1} 전환 중…")
        monitorWorker.execute {
            if (!isCurrent(current) || current.videoGeneration.get() != generation) return@execute
            val c = open(current, "/display", "POST")
            try {
                val bytes = "index=$index&client=${if (current.controlSupported) current.clientId else ""}".toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
                if (c.responseCode != 200) throw IOException("모니터 변경 실패: ${c.responseCode}")
                val receipt = c.inputStream.use { JSONObject(it.bufferedReader().readText()) }
                if (isCurrent(current) && current.videoGeneration.get() == generation) {
                    current.selectedDisplay = index
                    current.displayRevision = receipt.optLong("displayRevision", current.displayRevision)
                    main.post { if (isCurrent(current) && current.videoGeneration.get() == generation) onDisplays(current.displayCount, index) }
                }
            } catch (e: Exception) { state(current, true, e.message ?: "모니터 변경 실패") }
            finally {
                c.disconnect()
                if (current.videoGeneration.get() == generation) current.switching = false
            }
        }
    }

    private fun updateDisplay(current: Session, index: Int, revision: Long) {
        main.post {
            if (isCurrent(current) && !current.switching && revision >= current.displayRevision) {
                current.displayRevision = revision
                if (current.selectedDisplay != index) {
                    current.selectedDisplay = index
                    current.videoGeneration.incrementAndGet()
                    videoConnection.getAndSet(null)?.close()
                    pendingFrame.getAndSet(null)?.bitmap?.recycle()
                    onDisplayChanging(); onDisplays(current.displayCount, index)
                }
            }
        }
    }
    private fun controlRequest(current: Session, action: String): JSONObject {
        val label = URLEncoder.encode(android.os.Build.MODEL.take(40), "UTF-8")
        val bytes = "action=$action&client=${current.clientId}&label=$label".toByteArray(Charsets.UTF_8)
        val c = open(current, "/control", "POST")
        return try {
            c.doOutput = true; c.setFixedLengthStreamingMode(bytes.size)
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            c.outputStream.use { it.write(bytes) }
            if (c.responseCode != 200) throw IOException("조작권 요청 실패: ${c.responseCode}")
            c.inputStream.use { JSONObject(it.bufferedReader().readText()) }
        } finally { c.disconnect() }
    }
    private fun updateControl(current: Session, state: JSONObject) {
        if (!isCurrent(current)) return
        val previouslyOwned = current.canControl
        current.canControl = state.optBoolean("mine", false)
        if (current.canControl && !previouslyOwned) metrics.inputState = "대기"
        val label = state.optString("label", "다른 기기")
        if (!current.canControl) metrics.inputState = "보기 전용"
        main.post { if (isCurrent(current)) onControl(current.canControl, label) }
    }
    fun claimControl() {
        val current = session ?: return
        if (!current.controlSupported) return
        monitorWorker.execute { try { updateControl(current, controlRequest(current, "claim")) } catch (e: Exception) { state(current, true, e.message ?: "조작권 요청 실패") } }
    }
    private var statusCount = 0
    private fun pollStatus(current: Session) {
        val started = System.nanoTime()
        val c = open(current, if (current.controlSupported) "/status?client=${current.clientId}" else "/health")
        try {
            if (c.responseCode != 200) throw IOException("상태 확인 실패")
            val status = c.inputStream.use { JSONObject(it.bufferedReader().readText()) }
            if (!isCurrent(current)) return
            metrics.rtt = (System.nanoTime() - started) / 1_000_000
            metrics.viewers = status.optInt("viewers", 1)
            updateDisplay(current, status.optInt("display", current.selectedDisplay), status.optLong("displayRevision", current.displayRevision))
            if (current.controlSupported) status.optJSONObject("control")?.let {
                if (!it.optBoolean("occupied", false)) updateControl(current, controlRequest(current, "join"))
                else updateControl(current, it)
            }
            val snapshot = metrics.snapshot()
            if (++statusCount % 10 == 0) log("stats fps=${snapshot.fps.toInt()} mbps=${"%.1f".format(java.util.Locale.ROOT, snapshot.mbps)} limit=${snapshot.limitMbps} codec=${snapshot.codec} lag=${snapshot.lagMs}ms rtt=${snapshot.rttMs}ms decode=${snapshot.decodeMs}ms")
            main.post { if (isCurrent(current)) onMetrics(snapshot) }
        } catch (_: Exception) {
            if (isCurrent(current)) { metrics.inputState = "연결 확인 중"; val snapshot = metrics.snapshot(); main.post { if (isCurrent(current)) onMetrics(snapshot) } }
        } finally { c.disconnect() }
    }
    fun refreshVideoProfile() {
        val current = session ?: return
        if (!active) return
        current.videoGeneration.incrementAndGet()
        videoConnection.getAndSet(null)?.close()
        onDisplayChanging()
    }
    /** Keep showing the last picture while a new keyframe is requested. */
    fun restartVideo() {
        val current = session ?: return
        if (!active) return
        log("manual video refresh")
        current.videoGeneration.incrementAndGet()
        videoConnection.getAndSet(null)?.close()
    }
    fun readClipboard(result: (String?, String?) -> Unit) = clipboard("GET", null, result)
    fun writeClipboard(text: String, result: (String?, String?) -> Unit) = clipboard("POST", text.toByteArray(Charsets.UTF_8), result)
    /** Calls back on the main thread with (text, error); exactly one of them is set. */
    private fun clipboard(method: String, body: ByteArray?, result: (String?, String?) -> Unit) {
        val current = session
        val problem = when {
            current == null || !active -> "먼저 PC를 연결하세요"
            !current.clipboard -> "PC 프로그램을 업데이트해야 쓸 수 있습니다"
            !current.canControl -> "먼저 조작권을 가져오세요"
            body != null && body.size > 1_048_576 -> "복사한 글이 너무 깁니다 (최대 1MB)"
            else -> null
        }
        if (problem != null || current == null) { result(null, problem); return }
        monitorWorker.execute {
            var text: String? = null; var error: String? = null
            try {
                val c = open(current, "/clipboard?client=${current.clientId}", method)
                try {
                    if (body != null) {
                        c.doOutput = true; c.setFixedLengthStreamingMode(body.size)
                        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                        c.outputStream.use { it.write(body) }
                    }
                    when (c.responseCode) {
                        200 -> text = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                        409 -> error = "먼저 조작권을 가져오세요"
                        413 -> error = "복사한 글이 너무 깁니다 (최대 1MB)"
                        else -> error = "클립보드 요청 실패 (HTTP ${c.responseCode})"
                    }
                } finally { c.disconnect() }
            } catch (_: Exception) { error = "클립보드 전송 실패 · 네트워크를 확인하세요" }
            main.post { if (isCurrent(current)) result(text, error) }
        }
    }
    fun refreshAudio() {
        val current = session
        audioPlayer.volume = audioVolume().coerceIn(0f, 1f)
        if (current != null && active && current.audioAvailable && audioEnabled()) audioPlayer.start(current.base, current.token)
        else { audioPlayer.stop(); if (current != null && audioEnabled() && !current.audioAvailable) metrics.audioState = "PC 모듈 업데이트 필요" }
    }

    fun pause() {
        foreground = false
        disconnect(silent = true, forget = false)
        onState(false, "앱 복귀 시 자동 연결")
    }

    fun resume() {
        foreground = true
        val previous = target ?: return
        connect(previous.host, previous.token, previous.legacy)
    }

    fun shutdown() {
        disconnect(silent = true)
        frameWorker.shutdownNow()
        inputWorker.shutdownNow()
        monitorWorker.shutdownNow()
        closeWorker.shutdown()
        statusWorker.shutdownNow()
    }

    private fun isCurrent(current: Session) = epoch.get() == current.id
    private fun state(current: Session, online: Boolean, message: String) {
        main.post { if (isCurrent(current)) onState(online, message) }
    }

    private fun <T> withFrameConnection(c: HttpURLConnection, block: (HttpURLConnection) -> T): T {
        frameConnection.set(c)
        return try { block(c) } finally {
            frameConnection.compareAndSet(c, null)
            c.disconnect()
        }
    }

    private fun open(current: Session, path: String, method: String = "GET"): HttpURLConnection =
        (URL(current.base + path).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = method
            connectTimeout = 3000
            readTimeout = 5000
            useCaches = false
            if (current.token.isNotEmpty()) setRequestProperty("Authorization", "Bearer ${current.token}")
            setRequestProperty("Cache-Control", "no-store")
        }
}
