// Copyright (C) 2026 luftaquila
// SPDX-License-Identifier: GPL-3.0-only
// Additional terms under GPL section 7 apply; see NOTICE.

package io.github.luftaquila.tern.terminal

/** Cells [startCol, endCol) of [row] (a row as for [TerminalEmulator.getRow]) that show part of a link. */
class LinkSpan(val row: Int, val startCol: Int, val endCol: Int)

/**
 * A web address on the screen and the cells that show it from top to bottom. [url] is written in
 * those cells, or with [isHyperlink] it is the target a program gave them (OSC 8) and they may
 * show any text.
 */
class TerminalLink(val url: String, val spans: List<LinkSpan>, val isHyperlink: Boolean = false)

/**
 * Finds web addresses (http and https) on the screen of a [TerminalEmulator]: the targets of
 * hyperlinks ([TerminalRow.getHyperlink]) and, in cells without one, addresses in the text.
 *
 * A hyperlink covers the cells with its target in the touched row and in the rows right above and
 * below that hold it too.
 *
 * An address may run over several rows. Rows the terminal wrapped itself ([TerminalRow.isWrapped])
 * are one line. Programs that wrap their own text (a pane of tmux or vim, a table cell, an
 * indented paragraph) leave no such mark, so a row also continues on the next one when its text
 * runs up to the right edge of its region and the next row goes on with address characters. A
 * region is the part of a row between two vertical lines (pane borders, table lines, a quote bar)
 * or the edges of the screen, and a row only continues inside the same region.
 *
 * An address that ends exactly at that edge reads the same as one that goes on, so the first
 * word of the next row may be taken for its end. Where the next row is indented, only a program
 * laying out paragraphs wrapped the text, and those cut a word only when it is longer than a
 * row: a shorter one is not joined there.
 */
object TerminalLinks {
    /** Rows of one address looked at above and below the touched row. */
    private const val MAX_ROWS = 64

    /** Stands for a cell that holds anything but a blank or a plain ASCII character. */
    private const val OTHER = '\u0000'

    private const val ADDRESS_CHARS = "-._~:/?#[]@!$&'()*+,;=%"
    private val ADDRESS = Regex("https?://[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]+", RegexOption.IGNORE_CASE)
    private val SCHEMES = arrayOf("https://", "http://")

    /** The link shown in the cell at ([row], [col]), [row] as for [TerminalEmulator.getRow]. */
    fun linkAt(em: TerminalEmulator, row: Int, col: Int): TerminalLink? {
        if (row < -em.historySize || row >= em.rows) return null
        val line = em.getRow(row)
        if (col < 0 || col >= line.columns) return null
        line.getHyperlink(col)?.let { return hyperlinkAt(em, row, it) }
        if (!isAddressChar(cellChar(line, col))) return null

        var left = col
        while (left > 0 && !isVerticalLine(em, row, left - 1)) left--
        var right = col + 1
        while (right < line.columns && !isVerticalLine(em, row, right)) right++

        // The rows of the logical line around the touched row, each with the cells that count.
        val pieces = ArrayDeque<Piece>()
        val touched = Piece(row, left, right)
        pieces.add(touched)
        var top = row
        while (row - top < MAX_ROWS && top > -em.historySize) {
            val join = joinOf(em, top - 1, left, right) ?: break
            pieces.first().from = join.lowerFrom
            pieces.addFirst(Piece(top - 1, left, join.upperTo))
            top--
        }
        var bottom = row
        while (bottom - row < MAX_ROWS && bottom < em.rows - 1) {
            val join = joinOf(em, bottom, left, right) ?: break
            pieces.last().to = join.upperTo
            pieces.addLast(Piece(bottom + 1, join.lowerFrom, right))
            bottom++
        }
        if (col < touched.from || col >= touched.to) return null

        val text = StringBuilder()
        for (p in pieces) {
            p.offset = text.length
            val r = em.getRow(p.row)
            for (c in p.from until p.to) text.append(cellChar(r, c))
        }
        val at = touched.offset + col - touched.from
        for (m in ADDRESS.findAll(text)) {
            val start = m.range.first
            if (start > at) break
            val end = addressEnd(text, start, m.range.last + 1)
            if (end <= at) continue
            val spans = ArrayList<LinkSpan>()
            for (p in pieces) {
                val from = maxOf(start, p.offset)
                val to = minOf(end, p.offset + p.to - p.from)
                if (from < to) spans += LinkSpan(p.row, p.from + from - p.offset, p.from + to - p.offset)
            }
            return TerminalLink(text.substring(start, end), spans)
        }
        return null
    }

