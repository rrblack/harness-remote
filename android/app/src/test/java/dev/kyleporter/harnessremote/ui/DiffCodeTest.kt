package dev.kyleporter.harnessremote.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import dev.kyleporter.harnessremote.net.EditedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class DiffCodeTest {

    private fun annotated(text: String, type: String = "ctx", hl: List<Pair<Int, Int>> = emptyList(), startsInBlock: Boolean = false): AnnotatedString =
        diffLineAnnotated(EditedLine(type, text, hl), startsInBlock).first

    private fun colorAt(s: AnnotatedString, index: Int): Color? =
        s.spanStyles.lastOrNull { index >= it.start && index < it.end }?.item?.color

    private fun bgAt(s: AnnotatedString, index: Int): Color? =
        s.spanStyles.lastOrNull { index >= it.start && index < it.end }?.item?.background

    private fun colorOf(s: AnnotatedString, sub: String): Color? {
        val i = s.text.indexOf(sub)
        assertTrue("substring \"$sub\" not in \"${s.text}\"", i >= 0)
        return colorAt(s, i)
    }

    // ---------------------------------------------------------------- tokenizer

    private fun tokens(text: String, startsInBlock: Boolean = false) =
        tokenizeDiffLine(text, startsInBlock).first.map { text.substring(it.start, it.end) to it.kind }

    @Test fun tokenizerSplitsIdentifiersOperatorsNumbersAndWhitespace() {
        assertEquals(
            listOf(
                "val" to DIFF_TOK_IDENT, " " to DIFF_TOK_SPACE, "x" to DIFF_TOK_IDENT,
                " " to DIFF_TOK_SPACE, "=" to DIFF_TOK_OPERATOR, " " to DIFF_TOK_SPACE,
                "1" to DIFF_TOK_NUMBER,
            ),
            tokens("val x = 1"),
        )
    }

    @Test fun tokenizerKeepsStringsWithEscapesAsOneToken() {
        val text = "val s = \"a \\\"quoted\\\" b\" // done"
        val toks = tokens(text)
        assertEquals("\"a \\\"quoted\\\" b\"" to DIFF_TOK_STRING, toks.first { it.second == DIFF_TOK_STRING })
        assertEquals("// done" to DIFF_TOK_COMMENT, toks.last())
    }

    @Test fun tokenizerHandlesTripleQuotedStringsAndCharLiterals() {
        val text = "s = \"\"\"hello \" world\"\"\" + \"x\" + 'a'"
        val strings = tokens(text).filter { it.second == DIFF_TOK_STRING }.map { it.first }
        assertEquals(listOf("\"\"\"hello \" world\"\"\"", "\"x\"", "'a'"), strings)
    }

    @Test fun tokenizerCarriesBlockCommentStateAcrossLines() {
        val (first, inBlockAfterFirst) = tokenizeDiffLine("val a = 1 /* open", false)
        assertTrue(inBlockAfterFirst)
        assertEquals("/* open", "val a = 1 /* open".substring(first.last().start, first.last().end))
        assertEquals(DIFF_TOK_COMMENT, first.last().kind)

        val (second, inBlockAfterSecond) = tokenizeDiffLine("  middle", true)
        assertTrue(inBlockAfterSecond)
        assertEquals(listOf("  middle" to DIFF_TOK_COMMENT), tokens("  middle", true))

        val (third, inBlockAfterThird) = tokenizeDiffLine("end */ val b = 2", true)
        assertFalse(inBlockAfterThird)
        assertEquals("end */" to DIFF_TOK_COMMENT, tokens("end */ val b = 2", true).first())
        assertEquals(DIFF_TOK_IDENT, third.first { "end */ val b = 2".substring(it.start, it.end) == "val" }.kind)
        assertEquals(DIFF_TOK_NUMBER, third.last().kind)
    }

    @Test fun tokenizerReadsHexDecimalExponentAndSuffixNumbers() {
        val nums = tokens("0xFF 1_000 1.5 1e10 10L").filter { it.second == DIFF_TOK_NUMBER }.map { it.first }
        assertEquals(listOf("0xFF", "1_000", "1.5", "1e10", "10L"), nums)
    }

    @Test fun tokenizerGroupsOperatorRunsAndPunctuation() {
        val ops = tokens("a -> b == c && d != e <= f + g").filter { it.second == DIFF_TOK_OPERATOR }.map { it.first }
        assertEquals(listOf("->", "==", "&&", "!=", "<=", "+"), ops)
        val punct = tokens("f(a, b.c)").filter { it.second == DIFF_TOK_PUNCT }.map { it.first }
        assertEquals(listOf("(", ",", ".", ")"), punct)
    }

    @Test fun tokenizerAllowsDollarAndUnderscoreInIdentifiers() {
        val idents = tokens("val foo_bar\$baz = 1").filter { it.second == DIFF_TOK_IDENT }.map { it.first }
        assertEquals(listOf("val", "foo_bar\$baz"), idents)
    }

    // ---------------------------------------------------------------- Bionic palette

    @Test fun keywordsArePinkRedAndOperatorsCyan() {
        val s = annotated("return tok in items = 1")
        assertEquals(DiffKeyword, colorOf(s, "return"))
        assertEquals(DiffVariable, colorOf(s, "tok"))
        assertEquals(DiffOperator, colorOf(s, "in"))
        assertEquals(DiffVariable, colorOf(s, "items"))
        assertEquals(DiffOperator, colorOf(s, "="))
    }

    @Test fun callsArePurpleTypesMagentaAndCapitalizedNonCallsAreMagenta() {
        val call = annotated("val c = Color(1)")
        assertEquals(DiffKeyword, colorOf(call, "val"))
        assertEquals(DiffFunction, colorOf(call, "Color"))
        assertEquals(DiffType, colorOf(annotated("val c = OffWhite"), "OffWhite"))
        assertEquals(DiffFunction, colorOf(annotated("fun Widget()"), "Widget"))
        assertEquals(DiffType, colorOf(annotated("class Widget"), "Widget"))
        assertEquals(DiffFunction, colorOf(annotated("foo(bar)"), "foo"))
    }

    @Test fun membersAfterDotAreVariables() {
        val s = annotated("val v = obj.field")
        assertEquals(DiffVariable, colorOf(s, "obj"))
        assertEquals(DiffVariable, colorOf(s, "field"))
    }

    @Test fun literalsAndBuiltinsUseTheirOwnColors() {
        val s = annotated("val a = true; val b = null; val c = \"hi\"; val d = 42; val e = this")
        assertEquals(DiffKeyword, colorOf(s, "val"))
        assertEquals(DiffNumber, colorOf(s, "true"))
        assertEquals(DiffConstant, colorOf(s, "null"))
        assertEquals(DiffString, colorOf(s, "\"hi\""))
        assertEquals(DiffNumber, colorOf(s, "42"))
        assertEquals(DiffBuiltin, colorOf(s, "this"))
    }

    @Test fun commentsStringsNumbersUseBionicColors() {
        val s = annotated("x = 1 // note \"not a string\"")
        assertEquals(DiffComment, colorOf(s, "// note"))
        assertEquals(DiffComment, colorOf(s, "\"not a string\""))
        assertEquals(DiffPunct, colorOf(annotated("f(x)"), "("))
        assertEquals(Color(0xFFFF678D), DiffKeyword)
        assertEquals(Color(0xFF08C0EF), DiffOperator)
        assertEquals(Color(0xFF9D6AFB), DiffFunction)
        assertEquals(Color(0xFFD568EA), DiffType)
        assertEquals(Color(0xFFFFA359), DiffVariable)
        assertEquals(Color(0xFF5ECC71), DiffString)
        assertEquals(Color(0xFF68CDF2), DiffNumber)
        assertEquals(Color(0xFFFFD452), DiffConstant)
        assertEquals(Color(0xFF737373), DiffComment)
    }

    @Test fun blockCommentStateFlowsThroughAnnotatedLines() {
        val open = diffLineAnnotated(EditedLine("ctx", "/* start"))
        assertTrue(open.second)
        assertEquals(DiffComment, colorOf(open.first, "start"))

        val mid = diffLineAnnotated(EditedLine("ctx", "still comment"), startsInBlock = true)
        assertTrue(mid.second)
        assertEquals(DiffComment, colorOf(mid.first, "still"))

        val close = diffLineAnnotated(EditedLine("ctx", "done */ val x = 1"), startsInBlock = true)
        assertFalse(close.second)
        assertEquals(DiffComment, colorOf(close.first, "done"))
        assertEquals(DiffKeyword, colorOf(close.first, "val"))
    }

    @Test fun unclosedStringsAndCommentsDoNotCrash() {
        val s = annotated("val a = \"unterminated")
        assertEquals(DiffString, colorOf(s, "\"unterminated"))
        val c = annotated("val a = 1 /* never closed")
        assertEquals(DiffComment, colorOf(c, "never"))
        assertEquals("val a = 1 /* never closed", c.text)
    }

    // ---------------------------------------------------------------- intra-line highlights

    @Test fun addLineChangedWordsGetBrighterBackgroundMergedAcrossWhitespace() {
        val text = "val a = 1"
        val s = annotated(text, type = "add", hl = listOf(0 to 3, 4 to 5))
        assertEquals(text, s.text)
        val mergeBg = DiffAddMark.copy(alpha = 0.24f)
        assertEquals(mergeBg, bgAt(s, 0))
        assertEquals(mergeBg, bgAt(s, 3)) // whitespace between changed words is part of the merged span
        assertEquals(mergeBg, bgAt(s, 4))
        assertEquals(Color.Unspecified, bgAt(s, 5)) // "=" was not changed
    }

    @Test fun delLineUsesTheRedChangedWordBackground() {
        val s = annotated("val a = 1", type = "del", hl = listOf(0 to 3))
        assertEquals(DiffDelMark.copy(alpha = 0.24f), bgAt(s, 0))
        assertEquals(Color.Unspecified, bgAt(s, 4))
    }

    @Test fun outOfRangeAndEmptyHighlightRangesAreIgnoredSafely() {
        val s = annotated("abc", type = "add", hl = listOf(10 to 20, -5 to 2, 2 to 2))
        assertEquals("abc", s.text)
        assertEquals(DiffAddMark.copy(alpha = 0.24f), bgAt(s, 0))
        assertEquals(DiffAddMark.copy(alpha = 0.24f), bgAt(s, 1))
        assertEquals(Color.Unspecified, bgAt(s, 2))
    }

    @Test fun contextLineHighlightsLeaveColorNormalAndBackgroundUnspecified() {
        val s = annotated("val a = 1")
        assertEquals(Color.Unspecified, bgAt(s, 0))
        assertEquals(DiffKeyword, colorAt(s, 0))
    }

    @Test fun everyCharacterKeepsItsTokenColor() {
        val text = "val answer = compute(\"x\", 42) // done"
        val s = annotated(text)
        assertEquals(text, s.text)
        for (i in text.indices) assertTrue("no color at $i", colorAt(s, i) != null)
    }

    // ---------------------------------------------------------------- JSON Request tab

    @Test fun highlightJsonColorsKeysValuesAndPunctuation() {
        val json = "{\n  \"name\": \"value\",\n  \"count\": 12,\n  \"ok\": true,\n  \"nul\": null\n}"
        val a = highlightJson(json)
        assertEquals(json, a.text)
        assertEquals(DiffVariable, colorOf(a, "\"name\""))
        assertEquals(DiffString, colorOf(a, "\"value\""))
        assertEquals(DiffNumber, colorOf(a, "12"))
        assertEquals(DiffNumber, colorOf(a, "true"))
        assertEquals(DiffConstant, colorOf(a, "null"))
        assertEquals(DiffPunct, colorOf(a, "{"))
        assertEquals(DiffPunct, colorOf(a, ","))
        assertEquals(DiffPunct, colorOf(a, ":"))
    }

    // ---------------------------------------------------------------- path display + small formatters

    @Test fun middleTruncateKeepsRootAndLastTwoSegmentsOfLongPaths() {
        val long = "C:\\Users\\Kyle\\Documents\\AI Projects\\Remote Access App\\android\\app\\src\\main\\file.kt"
        assertEquals("C:\\Users\\Kyle\\…\\main\\file.kt", middleTruncate(long))
        val unix = "/home/kyle/projects/remote app/android/app/file.kt"
        assertEquals("/home/kyle/…/app/file.kt", middleTruncate(unix))
        assertEquals("C:\\a\\b\\c", middleTruncate("C:\\a\\b\\c"))
        assertEquals("C:\\a\\b\\…\\d\\e", middleTruncate("C:\\a\\b\\c\\d\\e"))
        assertEquals("file.kt", middleTruncate("file.kt"))
    }

    @Test fun breakAtSeparatorsInsertsZeroWidthSpacesAfterEachSeparator() {
        assertEquals("C:\\\u200BUsers\\\u200BKyle/\u200Bapp", breakAtSeparators("C:\\Users\\Kyle/app"))
        assertEquals("plain", breakAtSeparators("plain"))
        assertEquals("", breakAtSeparators(""))
    }

    @Test fun formatElapsedSecondsAndMinutes() {
        assertEquals("0s", formatElapsed(0))
        assertEquals("59s", formatElapsed(59))
        assertEquals("1m 00s", formatElapsed(60))
        assertEquals("1m 01s", formatElapsed(61))
        assertEquals("2m 05s", formatElapsed(125))
        assertEquals("60m 00s", formatElapsed(3600))
    }

    @Test fun formatTokensConvertsCharsToRoundedTokenEstimates() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("~0 tokens", formatTokens(0))
            assertEquals("~999 tokens", formatTokens(3999))
            assertEquals("~1.0k tokens", formatTokens(4000))
            assertEquals("~1.5k tokens", formatTokens(6000))
        } finally {
            Locale.setDefault(old)
        }
    }
}
