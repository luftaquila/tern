// Copyright (C) 2026 luftaquila
// SPDX-License-Identifier: GPL-3.0-only
// Additional terms under GPL section 7 apply; see NOTICE.

package io.github.luftaquila.tern.termview

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import io.github.luftaquila.tern.input.StickyModifiers
import io.github.luftaquila.tern.terminal.ColorSchemes
import io.github.luftaquila.tern.terminal.TerminalEmulator
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowInputMethodManager
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Keyboard calls against the real view and input connection, and what the remote line contains
 * afterwards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TerminalViewInputTest.Imm::class], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TerminalViewInputTest {

    @Implements(InputMethodManager::class)
    class Imm : ShadowInputMethodManager() {
        @Implementation
        public override fun restartInput(view: View) = keyboard.connect()
    }

    /** The remote's line editor: typed text, DEL and the left and right arrows. */
    private class RemoteLine : TerminalBackend {
        override val emulator = TerminalEmulator(80, 24, 100, ColorSchemes.DEFAULT) {}
        override val lock = Any()
        val text = StringBuilder()
        private var cursor = 0

        override fun write(data: ByteArray) {
            var s = String(data, Charsets.UTF_8)
            while (s.isNotEmpty()) {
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

    private class Keyboard(private val view: View) {
        lateinit var connection: InputConnection

        /** Android creates the new connection before it closes the previous one. */
        fun connect() {
            val previous = if (::connection.isInitialized) connection else null
            connection = view.onCreateInputConnection(EditorInfo())
            previous?.closeConnection()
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
    fun aLongCompositionOnTheLastRowStaysVisibleToItsEnd() {
        view.layout(0, 0, 400, 400)
        remote.emulator.feed("\r\n".repeat(60).toByteArray())
        ic.setComposingText("가".repeat(100), 1)
        val shorter = screenshot()
        ic.setComposingText("가".repeat(120), 1)
        assertFalse(shorter.sameAs(screenshot()))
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
