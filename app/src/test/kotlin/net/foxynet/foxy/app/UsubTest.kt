package net.foxynet.foxy.app

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsubTest {
    private val now = 1_800_000_000L

    // the shape core's `groups()` writes for a USUB login subscription (serde defaults, tokens blanked)
    private val sub = """{"url":"https://sub.example.com/s/x","meta":{"upload":1000000000,"download":2000000000,"total":10000000000,
        "expire":1800864000,"plan":"Pro","state":"Limited","state_message":"Top up","renew_url":"https://my.example.com/renew",
        "web_page_url":"javascript:alert(1)","support_url":"https://support.example.com","connected_devices":2,"allowed_devices":3},
        "usub":{"id":"s","pinned_keys":["OLD"],"pending_keys":["NEW"],"moved_from":["https://old.example.com/s",${now - 86_400}]},
        "login":{"access_token":"","logged_out":true}}"""

    @Test fun subscriptionView() {
        val v = Usub.view(json.parseToJsonElement(sub).jsonObject, now, { "fp($it)" }, JsonNull)!!
        assertEquals("sub.example.com", v.host)
        assertTrue(v.login && v.loggedOut)
        assertEquals(listOf("fp(OLD)"), v.pinned)
        assertEquals(listOf("fp(NEW)"), v.pending)
        assertEquals("https://old.example.com/s", v.movedFrom)
        assertEquals("Limited", v.state)
        assertEquals(3_000_000_000L, v.usedBytes)
        assertEquals(2, v.devicesUsed)
        assertEquals("https://my.example.com/renew", v.renewUrl)
        assertNull("only https links open", v.panelUrl)
        assertNull(v.announcement)
    }

    @Test fun moveUndoEndsAfter30Days() {
        val v = Usub.view(json.parseToJsonElement(sub).jsonObject, now + 31 * 86_400L, { it }, null)!!
        assertNull(v.movedFrom)
    }

    @Test fun legacySubscriptionHasNoView() {
        assertNull(Usub.view(json.parseToJsonElement("""{"url":"https://a.example","meta":{}}""").jsonObject, now, { it }, null))
    }

    @Test fun providerStatusShowsForLegacyToo() {
        // a legacy subscription the provider answered 402 with a problem body: a view with only the notice
        val legacy = """{"url":"https://a.example/s","meta":{},"http":{"answer":"Expired","stopped":false,
            "problem":{"title":"Plan ended","detail":"","url":"https://a.example/renew"}}}"""
        val v = Usub.view(json.parseToJsonElement(legacy).jsonObject, now, { it }, null)!!
        assertEquals(ProviderStatus("expired", "Plan ended", null, "https://a.example/renew", false), v.status)
        // rate limits and network errors aren't notices
        val quiet = """{"url":"https://a.example/s","meta":{},"http":{"answer":"RateLimited"}}"""
        assertNull(Usub.view(json.parseToJsonElement(quiet).jsonObject, now, { it }, null))
        val gone = """{"url":"https://a.example/s","meta":{},"http":{"answer":"Gone","stopped":true,"problem":null}}"""
        assertTrue(Usub.status(json.parseToJsonElement(gone).jsonObject)!!.stopped)
    }

    @Test fun logoBytes() {
        val bytes = Usub.logo(json.parseToJsonElement("""{"mime":"image/png","bytes":[137,80,78,71,255]}"""))!!
        assertEquals(listOf(-119, 80, 78, 71, -1), bytes.map { it.toInt() })
        assertNull(Usub.logo(JsonNull))
    }

    @Test fun announcementButtonsAreHttpsOnly() {
        val a = Usub.announcement(json.parseToJsonElement(
            """{"id":"a1","level":"Critical","title":"Down","text":"Maintenance","buttons":[["Status","https://status.example.com"],["Bad","http://x"]]}"""))!!
        assertEquals("Critical", a.level)
        assertEquals(listOf("Status" to "https://status.example.com"), a.buttons)
    }

    @Test fun pastedTextThatMeansLogin() {
        assertTrue(Usub.isLogin("https://panel.example.com/.well-known/oauth-authorization-server", null))
        assertTrue(Usub.isLogin("usub://login?url=x", json.parseToJsonElement("""{"url":"https://p.example","login":true}""").jsonObject))
        assertFalse(Usub.isLogin("https://sub.example.com/s/abc", null))
        assertTrue(Usub.looksLikeHost("vpn.example.com:8443"))
        assertFalse(Usub.looksLikeHost("1.2.3.4"))
        assertFalse(Usub.looksLikeHost("vless://x@y"))
        assertEquals("a.example", Usub.host("https://u@a.example:8443/p?q"))
    }

    @Test fun serverDisplayAndBalancer() {
        val s = json.decodeFromString<Server>("""{"id":1,"group":2,"name":"B","protocol":"balancer","inert":false,
            "data":[1,"{\"strategy\":\"FAILOVER\",\"member_ids\":[\"a\",\"b\",\"c\"]}"],
            "display":{"tags":["streaming"],"entry_country":"IR","traffic_multiplier":2.0,"status":"Maintenance","unusable":null}}""")
        assertEquals(3, Usub.members(s))
        assertEquals("IR", s.display.entryCountry)
        assertEquals(listOf("streaming"), s.display.tags)
        assertEquals("Maintenance", s.display.status)
    }
}
