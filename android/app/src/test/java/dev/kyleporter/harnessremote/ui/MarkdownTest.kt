package dev.kyleporter.harnessremote.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {

    private fun spansOn(s: AnnotatedString, sub: String) =
        s.text.indexOf(sub).let { start ->
            s.spanStyles.filter { it.start == start && it.end == start + sub.length }.map { it.item }
        }

    // ---------------------------------------------------------------- inlineMarkdown

    @Test fun plainTextPassesThroughUnchanged() {
        val a = inlineMarkdown("hello world")
        assertEquals("hello world", a.text)
        assertTrue(a.spanStyles.isEmpty())
    }

    @Test fun boldMarkersAreRemovedAndBold() {
        val a = inlineMarkdown("say **bold** now")
        assertEquals("say bold now", a.text)
        assertTrue(spansOn(a, "bold").any { it.fontWeight == FontWeight.Bold })
        val b = inlineMarkdown("__also bold__")
        assertEquals("also bold", b.text)
        assertTrue(spansOn(b, "also bold").any { it.fontWeight == FontWeight.Bold })
    }

    @Test fun italicMarkersAreRemovedButSnakeCaseIsNot() {
        val a = inlineMarkdown("an *italic* word")
        assertEquals("an italic word", a.text)
        assertTrue(spansOn(a, "italic").any { it.fontStyle == FontStyle.Italic })
        val b = inlineMarkdown("snake_case_name stays")
        assertEquals("snake_case_name stays", b.text)
        assertTrue(b.spanStyles.isEmpty())
    }

    @Test fun inlineCodeUsesMonoBackgroundAndCustomColor() {
        val a = inlineMarkdown("run `code` now", codeColor = Color.Yellow)
        assertEquals("run code now", a.text)
        val style = spansOn(a, "code").single()
        assertEquals(Color(0xFF222222), style.background)
        assertEquals(Color.Yellow, style.color)
        assertNotNull(style.fontFamily)
    }

    @Test fun codeContentIsNotParsedAsMarkdown() {
        val a = inlineMarkdown("`**not bold**`")
        assertEquals("**not bold**", a.text)
        assertFalse(spansOn(a, "**not bold**").any { it.fontWeight == FontWeight.Bold })
    }

    @Test fun strikethroughMarkersAreRemoved() {
        val a = inlineMarkdown("~~gone~~")
        assertEquals("gone", a.text)
        assertTrue(spansOn(a, "gone").any { it.textDecoration == TextDecoration.LineThrough })
    }

    @Test fun markdownLinkIsStyledRedUnderlinedAndKeepsText() {
        val a = inlineMarkdown("see [docs](https://example.com/page) now")
        assertEquals("see docs now", a.text)
        val style = spansOn(a, "docs").single()
        assertEquals(Red, style.color)
        assertEquals(TextDecoration.Underline, style.textDecoration)
    }

    @Test fun markdownLinkWithCallbackBecomesALinkAnnotation() {
        val got = mutableListOf<String>()
        val a = inlineMarkdown("see [docs](https://example.com/page)", onLink = { got += it })
        assertEquals("see docs", a.text)
        assertTrue(a.getLinkAnnotations(0, a.length).isNotEmpty())
        assertTrue(got.isEmpty()) // callbacks only fire on tap
    }

    @Test fun bareUrlsAreStyledAndTrailingPunctuationStaysPlain() {
        val a = inlineMarkdown("go to https://example.com/a.")
        assertEquals("go to https://example.com/a.", a.text)
        val urlSpan = a.spanStyles.first { it.item.color == Red }
        assertEquals("https://example.com/a", a.text.substring(urlSpan.start, urlSpan.end))
        assertTrue(urlSpan.item.textDecoration == TextDecoration.Underline)
    }

    @Test fun wwwUrlsAreStyledAndLinkAnnotationsAreCreated() {
        val a = inlineMarkdown("visit www.example.com now", onLink = {})
        assertEquals("visit www.example.com now", a.text)
        assertTrue(a.getLinkAnnotations(0, a.length).isNotEmpty())
    }

    @Test fun escapedMarkersStayLiteral() {
        val a = inlineMarkdown("\\*not italic\\*")
        assertEquals("*not italic*", a.text)
        assertTrue(a.spanStyles.isEmpty())
    }

    @Test fun unmatchedMarkersAreLeftAlone() {
        assertEquals("**unclosed", inlineMarkdown("**unclosed").text)
        assertEquals("`unclosed", inlineMarkdown("`unclosed").text)
        assertEquals("~~unclosed", inlineMarkdown("~~unclosed").text)
    }

    // ---------------------------------------------------------------- media url guards

    @Test fun placeholderMediaIdsAreRejected() {
        assertTrue(looksLikePlaceholderMediaId("bionic-attached://id.png"))
        assertTrue(looksLikePlaceholderMediaId("bionic-attached://abc.png")) // stem shorter than 6
        assertTrue(looksLikePlaceholderMediaId("bionic-attached://example.mp4"))
        assertTrue(looksLikePlaceholderMediaId("bionic-attached://placeholder.webp"))
        assertTrue(looksLikePlaceholderMediaId("bionic-attached://foo.png"))
        assertFalse(looksLikePlaceholderMediaId("bionic-attached://abc123def.png"))
        assertFalse(looksLikePlaceholderMediaId("bionic-attached://1234567890.png?w=100"))
        assertFalse(looksLikePlaceholderMediaId("bionic-attached://abcdef/preview.png"))
        assertFalse(looksLikePlaceholderMediaId("https://example.com/x.png"))
    }

    @Test fun realMediaUrlCheckRejectsQuotedPlaceholders() {
        assertFalse(looksLikeRealMediaUrl(""))
        assertFalse(looksLikeRealMediaUrl("..."))
        assertFalse(looksLikeRealMediaUrl("<id>.png"))
        assertFalse(looksLikeRealMediaUrl("file…png"))
        assertFalse(looksLikeRealMediaUrl("bionic-attached://id.png"))
        assertTrue(looksLikeRealMediaUrl("C:\\images\\r003.jpg"))
        assertTrue(looksLikeRealMediaUrl("https://example.com/pic.webp"))
    }

    @Test fun dimensionSuffixOnlyStrippedAfterMediaExtensions() {
        assertEquals("C:\\images\\r003.jpg", stripDimensionSuffix("C:\\images\\r003.jpg (540x1212)"))
        assertEquals("C:\\images\\r003.jpg", stripDimensionSuffix("C:\\images\\r003.jpg (540×1212)"))
        assertEquals("clip.mp4", stripDimensionSuffix("clip.mp4 (1280x720)"))
        assertEquals("photo (1920x1080).jpg", stripDimensionSuffix("photo (1920x1080).jpg"))
        assertEquals("notes.txt (1x2)", stripDimensionSuffix("notes.txt (1x2)"))
    }

    @Test fun viewedLiftMatchesBasenameOfLocalPathsOnly() {
        assertTrue(isViewedLift("r003.jpg", "C:\\Users\\Kyle\\img\\r003.jpg"))
        assertTrue(isViewedLift("R003.JPG", "C:\\Users\\Kyle\\img\\r003.jpg"))
        assertTrue(isViewedLift("r003.jpg", "C:\\Users\\Kyle\\img\\r003.jpg?w=100"))
        assertTrue(isViewedLift("r003.jpg", "file:///C:/Users/Kyle/img/r003.jpg"))
        assertFalse(isViewedLift("a photo", "C:\\Users\\Kyle\\img\\r003.jpg"))
        assertFalse(isViewedLift("r003.jpg", "img/r003.jpg"))
        assertFalse(isViewedLift("r003.jpg", "https://example.com/img/r003.jpg"))
    }

    // ---------------------------------------------------------------- tables

    @Test fun tableCellsSplitsRowsAndUnescapesPipes() {
        assertEquals(listOf("a", "b"), tableCells("a | b"))
        assertEquals(listOf("a", "b"), tableCells("| a | b |"))
        assertEquals(listOf("a", "b | c"), tableCells("| a | b \\| c |"))
        assertEquals(listOf("a"), tableCells("| a |"))
        assertEquals(emptyList<String>(), tableCells("|"))
        assertNull(tableCells("no pipes"))
    }

    @Test fun delimiterRowRequiresDashesInEveryCell() {
        assertTrue(isDelimiterRow(listOf("---", ":---:", ":--")))
        assertTrue(isDelimiterRow(listOf("---", "--:")))
        assertFalse(isDelimiterRow(emptyList()))
        assertFalse(isDelimiterRow(listOf("---", "x")))
        assertFalse(isDelimiterRow(listOf("", "---")))
    }
}
