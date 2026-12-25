// Copyright (C) 2026 luftaquila
// SPDX-License-Identifier: GPL-3.0-only
// Additional terms under GPL section 7 apply; see NOTICE.

package io.github.luftaquila.tern.termview

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import io.github.luftaquila.tern.input.StickyModifiers
import io.github.luftaquila.tern.terminal.ColorSchemes
import io.github.luftaquila.tern.terminal.TerminalEmulator
import io.github.luftaquila.tern.terminal.TerminalKey
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowInputMethodManager
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Keyboard calls against the real view and input connection, and what the remote line contains
 * afterwards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TerminalViewInputTest.Imm::class], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TerminalViewInputTest {

    /** Like Android's: tells the keyboard about a selection only when it differs from the last one. */
    @Implements(InputMethodManager::class)
    class Imm : ShadowInputMethodManager() {
        @Implementation
        public override fun restartInput(view: View) = keyboard.connect()

        @Implementation
        @Suppress("UNUSED_PARAMETER")
        protected fun invalidateInput(view: View) = keyboard.invalidate()

        @Implementation
        @Suppress("UNUSED_PARAMETER")
        protected fun updateSelection(view: View, selStart: Int, selEnd: Int, composingStart: Int, composingEnd: Int) {
            val new = listOf(selStart, selEnd, composingStart, composingEnd)
            if (new == keyboard.reported) return
            keyboard.updates += keyboard.reported[0] to selStart
            keyboard.reported = new
        }
    }

    /** The remote's line editor: typed text, DEL and the left and right arrows. Counts mouse events. */
    private class RemoteLine : TerminalBackend {
        override val emulator = TerminalEmulator(80, 24, 100, ColorSchemes.DEFAULT) {}
        override val lock = Any()
        val text = StringBuilder()
        var mouseEvents = 0
        private var cursor = 0

        override fun write(data: ByteArray) {
            var s = String(data, Charsets.UTF_8)
            while (s.isNotEmpty()) {
                val mouse = Regex("^\u001b\\[<[0-9;]+[Mm]").find(s)
                if (mouse != null) {
                    mouseEvents++
                    s = s.substring(mouse.value.length)
                    continue
                }
                val arrow = Regex("^\u001b[\\[O]([CD])").find(s)
                when {
                    arrow != null -> cursor = (cursor + if (arrow.groupValues[1] == "C") 1 else -1).coerceIn(0, text.length)
                    s[0] == '\u007f' -> if (cursor > 0) text.deleteCharAt(--cursor)
                    else -> text.insert(cursor++, s[0])
                }
                s = s.substring(arrow?.value?.length ?: 1)
            }
        }

        override fun resize(columns: Int, rows: Int, widthPx: Int, heightPx: Int) = Unit
        override fun reportSize() = Unit
        override fun addScreenListener(listener: () -> Unit) = Unit
        override fun removeScreenListener(listener: () -> Unit) = Unit
    }

    /**
     * Writes Hangul in place like Gboard 18 and tracks the cursor like AOSP's LatinIME: it counts
     * what it typed itself, and ignores a report between the last one and where it expects the
     * cursor (RichInputConnection.isBelatedExpectedUpdate).
     */
    private class Keyboard(private val view: View) {
        lateinit var connection: InputConnection
        var reported = listOf(0, 0, -1, -1)
        val updates = ArrayDeque<Pair<Int, Int>>()
        private var expected = 0

        /** The syllable being composed; a restart forgets it. */
        private var syllable = false

        /** Android cancels what the keyboard sends until it has read the new text. */
        private var cancelled = false

        /** Android creates the new connection before it closes the previous one. */
        fun connect() {
            val previous = if (::connection.isInitialized) connection else null
            connection = view.onCreateInputConnection(EditorInfo())
            previous?.closeConnection()
            reported = listOf(0, 0, -1, -1)
            updates.clear()
            expected = 0
            syllable = false
            cancelled = false
        }

        fun invalidate() {
            cancelled = true
            syllable = false
        }

        fun readUpdates() {
            if (cancelled) {
                cancelled = false
                connection.finishComposingText()
                expected = connection.getTextBeforeCursor(10_000, 0)!!.length
                reported = listOf(expected, expected, -1, -1)
                updates.clear()
            }
            while (updates.isNotEmpty()) {
                val (old, new) = updates.removeFirst()
                val moved = expected == old && old != new
                if (moved || (new - old) * (expected - new) < 0) expected = new
            }
        }

        /** A key that turns the syllable into [composed], or is typed alone when there is none. */
        fun jamo(jamo: String, composed: String) {
            if (syllable) rewriteSyllable(composed) else commit(jamo)
            syllable = !cancelled
        }

        fun commit(text: String) {
            expected += text.length
            if (!cancelled) connection.commitText(text, 1)
        }

        fun enterKey() {
            expected++
            if (!cancelled) connection.key(KeyEvent.KEYCODE_ENTER)
        }

        fun rewriteSyllable(text: String) {
            val end = expected
            expected += text.length - 1
            if (!cancelled) connection.replaceText(end - 1, end, text, 1, null)
        }
    }

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val view = TerminalView(activity, StickyModifiers())
    private val remote = RemoteLine()
    private val line get() = remote.text.toString()
    private val ic get() = keyboard.connection

    @BeforeTest
    fun setUp() {
        keyboard = Keyboard(view)
        activity.setContentView(view)
        view.backend = remote
        keyboard.connect()
        remote.write("$ ".toByteArray()) // not typed by the keyboard
    }

    @Test
    fun backspaceInsideABatchDeletesOneCharacterOfTheComposition() {
        ic.setComposingText("안녕 반가워", 1)
        ic.batch { key(KeyEvent.KEYCODE_DEL) }
        assertEquals("$ 안녕 반가", line)
        ic.batch { key(KeyEvent.KEYCODE_DEL) }
        assertEquals("$ 안녕 반", line)
    }

    @Test
    fun backspaceInsideABatchDeletesOneCharacterOfReopenedText() {
        ic.commitText("안녕 반가워", 1)
        ic.setComposingRegion(0, 6)
        ic.batch { key(KeyEvent.KEYCODE_DEL) }
        assertEquals("$ 안녕 반가", line)
    }

    @Test
    fun enterInsideABatchSendsTheTextBeforeIt() {
        ic.setComposingText("안녕", 1)
        ic.batch { key(KeyEvent.KEYCODE_ENTER) }
        assertEquals("$ 안녕\r", line)
        ic.batch {
            commitText("ls", 1)
            key(KeyEvent.KEYCODE_ENTER)
        }
        assertEquals("$ 안녕\rls\r", line)
    }

    @Test
    fun aNewConnectionNeitherRepeatsNorErasesTheText() {
        ic.commitText("git ", 1)
        ic.setComposingText("상태", 1)
        keyboard.connect()
        assertEquals("$ git 상태", line)
        ic.finishComposingText()
        ic.commitText("!", 1)
        assertEquals("$ git 상태!", line)
    }

    @Test
    fun syllablesAfterEnterOnAnEmptyLineAreNotRepeated() {
        for (enter in listOf({ keyboard.commit("\n") }, { keyboard.enterKey() })) {
            keyboard.connect()
            val before = line
            repeat(5) {
                enter()
                keyboard.readUpdates()
            }
            typeWord(readUpdates = true)
            assertEquals(before + "\r".repeat(5) + "텍스트 ", line)
        }
    }

    @Test
    fun syllablesTypedBeforeTheKeyboardHearsOfEnterAreNotRepeated() {
        keyboard.commit("ls")
        keyboard.commit("\n")
        typeWord(readUpdates = false)
        assertEquals("$ ls\r텍스트 ", line)
    }

    @Test
    fun syllablesAfterAnExtraKeyAreNotRepeated() {
        for (extraKey in listOf(TerminalKey.TAB, TerminalKey.ENTER)) {
            keyboard.commit("ls")
            val before = line
            view.sendKey(extraKey)
            typeWord(readUpdates = false) // with positions from before the extra key
            keyboard.readUpdates()
            typeWord(readUpdates = true)
            assertEquals(before + (if (extraKey == TerminalKey.TAB) "\t" else "\r") + "텍스트 ", line)
        }
    }

    @Test
    fun aControlKeyOnAnEmptyLineIsNotCountedAsText() {
        view.modifiers.toggleCtrl()
        keyboard.commit("c")
        keyboard.readUpdates()
        typeWord(readUpdates = true)
        assertEquals("$ \u0003텍스트 ", line)
    }

    @Test
    fun backspaceAfterEnterReachesTheRemoteOnce() {
        keyboard.commit("ls")
        keyboard.enterKey()
        ic.key(KeyEvent.KEYCODE_DEL)
        assertEquals("$ ls", line)
        keyboard.readUpdates()
        ic.key(KeyEvent.KEYCODE_DEL)
        assertEquals("$ l", line)
    }

    @Test
    fun aLongCompositionOnTheLastRowStaysVisibleToItsEnd() {
        view.layout(0, 0, 400, 400)
        remote.emulator.feed("\r\n".repeat(60).toByteArray())
        ic.setComposingText("가".repeat(100), 1)
        val shorter = screenshot()
        ic.setComposingText("가".repeat(120), 1)
        assertFalse(shorter.sameAs(screenshot()))
    }

    @Test
    fun deletionAcrossALineBreakKeepsTheCompositionAfterIt() {
        keyboard.enterKey()
        ic.setComposingText("가", 1)
        ic.deleteSurroundingText(2, 0)
        assertEquals("\$가", line)
    }

    @Test
    fun leavingTheLineRightAfterEnterMovesTheRemoteCursor() {
        ic.commitText("ab", 1)
        ic.batch {
            key(KeyEvent.KEYCODE_ENTER)
            setSelection(1, 1)
        }
        ic.commitText("x", 1)
        assertEquals("$ axb\r", line)
    }

    @Test
    fun typingWhileAScrollStillGlidesComposesSyllables() {
        view.layout(0, 0, 400, 400)
        remote.emulator.feed("\u001b[?1049h\u001b[?1000h\u001b[?1006h".toByteArray())
        fling()
        val dragged = remote.mouseEvents
        glide()
        assertTrue(remote.mouseEvents > dragged)
        for ((jamo, composed) in listOf("ㅇ" to "ㅇ", "ㅐ" to "애", "ㅂ" to "앱")) {
            keyboard.jamo(jamo, composed)
            glide()
            keyboard.readUpdates()
        }
        keyboard.commit(" ")
        assertEquals("$ 앱 ", line)
    }

    @Test
    fun typingWhileTheHistoryStillGlidesStaysAtTheBottom() {
        view.layout(0, 0, 400, 400)
        remote.emulator.feed((1..90).joinToString("") { "$it\r\n" }.toByteArray())
        val bottom = screenshot()
        fling()
        glide()
        assertFalse(bottom.sameAs(screenshot()))
        keyboard.commit("a")
        val typed = screenshot()
        glide()
        assertTrue(typed.sameAs(screenshot()))
    }

    /** A fast swipe down, as the touch screen reports it. */
    private fun fling() {
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 200f, y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 50f)
        for (y in 80..320 step 40) {
            ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
            touch(MotionEvent.ACTION_MOVE, y.toFloat())
        }
        touch(MotionEvent.ACTION_UP, 320f)
    }

    /** The time between two keys, with the frames drawn in it. */
    private fun glide() = repeat(8) {
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        view.computeScroll()
    }

    /** 텍스트 on the 2-set layout, then a space. */
    private fun typeWord(readUpdates: Boolean) {
        keyboard.commit("ㅌ")
        for (step in listOf("테", "텍", "텏", "텍스", "슽", "스트")) {
            if (readUpdates) keyboard.readUpdates()
            keyboard.rewriteSyllable(step)
        }
        if (readUpdates) keyboard.readUpdates()
        keyboard.commit(" ")
        keyboard.readUpdates()
    }

    private fun screenshot(): Bitmap =
        Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    private companion object {
        lateinit var keyboard: Keyboard

        fun InputConnection.key(code: Int) {
            sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }

        fun InputConnection.batch(edits: InputConnection.() -> Unit) {
            beginBatchEdit()
            edits()
            endBatchEdit()
        }
    }
}
