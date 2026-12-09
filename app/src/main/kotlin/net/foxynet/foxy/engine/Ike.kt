package net.foxynet.foxy.engine

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native

internal interface IkeLib : Library {
    fun foxy_ike_open(protect: IkeProtect, openTun: IkeOpenTun, status: IkeStatus, logLevel: Int): Int
    fun foxy_ike_connect(
        server: String, host: String, username: String, password: String, psk: String,
        remoteId: String, localId: String, ikev1: Int, transport: Int,
    ): Int
    fun foxy_ike_network_changed()
    fun foxy_ike_l2tp_fd(): Int
    fun foxy_ike_stop()
}

fun interface IkeProtect : Callback { fun invoke(fd: Int): Int }
/** Lines "addr a/len", "route a/len", "dns ip", "mtu n" → the VPN interface's detached fd, or -1. */
fun interface IkeOpenTun : Callback { fun invoke(spec: String): Int }
/** 1 up, 2 failed before up, 3 down after up; text is "kind: reason". */
fun interface IkeStatus : Callback { fun invoke(code: Int, text: String) }

/**
 * IKEv2 (and L2TP's IKEv1) on strongSwan's charon + libipsec (libfoxyike.so): one connection at a time, charon
 * set up per connection and torn down on stop. The callbacks are held here so JNA's stubs stay alive.
 */
object Ike {
    private val lib: IkeLib by lazy { Native.load("foxyike", IkeLib::class.java) }
    private var held: Triple<IkeProtect, IkeOpenTun, IkeStatus>? = null

    @Synchronized fun start(
        server: String, host: String, username: String, password: String, psk: String, remoteId: String, localId: String,
        protect: IkeProtect, openTun: IkeOpenTun, status: IkeStatus, ikev1: Boolean = false, transport: Boolean = false,
    ) {
        stop()
        held = Triple(protect, openTun, status)
        if (lib.foxy_ike_open(protect, openTun, status, 1) != 0) { held = null; throw EngineException("strongSwan couldn't start") }
        lib.foxy_ike_connect(server, host, username, password, psk, remoteId, localId, if (ikev1) 1 else 0, if (transport) 1 else 0)
    }

    /** L2TP/IPsec: the socketpair end for the L2TP client, once the transport-mode SA is up; -1 otherwise. */
    @Synchronized fun l2tpFd(): Int = if (held != null) lib.foxy_ike_l2tp_fd() else -1

    @Synchronized fun networkChanged() { if (held != null) lib.foxy_ike_network_changed() }

    @Synchronized fun stop() {
        if (held == null) return
        lib.foxy_ike_stop()
        held = null
    }
}
