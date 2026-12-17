package net.foxynet.foxy.app

import org.junit.Assert.assertEquals
import org.junit.Test

class AppStateTest {
    private val orig = Server(1, 2, name = "X", protocol = "vless")
    private val copy = Server(3, 1, name = "X (copy)", protocol = "vless")
    private val state = AppState(servers = mapOf(1L to listOf(copy), 2L to listOf(orig)), selected = copy)

    /** A copy saved while connected is selected, but the session keeps showing the server it runs on. */
    @Test
    fun shownIsTheLiveServer() {
        assertEquals(orig, state.copy(session = Session(Conn.Connected(1, null))).shown)
        assertEquals(orig, state.copy(session = Session(Conn.Connecting(1))).shown)
        assertEquals(copy, state.copy(session = Session(Conn.Error("x", null))).shown)
        assertEquals(copy, state.shown)
    }
}
