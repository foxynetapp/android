package net.foxynet.foxy.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LogTailTest {
    @Test fun readsEveryLineAcrossARotation() {
        val dir = Files.createTempDirectory("log").toFile()
        val prev = File(dir, "foxy.log.1")
        val cur = File(dir, "foxy.log")
        prev.writeText("a\n")
        cur.writeText("b\nc")
        var rotations = 0
        val tail = LogTail({ listOf(prev, cur) }, { rotations })
        assertEquals(listOf("a", "b"), tail.read()) // "c" isn't a complete line yet
        cur.appendText("\nd\n")
        // rotated: the current file (c, d, e) becomes the previous one; f goes to a new current file
        cur.appendText("e\n")
        prev.delete() // Windows' rename doesn't replace
        cur.renameTo(prev)
        cur.writeText("f\n")
        rotations++
        assertEquals(listOf("c", "d", "e", "f"), tail.read())
        assertEquals(emptyList<String>(), tail.read())
        dir.deleteRecursively()
    }
}
