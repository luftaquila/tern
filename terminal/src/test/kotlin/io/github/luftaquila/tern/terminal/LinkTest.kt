// Copyright (C) 2026 luftaquila
// SPDX-License-Identifier: GPL-3.0-only
// Additional terms under GPL section 7 apply; see NOTICE.

package io.github.luftaquila.tern.terminal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which address a touch on a cell opens. Program layouts are those of tmux 3.8 and Claude Code 2.1. */
class LinkTest {
    private fun TestTerm.url(row: Int, col: Int): String? = TerminalLinks.linkAt(emu, row, col)?.url

    private fun TestTerm.spans(row: Int, col: Int): List<Triple<Int, Int, Int>>? =
        TerminalLinks.linkAt(emu, row, col)?.spans?.map { Triple(it.row, it.startCol, it.endCol) }

    /** Rows as a program that lays out its own text prints them. */
    private fun TestTerm.rows(vararg rows: String): TestTerm = feed(rows.joinToString("\r\n"))

    @Test
    fun addressOnOneRow() {
        val t = TestTerm(cols = 60).feed("see https://example.com/a?b=c#d here")
        assertEquals("https://example.com/a?b=c#d", t.url(0, 4))
        assertEquals("https://example.com/a?b=c#d", t.url(0, 30))
        assertEquals(listOf(Triple(0, 4, 31)), t.spans(0, 12))
        assertNull(t.url(0, 1))
        assertNull(t.url(0, 31))
        assertNull(t.url(0, 33))
        assertNull(t.url(0, 50))
    }

    @Test
    fun plainHttpAndUpperCaseScheme() {
        val t = TestTerm(cols = 60).feed("http://localhost:5173/ HTTPS://EXAMPLE.COM/A")
        assertEquals("http://localhost:5173/", t.url(0, 0))
        assertEquals("HTTPS://EXAMPLE.COM/A", t.url(0, 30))
    }

    @Test
    fun textThatIsNoAddress() {
        val t = TestTerm(cols = 60).rows("https:// and http://. are no addresses", "ftp://example.com/x www.example.com")
        for (col in 0 until 40) {
            assertNull(t.url(0, col), "row 0 col $col")
            assertNull(t.url(1, col), "row 1 col $col")
        }
    }

    @Test
    fun punctuationAroundAnAddress() {
        val t = TestTerm(cols = 70, rows = 8).rows(
            "Read https://example.com/a.",
            "(see https://example.com/b), or <https://example.com/c>",
            "[text](https://example.com/d) 'https://example.com/e';",
            "https://en.wikipedia.org/wiki/Tern_(bird) **https://example.com/f**",
            "\"url\": \"https://example.com/g\", `https://example.com/h`",
            "curl -fsSL https://example.com/install.sh | sh",
        )
        assertEquals("https://example.com/a", t.url(0, 10))
        assertNull(t.url(0, 26))
        assertEquals("https://example.com/b", t.url(1, 10))
        assertEquals("https://example.com/c", t.url(1, 40))
        assertEquals("https://example.com/d", t.url(2, 10))
        assertEquals("https://example.com/e", t.url(2, 35))
        assertEquals("https://en.wikipedia.org/wiki/Tern_(bird)", t.url(3, 5))
        assertEquals("https://example.com/f", t.url(3, 50))
        assertEquals("https://example.com/g", t.url(4, 12))
        assertEquals("https://example.com/h", t.url(4, 40))
        assertEquals("https://example.com/install.sh", t.url(5, 20))
    }

    @Test
    fun textRightAfterAnAddress() {
        val t = TestTerm(cols = 60).feed("주소는 https://example.com/docs를 참고")
        assertEquals("https://example.com/docs", t.url(0, 10))
        // "주소는 " takes seven cells, the address the next 24.
        assertEquals(listOf(Triple(0, 7, 31)), t.spans(0, 10))
        assertNull(t.url(0, 31))
    }

    @Test
    fun addressWrappedByTheTerminal() {
        val t = TestTerm(cols = 20).feed("go https://example.com/one/two/three ok")
        assertEquals(listOf("go https://example.c", "om/one/two/three ok"), t.screen().take(2))
        assertEquals("https://example.com/one/two/three", t.url(0, 5))
        assertEquals("https://example.com/one/two/three", t.url(1, 3))
        assertEquals(listOf(Triple(0, 3, 20), Triple(1, 0, 16)), t.spans(1, 3))
        assertNull(t.url(1, 17))
    }

