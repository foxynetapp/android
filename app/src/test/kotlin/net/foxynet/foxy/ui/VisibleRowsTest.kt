package net.foxynet.foxy.ui

import net.foxynet.foxy.app.Display
import net.foxynet.foxy.app.Latency
import net.foxynet.foxy.app.Server
import org.junit.Assert.assertEquals
import org.junit.Test

class VisibleRowsTest {
    private val rows = listOf(
        Server(1, 1, name = "b", protocol = "vless", country = "DE"),
        Server(2, 1, name = "A", protocol = "wireguard", country = "TR"),
        Server(3, 1, name = "c", protocol = "vless", country = "TR"),
        Server(4, 1, name = "d", protocol = "vless", country = null),
    )
    private val lat = mapOf(1L to Latency(300, "RealDelay"), 2L to Latency(null, "RealDelay"), 3L to Latency(80, "TcpConnect"))
    private fun ids(proto: String = "", cc: String = "", sort: String = "provider") = visibleRows(rows, proto, cc, sort, lat).map { it.id }

    @Test fun filters() {
        assertEquals(listOf(1L, 3L, 4L), ids(proto = "vless"))
        assertEquals(listOf(3L), ids(proto = "vless", cc = "TR"))
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test fun untestedAndFailedSortLastBothWays() {
        assertEquals(listOf(3L, 1L, 2L, 4L), ids(sort = "lat-up"))
        assertEquals(listOf(1L, 3L, 2L, 4L), ids(sort = "lat-down"))
    }

    @Test fun namesIgnoreCase() {
        assertEquals(listOf(2L, 1L, 3L, 4L), ids(sort = "name-up"))
        assertEquals(listOf(4L, 3L, 1L, 2L), ids(sort = "name-down"))
    }

    @Test fun loadLowToHighWithoutLoadLast() {
        val withLoad = listOf(
            Server(1, 1, name = "a", protocol = "vless", display = Display(load = 73)),
            Server(2, 1, name = "b", protocol = "vless"),
            Server(3, 1, name = "c", protocol = "vless", display = Display(load = 0)),
        )
        assertEquals(listOf(3L, 1L, 2L), visibleRows(withLoad, "", "", "load-up", emptyMap()).map { it.id })
    }
}
