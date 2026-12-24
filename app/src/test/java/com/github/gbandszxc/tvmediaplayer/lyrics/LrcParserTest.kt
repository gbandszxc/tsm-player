package com.github.gbandszxc.tvmediaplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcParserTest {

    @Test
    fun `parses offset tag`() {
        val content = """
            [offset:+500]
            [00:01.00]a
        """.trimIndent()

        val timeline = LrcParser.parseTimeline(content)

        assertEquals(500, timeline.offsetMs)
        assertEquals(1000, timeline.lines.first().timestampMs)
    }

    @Test
    fun `parses long audio timestamps with three digit minutes`() {
        val content = """
            [00:07.66]前辈
            [148:55.87]多听几次被治愈
        """.trimIndent()

        val timeline = LrcParser.parseTimeline(content)

        assertEquals(2, timeline.lines.size)
        assertEquals(7_660L, timeline.lines[0].timestampMs)
        assertEquals("前辈", timeline.lines[0].text)
        assertEquals((148 * 60 + 55) * 1000L + 870L, timeline.lines[1].timestampMs)
        assertEquals("多听几次被治愈", timeline.lines[1].text)
    }

    @Test
    fun `finds current line with binary search`() {
        val lines = listOf(
            LyricLine(1000, "a"),
            LyricLine(2000, "b"),
            LyricLine(3000, "c")
        )

        assertEquals(-1, LrcParser.findCurrentLineIndex(lines, 500))
        assertEquals(1, LrcParser.findCurrentLineIndex(lines, 2500))
        assertEquals(2, LrcParser.findCurrentLineIndex(lines, 3500))
    }
}

