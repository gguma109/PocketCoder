package com.pocketcoder.remote

import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResponsiveUiTest {
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun button(root: View, label: String) = descendants(root).filterIsInstance<TextView>().single { it.text.toString() == label }
    private fun measure(root: View, widthDp: Int, heightDp: Int) {
        val density = root.resources.displayMetrics.density
        val w = (widthDp * density).toInt(); val h = (heightDp * density).toInt()
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        root.viewTreeObserver.dispatchOnPreDraw()
    }
    private fun seedScreen(screen: RemoteScreenView) {
        val bitmap = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(12, 18, 28))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textSize = 27f; color = Color.rgb(132, 202, 179) }
        canvas.drawText("MainActivity.kt                         PocketCoder", 36f, 52f, paint)
        paint.color = Color.rgb(208, 216, 229)
        listOf("class MainActivity : Activity() {", "    override fun onCreate(state: Bundle?) {", "        super.onCreate(state)", "        showRemoteWorkspace()", "    }", "}", "", "$ gradle assembleDebug", "BUILD SUCCESSFUL").forEachIndexed { i, line ->
            canvas.drawText(line, 36f, 112f + i * 48, paint)
        }
        screen.show(bitmap)
    }
    private fun save(root: View, name: String) {
        // Match Android's pre-draw traversal after switching a previously GONE panel visible.
        root.viewTreeObserver.dispatchOnPreDraw()
        descendants(root).filterIsInstance<TextView>().filter { it.isShown }.forEach { it.onPreDraw() }
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/ui-previews").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun nativeInputLeavesVideoVisibleWithReducedKeyboardWindow() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val decor = controller.get().window.decorView
            measure(decor, 360, 780)
            val screen = decor.findViewWithTag<RemoteScreenView>("remoteScreen")
            seedScreen(screen)
            val pad = descendants(decor).filterIsInstance<TrackPadView>().single()
            assertTrue("The pad gets the space the picture does not need", pad.height >= 200 * pad.resources.displayMetrics.density)
            assertEquals("No empty bands around a 16:9 picture", screen.width * 9 / 16f, screen.height.toFloat(), 2f)
            val padBounds = Rect(); assertTrue(pad.getGlobalVisibleRect(padBounds))
            assertEquals("Entire compact trackpad must fit", pad.height, padBounds.height())
            checkCompactMouse(decor)
            save(decor, "s25-mouse")
            val originalHeight = screen.height
            val typed = decor.findViewWithTag<android.widget.EditText>("phoneInput")
            typed.requestFocus(); typed.performClick()
            typed.setText("한글과 English를 휴대폰 자판으로 입력")
            measure(decor, 360, 780)
            assertTrue(screen.height > originalHeight)
            save(decor, "s25-input")
            measure(decor, 360, 470) // Available app window after a phone IME opens.
            assertTrue(screen.height >= 150 * screen.resources.displayMetrics.density)
            val inputBounds = Rect(); assertTrue(typed.getGlobalVisibleRect(inputBounds))
            assertEquals(typed.height, inputBounds.height())
            var parent = screen.parent
            while (parent is View) { assertFalse(parent is ScrollView); parent = parent.parent }
            save(decor, "s25-ime-window")
            descendants(decor).single { it.contentDescription == "PC 화면만 크게 보기" }.performClick()
            measure(decor, 360, 780)
            assertTrue(screen.height > originalHeight)
            save(decor, "s25-expanded")
        } finally { controller.pause().stop().destroy() }
    }
    @Test
    @Config(qualifiers = "w780dp-h360dp-land-xhdpi")
    fun landscapePutsThumbRailsBesideAFullHeightVideo() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val decor = controller.get().window.decorView
            measure(decor, 780, 360)
            val density = decor.resources.displayMetrics.density
            val workspace = decor.findViewWithTag<View>("workspace")
            val screen = decor.findViewWithTag<RemoteScreenView>("remoteScreen")
            val left = decor.findViewWithTag<View>("leftRail"); val right = decor.findViewWithTag<View>("mouseControls")
            val deck = decor.findViewWithTag<View>("controlDeck")
            seedScreen(screen)
            assertEquals(workspace.height, screen.height)
            assertEquals(left.right, screen.left); assertEquals(screen.right, right.left)
            assertTrue("Video keeps most of the width", screen.width >= workspace.width * .74f)
            assertEquals(View.GONE, deck.visibility)
            val leftButtons = descendants(left).filterIsInstance<TextView>()
            for (view in leftButtons + listOf<View>(decor.findViewWithTag<View>("mouseScroll"), decor.findViewWithTag<View>("mouseDrag"), button(decor, "좌클릭"), button(decor, "우클릭"))) {
                val bounds = Rect(); assertTrue(view.getGlobalVisibleRect(bounds))
                assertEquals("Rail button must not be clipped: ${view.contentDescription}", view.height, bounds.height())
                assertTrue("Rail button must be easy to hit", view.height >= 34 * density)
            }
            save(decor, "s25-landscape")
            decor.findViewWithTag<View>("moreButton").performClick()
            measure(decor, 780, 360)
            val more = Rect(); assertTrue(decor.findViewWithTag<View>("moreKeys").getGlobalVisibleRect(more))
            assertTrue(descendants(decor.findViewWithTag("moreKeys")).filterIsInstance<TextView>().all { it.width >= 40 * density })
            save(decor, "landscape-more")
            decor.findViewWithTag<View>("openInput").performClick()
            measure(decor, 780, 220) // Available window after the IME opens.
            val typed = decor.findViewWithTag<android.widget.EditText>("phoneInput")
            assertTrue(typed.hasFocus())
            assertEquals(View.GONE, left.visibility)
            assertEquals(workspace.width, screen.width)
            assertTrue(screen.height >= 120 * density)
            val bounds = Rect(); assertTrue(typed.getGlobalVisibleRect(bounds))
            assertEquals(typed.height, bounds.height())
            save(decor, "landscape-ime-window")
            controller.get().onBackPressed()
            measure(decor, 780, 360)
            assertEquals(View.VISIBLE, left.visibility); assertFalse(typed.hasFocus())
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun moreKeysAndViewOnlyButtonAppearOnlyWhenNeeded() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val decor = controller.get().window.decorView
            measure(decor, 360, 780)
            seedScreen(decor.findViewWithTag("remoteScreen"))
            assertEquals(View.GONE, decor.findViewWithTag<View>("mouseControl").visibility)
            decor.findViewWithTag<View>("moreButton").performClick()
            measure(decor, 360, 780)
            checkCompactMouse(decor)
            save(decor, "s25-more")
            val icon = descendants(decor).single { it.contentDescription == "PC 화면만 크게 보기" }
            val drawn = Bitmap.createBitmap(icon.width, icon.height, Bitmap.Config.ARGB_8888).also { icon.draw(Canvas(it)) }
            val colors = (0 until drawn.width).flatMap { x -> (0 until drawn.height).map { y -> drawn.getPixel(x, y) } }
            assertTrue("The icon must be drawn inside its button", colors.any { Color.red(it) > 200 })
            decor.findViewWithTag<View>("moreButton").performClick()
            assertEquals(View.GONE, decor.findViewWithTag<View>("moreKeys").visibility)
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun rubbingThePictureSteersWhileTapsPinchesAndTwoFingerSwipesStaySeparate() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val sent = mutableListOf<String>()
        val view = RemoteScreenView(context) { _, _ -> sent += "tap" }
        view.pad = TrackPadView(context, { _, _ -> sent += "move" }, { sent += "click" }, { sent += "wheel" }, { sent += if (it) "down" else "up" }).apply { tapClicks = false }
        measure(view, 640, 360); seedScreen(view)
        fun touch(action: Int, time: Long, vararg points: Pair<Float, Float>) {
            val props = Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply { x = points[i].first; y = points[i].second; pressure = 1f; size = 1f } }
            val e = MotionEvent.obtain(100, time, action, points.size, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            view.onTouchEvent(e); e.recycle()
        }
        val second = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val secondUp = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        touch(MotionEvent.ACTION_DOWN, 100, 300f to 300f); touch(MotionEvent.ACTION_MOVE, 120, 400f to 300f); touch(MotionEvent.ACTION_UP, 140, 400f to 300f)
        assertEquals(setOf("move"), sent.toSet()); sent.clear()
        touch(MotionEvent.ACTION_DOWN, 200, 300f to 300f); touch(MotionEvent.ACTION_UP, 220, 300f to 300f)
        assertEquals(listOf("tap"), sent); sent.clear()
        touch(MotionEvent.ACTION_DOWN, 300, 300f to 200f); touch(second, 310, 300f to 200f, 500f to 200f)
        for (i in 1..8) touch(MotionEvent.ACTION_MOVE, 310L + i * 10, 300f to 200f + i * 20, 500f to 200f + i * 20)
        touch(secondUp, 400, 300f to 360f, 500f to 360f); touch(MotionEvent.ACTION_MOVE, 405, 340f to 360f); touch(MotionEvent.ACTION_UP, 410, 340f to 360f)
        assertEquals(setOf("wheel"), sent.toSet()); assertEquals(1f, view.zoom); sent.clear()
        touch(MotionEvent.ACTION_DOWN, 500, 600f to 300f); touch(second, 510, 600f to 300f, 700f to 300f)
        for (i in 1..8) touch(MotionEvent.ACTION_MOVE, 510L + i * 10, 600f - i * 30 to 300f, 700f + i * 30 to 300f)
        touch(secondUp, 600, 360f to 300f, 940f to 300f); touch(MotionEvent.ACTION_UP, 610, 360f to 300f)
        assertTrue("Pinch zooms: ${view.zoom}", view.zoom > 1.2f); assertTrue("Pinch sends nothing to the PC: $sent", sent.isEmpty())
    }
    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun portraitTabletKeepsFullWidthVideoWhenKeyboardMakesTheWindowWide() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val decor = controller.get().window.decorView
            measure(decor, 800, 1280)
            val screen = decor.findViewWithTag<RemoteScreenView>("remoteScreen")
            val deck = decor.findViewWithTag<View>("controlDeck")
            val typed = decor.findViewWithTag<android.widget.EditText>("phoneInput")
            seedScreen(screen)
            typed.requestFocus(); typed.performClick()
            typed.setText("태블릿에서도 PC 화면 전체 너비로 입력")
            for (availableHeight in listOf(700, 560)) {
                measure(decor, 800, availableHeight)
                val workspace = decor.findViewWithTag<View>("workspace")
                assertTrue("Reproduce an IME window wider than its remaining height", workspace.width > workspace.height)
                assertEquals("IME must not turn portrait video into a narrow column", workspace.width, screen.width)
                assertEquals(screen.width, deck.width)
                assertEquals(screen.bottom, deck.top)
                assertTrue(screen.height > 0)
                val bounds = Rect(); assertTrue(typed.getGlobalVisibleRect(bounds))
                assertEquals(typed.height, bounds.height())
                save(decor, "tablet-portrait-ime-$availableHeight")
            }
            measure(decor, 800, 1280)
            assertEquals(screen.width, deck.width)
            assertEquals(screen.bottom, deck.top)
            save(decor, "tablet-portrait-input")
        } finally { controller.pause().stop().destroy() }
    }

    private fun checkCompactMouse(decor: View) {
        val pad = decor.findViewWithTag<TrackPadView>("mouseTrackpad")
        val scroll = decor.findViewWithTag<ScrollStripView>("mouseScroll")
        val drag = decor.findViewWithTag<TextView>("mouseDrag")
        val padRect = Rect(); assertTrue(pad.getGlobalVisibleRect(padRect))
        for (view in listOf(scroll, drag, button(decor, "좌클릭"), button(decor, "우클릭"))) {
            val bounds = Rect(); assertTrue(view.getGlobalVisibleRect(bounds))
            assertEquals("Mouse control must not be clipped", view.height, bounds.height())
            assertTrue("Actions must be beside or below the pad", bounds.left >= padRect.right || bounds.top >= padRect.bottom)
        }
        assertTrue("Small screens still need enough steering room", pad.width >= 100 * pad.resources.displayMetrics.density)
    }
    @Test fun compactMouseActionsFitBesidePadOnNarrowPhone() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val decor = controller.get().window.decorView
            measure(decor, 320, 700)
            seedScreen(decor.findViewWithTag("remoteScreen"))
            checkCompactMouse(decor)
            save(decor, "phone-narrow-mouse")
        } finally { controller.pause().stop().destroy() }
    }
    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun compactMouseOnPortraitTablet() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val decor = controller.get().window.decorView
            measure(decor, 800, 1280)
            seedScreen(decor.findViewWithTag("remoteScreen"))
            checkCompactMouse(decor)
            save(decor, "tablet-portrait-mouse")
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun settingsSavePerDevicePreferencesAndRemainReachableOnAPhone() {
        val preferences = org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("pocketcoder", 0)
        preferences.edit().putString("quality", "balanced").putInt("videoFps", 60).putInt("mbps", 15).putBoolean("audioEnabled", false).commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val decor = controller.get().window.decorView
            measure(decor, 360, 780)
            button(decor, "연결").performClick()
            measure(decor, 360, 780)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val spinners = descendants(decor).filterIsInstance<android.widget.Spinner>()
            assertTrue(spinners[0].selectedItem.toString().startsWith("균형"))
            assertEquals("60 FPS", spinners[1].selectedItem.toString())
            val qr = button(decor, "QR 스캔 연결"); val connect = button(decor, "PC 연결")
            assertTrue("QR button must be a full-size touch target", qr.height > 0)
            assertEquals(connect.height, qr.height)
            assertEquals("QR and connect share one row at a 1:1 ratio", connect.width, qr.width)
            val address = descendants(decor).filterIsInstance<android.widget.EditText>().first { it.hint?.toString() == "PC Tailscale IP:포트" }
            assertTrue("address input must not collapse", address.height >= qr.height)
            assertEquals(button(decor, "조작권 가져오기").height, button(decor, "앱 ${BuildConfig.VERSION_NAME} · 업데이트 확인").height)
            spinners[1].setSelection(2)
            measure(decor, 360, 780)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(30, preferences.getInt("videoFps", 0))
            save(decor, "settings-phone-top")
            val scroll = decor.findViewWithTag<ScrollView>("settingsScroll")
            scroll.fullScroll(View.FOCUS_DOWN)
            measure(decor, 360, 780)
            val bounds = Rect()
            assertTrue(button(decor, "앱 ${BuildConfig.VERSION_NAME} · 업데이트 확인").getGlobalVisibleRect(bounds))
            save(decor, "settings-phone-bottom")
        } finally { controller.pause().stop().destroy(); preferences.edit().clear().commit() }
    }

    @Test fun monitorChangeClearsTheOldFrameAndMjpegMarginsAreOpaque() {
        val view = RemoteScreenView(org.robolectric.RuntimeEnvironment.getApplication()) { _, _ -> }
        measure(view, 360, 600)
        view.setBackgroundColor(Color.RED) // Any transparent letterbox would expose stale content underneath.
        view.show(Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) })
        view.zoom = 3f
        view.beginDisplaySwitch()
        assertEquals(1f, view.zoom)
        var image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        assertEquals(Color.rgb(11, 18, 31), image.getPixel(2, 2))
        view.show(Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) })
        image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        assertEquals("Previous monitor must not show through the portrait letterbox", Color.rgb(11, 18, 31), image.getPixel(2, view.height / 2))
        assertEquals(Color.BLUE, image.getPixel(view.width / 2, view.height / 2))
    }

    @Test fun draggingZoomedVideoPansWithoutClickingAndFitResetsIt() {
        val view = RemoteScreenView(org.robolectric.RuntimeEnvironment.getApplication()) { _, _ -> clicks++ }
        measure(view, 360, 240)
        seedScreen(view)
        view.zoom = 2f
        fun touch(action: Int, x: Float, time: Long) {
            val e = MotionEvent.obtain(100, time, action, x, 100f, 0)
            view.onTouchEvent(e); e.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 150f, 100)
        touch(MotionEvent.ACTION_MOVE, 240f, 150)
        touch(MotionEvent.ACTION_UP, 240f, 200)
        assertEquals(0, clicks)
        view.resetZoom()
        assertEquals(1f, view.zoom)
        touch(MotionEvent.ACTION_DOWN, 150f, 300)
        touch(MotionEvent.ACTION_UP, 150f, 350)
        assertEquals(1, clicks)
    }
    private var clicks = 0
}