    @Test
    fun addressWrappedByTheTerminalIntoTheScrollback() {
        val t = TestTerm(cols = 20, rows = 3).feed("go https://example.com/one/two/three/four/five/six/seven ok\r\n\r\nlast")
        assertEquals(listOf("go https://example.c", "om/one/two/three/fou"), t.history())
        val url = "https://example.com/one/two/three/four/five/six/seven"
        assertEquals(url, t.url(-2, 5))
        assertEquals(url, t.url(-1, 5))
        assertEquals(url, t.url(0, 5))
        assertEquals(listOf(Triple(-2, 3, 20), Triple(-1, 0, 20), Triple(0, 0, 16)), t.spans(0, 5))
    }

    @Test
    fun addressEndingBeforeTheEdge() {
        val t = TestTerm(cols = 40).rows(
            "remote:   https://example.com/pull/new",
            "remote:",
            "see https://example.com/a",
            "and then the rest",
        )
        assertEquals("https://example.com/pull/new", t.url(0, 12))
        assertEquals("https://example.com/a", t.url(2, 6))
    }

    @Test
    fun addressCutAtTheScreenEdgeByAProgram() {
        // A full row followed by CR LF leaves no wrap mark: less, tmux and vim print long lines so.
        val t = TestTerm(cols = 30).rows(
            "fetch https://example.com/pack",
            "ages/tern.tar.gz done",
        )
        assertFalse(t.emu.getRow(0).isWrapped)
        assertEquals("https://example.com/packages/tern.tar.gz", t.url(0, 10))
        assertEquals("https://example.com/packages/tern.tar.gz", t.url(1, 2))
        assertEquals(listOf(Triple(0, 6, 30), Triple(1, 0, 16)), t.spans(1, 2))
    }

    @Test
    fun rowsThatEachHoldAnAddress() {
        val t = TestTerm(cols = 30).rows(
            "https://example.com/files/0001",
            "https://example.com/files/0002",
            "https://example.com/files/0003",
        )
        assertEquals("https://example.com/files/0001", t.url(0, 10))
        assertEquals("https://example.com/files/0002", t.url(1, 10))
        assertEquals("https://example.com/files/0003", t.url(2, 10))
    }

    @Test
    fun indentedParagraphOfClaudeCode() {
        val t = TestTerm(cols = 56, rows = 12).rows(
            "⏺ See https://example.com/a/very/long/path/that/keeps/go",
            "  ing/and/going/0123456789/abcdefghijklmnopqrstuvwxyz/01",
            "  23456789/abcdefghijklmnopqrstuvwxyz/end?query=value&ot",
            "  her=thing for details.",
            "",
            "  Short one: https://example.com/short/path/abcdefghijkl",
            "  mnopqrstuvwxyz/0123456789 and then more words follow",
            "  here to fill the line.",
            "",
            "  - list item with",
            "    https://example.com/list/item/abcdefghijklmnopqrstuv",
            "    wxyz/0123456789/abcdefghijklmnopqrstuvwxyz inside",
        )
        val long = "https://example.com/a/very/long/path/that/keeps/going/and/going/0123456789/" +
            "abcdefghijklmnopqrstuvwxyz/0123456789/abcdefghijklmnopqrstuvwxyz/end?query=value&other=thing"
        for (row in 0..2) assertEquals(long, t.url(row, 30), "row $row")
        assertEquals(long, t.url(3, 5))
        assertNull(t.url(3, 13))
        assertEquals(
            listOf(Triple(0, 6, 56), Triple(1, 2, 56), Triple(2, 2, 56), Triple(3, 2, 11)),
            t.spans(1, 30),
        )
        val short = "https://example.com/short/path/abcdefghijklmnopqrstuvwxyz/0123456789"
        assertEquals(short, t.url(5, 20))
        assertEquals(short, t.url(6, 5))
        val item = "https://example.com/list/item/abcdefghijklmnopqrstuvwxyz/0123456789/abcdefghijklmnopqrstuvwxyz"
        assertEquals(item, t.url(10, 20))
        assertEquals(item, t.url(11, 20))
    }

