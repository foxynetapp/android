package net.foxynet.foxy.app

import kotlinx.coroutines.CoroutineScope
import net.foxynet.foxy.logged
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import uniffi.foxy.FoxyCore
import java.security.SecureRandom

/** Where a USUB login (§10) stands, as the Add sheet's login step draws it. */
sealed interface LoginUi {
    data object Idle : LoginUi
    data object Checking : LoginUi
    /** Shown before the browser opens: the host in full (ASCII, `xn--` for a lookalike) and the link's key. */
    data class Confirm(val host: String, val fingerprint: String?) : LoginUi
    data object Waiting : LoginUi
    data object Finishing : LoginUi
    data class Done(val group: Long) : LoginUi
    /** [message] is a catalog id (`usub-login-timeout`) or core's plain-English reason. */
    data class Failed(val message: String) : LoginUi
}

/**
 * The login around core's `login_*` steps: core keeps the flow (one at a time); this runs the requests and the
 * 10-minute wait for the browser. It lives in the store, not the sheet: the callback can come back while the
 * sheet is closed.
 */
class LoginFlow(private val core: FoxyCore, private val importer: Importer, private val io: CoroutineScope) {
    private val _state = MutableStateFlow<LoginUi>(LoginUi.Idle)
    val state: StateFlow<LoginUi> = _state.asStateFlow()
    private var wait: Job? = null
    private var name = ""
    private var again: Long? = null
    private var input = ""

    /** The last start was "Log in again": a retry keeps its subscription (and needs no address). */
    val loggingInAgain: Boolean get() = again != null

    /** Busy steps don't take a new start: core would replace the login in progress. */
    val busy: Boolean get() = _state.value.let { it is LoginUi.Checking || it is LoginUi.Waiting || it is LoginUi.Finishing }

    /** Step 1-2: `input` is an address, a login URL or a `usub://login` link; `again` the subscription to log in again. */
    fun start(input: String, again: Long? = null, groupName: String = "") {
        if (busy) return
        this.again = again
        this.input = input
        name = groupName
        _state.value = LoginUi.Checking
        io.launch {
            _state.value = runCatching {
                val r = importer.run(json.parseToJsonElement(core.loginRequest(input.trim(), again)).jsonObject)
                val p = json.parseToJsonElement(core.loginMetadata(r.status.toUShort(), r.headersJson, r.body)).jsonObject
                LoginUi.Confirm(p["host"]!!.jsonPrimitive.content, p["key_fingerprint"]?.jsonPrimitive?.contentOrNull)
            }.logged("login", "start").getOrElse { LoginUi.Failed(reason(it)) }
        }
    }

    /** Try again with what the last start had (the same subscription for "Log in again"). */
    fun retry() = start(input, again, name)

    /** Step 3: the page to open in the browser (null when the flow is gone); starts the 10-minute wait. */
    fun authorize(label: String): String? {
        val host = (_state.value as? LoginUi.Confirm)?.host ?: return null
        if (again == null) name = label.trim().ifEmpty { host }
        val random = ByteArray(64).also { SecureRandom().nextBytes(it) }
        val url = runCatching { core.loginAuthorize(Usub.CLIENT_ID, Usub.REDIRECT, random, label.trim()) }.logged("login", "authorize")
            .getOrElse { _state.value = LoginUi.Failed(reason(it)); return null }
        _state.value = LoginUi.Waiting
        wait?.cancel()
        wait = io.launch { delay(Usub.WAIT_MS); if (_state.value == LoginUi.Waiting) _state.value = LoginUi.Failed("usub-login-timeout") }
        return url
    }

    /** Step 4-6: the browser came back to `net.foxynet.foxy:/oauth/callback`. Ignored unless a login is waiting. */
    fun callback(url: String) {
        if (_state.value != LoginUi.Waiting) return
        io.launch {
            // core drops a callback for another request (state, issuer) and keeps the login waiting for the right one
            val tokenReq = runCatching { core.loginCallback(url) }.logged("login", "callback").getOrElse { e ->
                // Limitation: core's reason says "ignored" for a mismatched callback; use a typed error if core adds one
                if ("ignored" !in reason(e)) { wait?.cancel(); _state.value = LoginUi.Failed(reason(e)) }
                return@launch
            }
            wait?.cancel()
            _state.value = LoginUi.Finishing
            var transport: Throwable? = null
            _state.value = runCatching {
                val token = importer.run(json.parseToJsonElement(tokenReq).jsonObject)
                val now = System.currentTimeMillis() / 1000
                val firstReq = json.parseToJsonElement(core.loginToken(token.status.toUShort(), token.headersJson, token.body, now)).jsonObject
                // a failed first fetch still goes to core, which then arms the revocation of this new login
                val first = runCatching { importer.run(firstReq) }.getOrElse { transport = it; Fetched(0, emptyList(), ByteArray(0)) }
                val id = core.loginFinish(name, first.status.toUShort(), first.headersJson, first.body, System.currentTimeMillis() / 1000)
                runCatching { importer.fetchLogos(id) }.logged("login", "logos")
                LoginUi.Done(id)
            }.logged("login", "finish").getOrElse { e ->
                // the provider counts a login whose first fetch failed: revoke it, once, best effort
                runCatching { (json.parseToJsonElement(core.loginAbortRequest()) as? JsonObject)?.let { importer.run(it) } }.logged("login", "abort")
                LoginUi.Failed(reason(transport ?: e))
            }
        }
    }

    fun cancel() {
        wait?.cancel()
        _state.value = LoginUi.Idle
    }

    /** Back to the address step (after Done or Failed). */
    fun reset() { if (!busy) { _state.value = LoginUi.Idle; again = null } }

    private fun reason(e: Throwable) = (e as? uniffi.foxy.FoxyException.Core)?.detail ?: e.message ?: e.javaClass.simpleName
}