    /**
     * The link under the first cell of a range of cells, or else the first link that begins inside
     * the range. The range runs from ([startRow], [startCol]) to ([endRow], [endCol]) exclusive,
     * row by row like a text selection. With [written] only links whose cells show their address
     * ([showsAddress]) count.
     */
    fun firstLinkIn(
        em: TerminalEmulator,
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        written: Boolean = false,
    ): TerminalLink? {
        val first = maxOf(startRow, -em.historySize)
        val last = minOf(endRow, em.rows - 1)
        if (first > last) return null
        val firstCol = if (first == startRow) startCol.coerceAtLeast(0) else 0
        fun linkOf(row: Int, col: Int): TerminalLink? =
            linkAt(em, row, col)?.takeIf { !written || !it.isHyperlink || showsAddress(em, it) }
        linkOf(first, firstCol)?.let { return it }
        for (row in first..last) {
            val line = em.getRow(row)
            val from = if (row == first) firstCol else 0
            val to = if (row == endRow) minOf(endCol, line.columns) else line.columns
            var c = from
            while (c < to) {
                val target = line.getHyperlink(c)
                if (target != null) {
                    linkOf(row, c)?.let { return it }
                    // The rest of this link's cells in the row give the same answer.
                    while (c < to && line.getHyperlink(c) == target) c++
                    continue
                }
                if (startsAddress(line, c, line.columns)) linkOf(row, c)?.let { return it }
                c++
            }
        }
        return null
    }

    /**
     * [text] as a web address when it is one and nothing else. Line breaks inside it, with the
     * blanks around them, are dropped: an address copied from several rows of a program that
     * wraps its own text.
     */
    fun addressOf(text: String): String? {
        val joined = text.lineSequence().joinToString("") { it.trim() }
        if (!ADDRESS.matches(joined)) return null
        val end = addressEnd(joined, 0, joined.length)
        return if (end > 0) joined.substring(0, end) else null
    }

    /** Whether the cells of [link], each row moved down by [rowShift], are still its cells. */
    fun isShown(em: TerminalEmulator, link: TerminalLink, rowShift: Int = 0): Boolean {
        if (!link.isHyperlink) return showsAddress(em, link, rowShift)
        for (s in link.spans) {
            val row = s.row + rowShift
            if (row < -em.historySize || row >= em.rows) return false
            val line = em.getRow(row)
            if (s.endCol > line.columns) return false
            for (c in s.startCol until s.endCol) if (line.getHyperlink(c) != link.url) return false
        }
        return true
    }

    /** Whether the text in the cells of [link], each row moved down by [rowShift], is its address. */
    fun showsAddress(em: TerminalEmulator, link: TerminalLink, rowShift: Int = 0): Boolean {
        var i = 0
        for (s in link.spans) {
            val row = s.row + rowShift
            if (row < -em.historySize || row >= em.rows) return false
            val line = em.getRow(row)
            if (s.endCol > line.columns) return false
            for (c in s.startCol until s.endCol) {
                if (i >= link.url.length || cellChar(line, c) != link.url[i]) return false
                i++
            }
        }
        return i == link.url.length
    }

    /** Whether [target] of a hyperlink is a web address: http or https and printable ASCII only. */
    internal fun isWebAddress(target: String): Boolean {
        val scheme = SCHEMES.firstOrNull { target.startsWith(it, ignoreCase = true) } ?: return false
        return target.length > scheme.length && target.all { it in '!'..'~' }
    }