    @Test
    fun wordAfterAnAddressAtTheEdgeOfAnIndentedParagraph() {
        // The address ends in the last column and fits on a row: the next word is not part of it.
        val t = TestTerm(cols = 40).rows(
            "⏺ See the page https://example.com/intro",
            "  and then go on.",
        )
        assertEquals("⏺ See the page https://example.com/intro", t.line(0))
        assertEquals("https://example.com/intro", t.url(0, 20))
    }

    @Test
    fun commandInACodeBlockOfClaudeCode() {
        val t = TestTerm(cols = 56).rows(
            "  curl -fsSL https://example.com/install/abcdefghijklmno",
            "  pqrstuvwxyz/0123456789/script.sh | sh",
        )
        val url = "https://example.com/install/abcdefghijklmnopqrstuvwxyz/0123456789/script.sh"
        assertEquals(url, t.url(0, 30))
        assertEquals(url, t.url(1, 10))
    }

    @Test
    fun tableOfClaudeCode() {
        val t = TestTerm(cols = 56, rows = 10).rows(
            "⏺ ┌───────┬──────────────────────────────────────────┐",
            "  │ Name  │                   Link                   │",
            "  ├───────┼──────────────────────────────────────────┤",
            "  │       │ https://example.com/docs/abcdefghijklmno │",
            "  │ docs  │ pqrstuvwxyz/0123456789/abcdefghijklmnopq │",
            "  │       │ rstuvwxyz                                │",
            "  ├───────┼──────────────────────────────────────────┤",
            "  │ short │ https://example.com/s                    │",
            "  └───────┴──────────────────────────────────────────┘",
        )
        val url = "https://example.com/docs/abcdefghijklmnopqrstuvwxyz/0123456789/abcdefghijklmnopqrstuvwxyz"
        for (row in 3..5) assertEquals(url, t.url(row, 14), "row $row")
        assertEquals(listOf(Triple(3, 12, 52), Triple(4, 12, 52), Triple(5, 12, 21)), t.spans(4, 30))
        assertEquals("https://example.com/s", t.url(7, 20))
        assertNull(t.url(4, 5))
    }

    @Test
    fun quoteOfClaudeCode() {
        val t = TestTerm(cols = 56).rows(
            "  ▎ quoted https://example.com/quote/abcdefghijklmnopqrs",
            "  ▎ tuvwxyz/0123456789/abcdefghijklmnopqrstuvwxyz end",
        )
        val url = "https://example.com/quote/abcdefghijklmnopqrstuvwxyz/0123456789/abcdefghijklmnopqrstuvwxyz"
        assertEquals(url, t.url(0, 20))
        assertEquals(url, t.url(1, 10))
        assertNull(t.url(1, 52))
    }

    @Test
    fun paragraphWithARightMargin() {
        // The prompt as Claude Code shows it again: indented by two columns, one left free on the right.
        val t = TestTerm(cols = 56, rows = 8).rows(
            "❯ Reply with exactly the following text, verbatim, and",
            "  nothing else. Do not use tools.",
            "",
            "  See https://example.com/a/very/long/path/that/keeps/g",
            "  oing/and/going/0123456789/abcdefghijklmnopqrstuvwxyz/",
            "  0123456789/abcdefghijklmnopqrstuvwxyz/end?query=value",
            "  &other=thing for details.",
        )
        val url = "https://example.com/a/very/long/path/that/keeps/going/and/going/0123456789/" +
            "abcdefghijklmnopqrstuvwxyz/0123456789/abcdefghijklmnopqrstuvwxyz/end?query=value&other=thing"
        for (row in 3..6) assertEquals(url, t.url(row, 8), "row $row")
    }

    @Test
    fun rowsOfEqualLengthBelowAnAddress() {
        val t = TestTerm(cols = 60).rows(
            "  mirror https://example.com/a",
            "  sha256 0123456789abcdef01234",
            "  sha512 0123456789abcdef01234",
        )
        assertEquals("https://example.com/a", t.url(0, 12))
    }

