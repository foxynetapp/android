package net.foxynet.foxy.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class StringsTest {
    private val cat = "# c\na = A { \$n }\n    .x = AX\nm = { \$count ->\n    [one] { \$count } match\n   *[other] { \$count } matches\n}\nb = B\n"

    @Test fun attributesFollowTheirMessage() {
        val got = Strings.lines(cat).toMap()
        assertEquals("A { \$n }", got["a"])
        assertEquals("AX", got["a.x"])
        assertEquals("B", got["b"])
    }

    @Test fun pluralSelects() {
        val s = Strings("en", Strings.lines(cat).toMap())
        assertEquals("1 match", s.t("m", "count" to "1"))
        assertEquals("0 matches", s.t("m", "count" to "0"))
        assertEquals("A 3", s.t("a", "n" to "3"))
        assertEquals("one", Strings.plural("fa", "۱"))
        assertEquals("one", Strings.plural("fa", "0"))
        assertEquals("other", Strings.plural("en", "1.0"))
        assertEquals("missing-id", s.t("missing-id"))
    }
}