    private fun hyperlinkAt(em: TerminalEmulator, row: Int, target: String): TerminalLink {
        var top = row
        while (row - top < MAX_ROWS && top > -em.historySize && hasHyperlink(em.getRow(top - 1), target)) top--
        var bottom = row
        while (bottom - row < MAX_ROWS && bottom < em.rows - 1 && hasHyperlink(em.getRow(bottom + 1), target)) bottom++
        val spans = ArrayList<LinkSpan>()
        for (r in top..bottom) {
            val line = em.getRow(r)
            var c = 0
            while (c < line.columns) {
                if (line.getHyperlink(c) != target) {
                    c++
                    continue
                }
                val start = c
                while (c < line.columns && line.getHyperlink(c) == target) c++
                spans += LinkSpan(r, start, c)
            }
        }
        return TerminalLink(target, spans, isHyperlink = true)
    }

    private fun hasHyperlink(line: TerminalRow, target: String): Boolean {
        for (c in 0 until line.columns) if (line.getHyperlink(c) == target) return true
        return false
    }

    // ---- rows that belong together ---------------------------------------------------------

    /** The cells [from, to) of a row that are part of the logical line; [offset] is their place in its text. */
    private class Piece(val row: Int, var from: Int, var to: Int) {
        var offset = 0
    }

    /** Where a row stops ([upperTo], exclusive) and the next one goes on ([lowerFrom]). */
    private class Join(val upperTo: Int, val lowerFrom: Int)

    /**
     * How the text of row [upper] between the columns [left] and [right] goes on in the row below
     * it, or null when the row below is not its continuation.
     */
    private fun joinOf(em: TerminalEmulator, upper: Int, left: Int, right: Int): Join? {
        val a = em.getRow(upper)
        val b = em.getRow(upper + 1)
        if (right > a.columns || right > b.columns) return null
        if (left == 0 && right == a.columns && a.isWrapped) return Join(right, 0)

        if (!isRegion(em, upper, left, right) || !isRegion(em, upper + 1, left, right)) return null
        val aEnd = lastText(a, left, right)
        val bStart = firstText(b, left, right)
        if (aEnd < 0 || bStart < 0) return null
        if (!isAddressChar(cellChar(a, aEnd)) || !isAddressChar(cellChar(b, bStart))) return null
        // A row that begins with an address of its own does not continue the one above it.
        if (startsAddress(b, bStart, right)) return null

        val margin = right - 1 - aEnd
        val atEdge = when {
            // The text fills the region.
            margin == 0 -> true
            // A box with the same blank space on both sides of its text.
            right < a.columns && margin == bStart - left -> true
            // Any other right margin: one of the two rows is a single run of address characters
            // that ends in the same column, as only text cut at a fixed width does.
            else -> endsRunAt(b, bStart, right, aEnd) || continuesRunAt(em, upper, left, right, aEnd)
        }
        if (!atEdge) return null
        // An indented row continues a word only when the word did not fit on a row of its own.
        if (bStart > left) {
            var before = 0
            while (aEnd - before >= left && cellChar(a, aEnd - before) != ' ') before++
            var after = 0
            while (bStart + after < right && cellChar(b, bStart + after) != ' ') after++
            if (before + after <= aEnd + 1 - bStart) return null
        }
        return Join(aEnd + 1, bStart)
    }

    /** Whether the text of [line] in [from, to) is one run of address characters from [start] to [end]. */
    private fun endsRunAt(line: TerminalRow, start: Int, to: Int, end: Int): Boolean {
        if (lastText(line, start, to) != end) return false
        for (c in start..end) if (!isAddressChar(cellChar(line, c))) return false
        return true
    }