    @Test
    fun panesOfTmux() {
        val raw = javaClass.getResourceAsStream("/sessions/tmuxsplit.raw")!!.use { it.readBytes() }
        val t = TestTerm(cols = 80, rows = 24).feedBytes(raw)
        assertEquals("remote:   https://github.com/example/pro│es#usage and more text", t.line(2))
        assertEquals("ject/pull/new/feature/links-in-terminal │", t.line(3))

        val left = "https://github.com/example/project/pull/new/feature/links-in-terminal"
        assertEquals(left, t.url(2, 20))
        assertEquals(left, t.url(3, 20))
        assertEquals(listOf(Triple(2, 10, 40), Triple(3, 0, 39)), t.spans(3, 20))

        val right = "https://example.com/docs/terminal/links/detection?across=rows&inside=panes#usage"
        assertEquals(right, t.url(0, 60))
        assertEquals(right, t.url(1, 60))
        assertEquals(right, t.url(2, 42))
        assertEquals(listOf(Triple(0, 47, 80), Triple(1, 41, 80), Triple(2, 41, 49)), t.spans(1, 60))
        assertNull(t.url(2, 52))

        assertEquals("https://example.org/short", t.url(4, 50))
        assertNull(t.url(0, 40))
    }

    @Test
    fun windowsOfVim() {
        // Two windows side by side, the left one with line numbers and a long line wrapped.
        val t = TestTerm(cols = 50).rows(
            "  1 see https://example.c|plain text here",
            "    om/a/b/c/d/e/f/g/h/i/|https://example.org/r",
            "    j/k/l/m/n for more   |~",
            "  2 next line            |~",
        )
        assertEquals("https://example.com/a/b/c/d/e/f/g/h/i/j/k/l/m/n", t.url(0, 10))
        assertEquals("https://example.com/a/b/c/d/e/f/g/h/i/j/k/l/m/n", t.url(1, 10))
        assertEquals("https://example.com/a/b/c/d/e/f/g/h/i/j/k/l/m/n", t.url(2, 6))
        assertEquals("https://example.org/r", t.url(1, 30))
    }

    @Test
    fun firstLinkOfARange() {
        val t = TestTerm(cols = 30, rows = 6).rows(
            "fetch https://example.com/pack",
            "ages/tern.tar.gz done",
            "",
            "then https://example.org/b",
        )
        // The range begins inside an address.
        assertEquals("https://example.com/packages/tern.tar.gz", TerminalLinks.firstLinkIn(t.emu, 1, 3, 3, 30)?.url)
        // It begins behind one: the next address that starts in the range.
        assertEquals("https://example.org/b", TerminalLinks.firstLinkIn(t.emu, 1, 17, 3, 30)?.url)
        assertEquals("https://example.com/packages/tern.tar.gz", TerminalLinks.firstLinkIn(t.emu, 0, 0, 3, 30)?.url)
        assertNull(TerminalLinks.firstLinkIn(t.emu, 1, 17, 3, 5))
        assertNull(TerminalLinks.firstLinkIn(t.emu, 2, 0, 2, 30))
    }

    @Test
    fun textThatIsOneAddress() {
        assertEquals("https://example.com/a", TerminalLinks.addressOf("https://example.com/a"))
        assertEquals("https://example.com/a", TerminalLinks.addressOf(" https://example.com/a.\n"))
        // Copied from rows a program wrapped and indented.
        assertEquals("https://example.com/a/b/c", TerminalLinks.addressOf("https://exam\n  ple.com/a\n  /b/c"))
        assertNull(TerminalLinks.addressOf("see https://example.com/a"))
        assertNull(TerminalLinks.addressOf("https://example.com/a b"))
        assertNull(TerminalLinks.addressOf("https://"))
        assertNull(TerminalLinks.addressOf(""))
    }

    @Test
    fun linkStillOnTheScreen() {
        val t = TestTerm(cols = 20, rows = 4).feed("go https://example.com/one/two/three ok")
        val link = TerminalLinks.linkAt(t.emu, 0, 5)!!
        assertTrue(TerminalLinks.isShown(t.emu, link))
        // Two more lines push the first row into the scrollback.
        t.feed("\r\n\r\n\r\n")
        assertEquals("go https://example.c", t.history().single())
        assertFalse(TerminalLinks.isShown(t.emu, link))
        assertTrue(TerminalLinks.isShown(t.emu, link, rowShift = -1))
        // The program writes over it.
        t.feed("${CSI}1;1H${CSI}2Kgone")
        assertFalse(TerminalLinks.isShown(t.emu, link, rowShift = -1))
    }
}
