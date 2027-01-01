package com.pocketcoder.remote

import android.view.KeyEvent as K

/** Physical keyboard keys as the Windows virtual-key codes the server already accepts from the PC viewer. */
internal fun windowsVirtualKey(code: Int): Int? = when (code) {
    in K.KEYCODE_A..K.KEYCODE_Z -> 0x41 + code - K.KEYCODE_A
    in K.KEYCODE_0..K.KEYCODE_9 -> 0x30 + code - K.KEYCODE_0
    in K.KEYCODE_F1..K.KEYCODE_F12 -> 0x70 + code - K.KEYCODE_F1
    in K.KEYCODE_NUMPAD_0..K.KEYCODE_NUMPAD_9 -> 0x60 + code - K.KEYCODE_NUMPAD_0
    K.KEYCODE_DEL -> 8; K.KEYCODE_TAB -> 9; K.KEYCODE_ENTER, K.KEYCODE_NUMPAD_ENTER -> 13
    K.KEYCODE_SHIFT_LEFT -> 160; K.KEYCODE_SHIFT_RIGHT -> 161
    K.KEYCODE_CTRL_LEFT -> 162; K.KEYCODE_CTRL_RIGHT -> 163; K.KEYCODE_ALT_LEFT -> 164
    // Korean PC keyboards use the right Alt position for Hangul/English.
    K.KEYCODE_ALT_RIGHT, K.KEYCODE_LANGUAGE_SWITCH, K.KEYCODE_KANA -> 21
    K.KEYCODE_BREAK -> 19; K.KEYCODE_CAPS_LOCK -> 20; K.KEYCODE_ESCAPE -> 27; K.KEYCODE_SPACE -> 32
    K.KEYCODE_PAGE_UP -> 33; K.KEYCODE_PAGE_DOWN -> 34; K.KEYCODE_MOVE_END -> 35; K.KEYCODE_MOVE_HOME -> 36
    K.KEYCODE_DPAD_LEFT -> 37; K.KEYCODE_DPAD_UP -> 38; K.KEYCODE_DPAD_RIGHT -> 39; K.KEYCODE_DPAD_DOWN -> 40
    K.KEYCODE_SYSRQ -> 44; K.KEYCODE_INSERT -> 45; K.KEYCODE_FORWARD_DEL -> 46
    K.KEYCODE_META_LEFT, K.KEYCODE_META_RIGHT -> 91; K.KEYCODE_MENU -> 93
    K.KEYCODE_NUMPAD_MULTIPLY -> 106; K.KEYCODE_NUMPAD_ADD -> 107; K.KEYCODE_NUMPAD_SUBTRACT -> 109
    K.KEYCODE_NUMPAD_DOT -> 110; K.KEYCODE_NUMPAD_DIVIDE -> 111; K.KEYCODE_NUM_LOCK -> 144; K.KEYCODE_SCROLL_LOCK -> 145
    K.KEYCODE_SEMICOLON -> 186; K.KEYCODE_EQUALS -> 187; K.KEYCODE_COMMA -> 188; K.KEYCODE_MINUS -> 189
    K.KEYCODE_PERIOD -> 190; K.KEYCODE_SLASH -> 191; K.KEYCODE_GRAVE -> 192; K.KEYCODE_LEFT_BRACKET -> 219
    K.KEYCODE_BACKSLASH -> 220; K.KEYCODE_RIGHT_BRACKET -> 221; K.KEYCODE_APOSTROPHE -> 222
    else -> null
}

/** Remembers what is down on the PC so a lost focus or a dropped connection cannot leave a key stuck. */
internal class HardwareKeys(private val send: (type: String, vk: Int) -> Unit) {
    private val held = linkedSetOf<Int>()
    /** Returns true when the key belongs to the PC. [capture] is false while the phone itself needs the keyboard. */
    fun handle(code: Int, down: Boolean, capture: Boolean): Boolean {
        val vk = windowsVirtualKey(code) ?: return false
        if (!down) { if (!held.remove(vk)) return false; send("keyup", vk); return true }
        if (!capture) return false
        held += vk; send("keydown", vk)
        return true
    }
    fun releaseAll() { held.toList().asReversed().forEach { send("keyup", it) }; held.clear() }
}