    /** Whether [row] is such a run to [end] that itself continues a row ending in the same column. */
    private fun continuesRunAt(em: TerminalEmulator, row: Int, left: Int, right: Int, end: Int): Boolean {
        if (row - 1 < -em.historySize) return false
        val line = em.getRow(row)
        val start = firstText(line, left, right)
        if (start < 0 || !endsRunAt(line, start, right, end) || startsAddress(line, start, right)) return false
        val above = em.getRow(row - 1)
        if (right > above.columns || !isRegion(em, row - 1, left, right)) return false
        return lastText(above, left, right) == end && isAddressChar(cellChar(above, end))
    }

    /** Whether [left, right) of [row] is a whole region: lines or screen edges at both ends, none inside. */
    private fun isRegion(em: TerminalEmulator, row: Int, left: Int, right: Int): Boolean {
        val columns = em.getRow(row).columns
        if (left > 0 && !isVerticalLine(em, row, left - 1)) return false
        if (right < columns && !isVerticalLine(em, row, right)) return false
        for (c in left until right) if (isVerticalLine(em, row, c)) return false
        return true
    }

    /**
     * Whether the cell is part of a vertical line: a line character with another one right above
     * or below it. A lone `|` in a command is not one.
     */
    private fun isVerticalLine(em: TerminalEmulator, row: Int, col: Int): Boolean =
        isLineChar(em, row, col) && (isLineChar(em, row - 1, col) || isLineChar(em, row + 1, col))

    /** Box drawing and block elements, and the `|` that vim and plain-text tables draw lines with. */
    private fun isLineChar(em: TerminalEmulator, row: Int, col: Int): Boolean {
        if (row < -em.historySize || row >= em.rows) return false
        val line = em.getRow(row)
        if (col >= line.columns) return false
        val cp = line.getCodePoint(col)
        return cp == '|'.code || cp in 0x2500..0x259F
    }

    // ---- cells -------------------------------------------------------------------------------

    private fun cellChar(line: TerminalRow, col: Int): Char {
        val cp = line.getCodePoint(col)
        return when {
            cp == 0 || cp == ' '.code -> ' '
            cp in 0x21..0x7E && line.getCombining(col) == null -> cp.toChar()
            else -> OTHER
        }
    }

    private fun isAddressChar(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || (ch != OTHER && ADDRESS_CHARS.indexOf(ch) >= 0)

    /** The first cell of [line] in [from, to) that is not blank, or -1. */
    private fun firstText(line: TerminalRow, from: Int, to: Int): Int {
        for (c in from until to) if (cellChar(line, c) != ' ') return c
        return -1
    }

    /** The last cell of [line] in [from, to) that is not blank, or -1. */
    private fun lastText(line: TerminalRow, from: Int, to: Int): Int {
        for (c in to - 1 downTo from) if (cellChar(line, c) != ' ') return c
        return -1
    }

    /** Whether the cells of [line] from [col] spell the start of an address before [to]. */
    private fun startsAddress(line: TerminalRow, col: Int, to: Int): Boolean {
        val first = line.getCodePoint(col)
        if (first != 'h'.code && first != 'H'.code) return false
        return SCHEMES.any { scheme ->
            col + scheme.length <= to && scheme.indices.all { cellChar(line, col + it).equals(scheme[it], ignoreCase = true) }
        }
    }

    /**
     * Where the address matched in [text] from [start] to [end] really ends: punctuation of the
     * sentence around it and a closing bracket without its opening one are not part of it.
     * Returns [start] when nothing follows the scheme.
     */
    private fun addressEnd(text: CharSequence, start: Int, end: Int): Int {
        var e = end
        while (e > start) {
            val drop = when (text[e - 1]) {
                '.', ',', ';', ':', '!', '?', '\'', '*' -> true
                ')' -> count(text, start, e, ')') > count(text, start, e, '(')
                ']' -> count(text, start, e, ']') > count(text, start, e, '[')
                else -> false
            }
            if (!drop) break
            e--
        }
        val host = text.indexOf("://", start) + 3
        return if (e > host) e else start
    }

    private fun count(text: CharSequence, start: Int, end: Int, ch: Char): Int {
        var n = 0
        for (i in start until end) if (text[i] == ch) n++
        return n
    }
}
