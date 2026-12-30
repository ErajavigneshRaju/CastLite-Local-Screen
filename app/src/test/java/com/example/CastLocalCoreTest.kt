package com.example

import com.example.model.NetworkKind
import com.example.model.TvProtocol
import com.example.network.DiscoveryBeacon
import com.example.network.MjpegServer
import com.example.network.NetworkUtils
import com.example.network.TvDiscoveryScanner
import com.example.network.TvInviteChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastLocalCoreTest {

    @Test
    fun `classifyInterface prioritizes hotspot and wifi`() {
        val (swlanKind, swlanPrio) = NetworkUtils.classifyInterface("swlan0", "192.168.43.1")
        val (wifiKind, wifiPrio) = NetworkUtils.classifyInterface("wlan0", "192.168.1.42")
        assertEquals(NetworkKind.HOTSPOT, swlanKind)
        assertEquals(NetworkKind.WIFI, wifiKind)
        assertTrue(swlanPrio < wifiPrio)
    }

    @Test
    fun `shouldIgnoreInterface filters loopback and cellular`() {
        assertTrue(NetworkUtils.shouldIgnoreInterface("lo"))
        assertTrue(NetworkUtils.shouldIgnoreInterface("rmnet_data0"))
        assertTrue(NetworkUtils.shouldIgnoreInterface("tun0"))
        assertFalse(NetworkUtils.shouldIgnoreInterface("wlan0"))
        assertFalse(NetworkUtils.shouldIgnoreInterface("swlan0"))
    }

    @Test
    fun `normalizeStreamUrl allows only local private addresses`() {
        assertEquals(
            "http://192.168.1.25:8080/stream.mjpg",
            NetworkUtils.normalizeStreamUrl("192.168.1.25")
        )
        assertEquals(
            "http://192.168.43.1:8081/stream.mjpg?pin=4821",
            NetworkUtils.normalizeStreamUrl("http://192.168.43.1:8081/?pin=4821")
        )
        assertNull(NetworkUtils.normalizeStreamUrl("https://evil.example.com/stream.mjpg"))
        assertNull(NetworkUtils.normalizeStreamUrl("http://8.8.8.8:8080/"))
        assertNull(NetworkUtils.normalizeStreamUrl("   "))
    }

    @Test
    fun `parseRequest extracts method path and query`() {
        val parsed = MjpegServer.parseRequest("GET /stream.mjpg?pin=1234 HTTP/1.1")
        assertEquals("GET", parsed.method)
        assertEquals("/stream.mjpg", parsed.path)
        assertEquals("pin=1234", parsed.rawQuery)
    }

    @Test
    fun `pin verification and session cookie checks work in constant time`() {
        val pin = MjpegServer.generatePin()
        assertEquals(4, pin.length)
        assertTrue(pin.all { it.isDigit() })
        assertTrue(MjpegServer.constantTimeEquals(pin, pin))
        assertFalse(MjpegServer.constantTimeEquals(pin, "0000".takeIf { it != pin } ?: "9999"))
        assertTrue(MjpegServer.isSessionCookieValid("foo=bar; castlocal_session=abc123", "abc123"))
        assertFalse(MjpegServer.isSessionCookieValid("castlocal_session=wrong", "abc123"))
    }

    @Test
    fun `discovery beacon advertises pinRequired flag without leaking pin`() {
        val payload = DiscoveryBeacon.buildPayload("Samsung Galaxy A14", 8080, "720p", pinRequired = true)
        val host = DiscoveryBeacon.parsePayload(payload, "192.168.1.15", 1000L)
        assertNotNull(host)
        assertEquals("Samsung Galaxy A14", host!!.deviceName)
        assertEquals(8080, host.port)
        assertEquals("720p", host.resolutionLabel)
        assertTrue(host.pinRequired)
        assertEquals("http://192.168.1.15:8080/stream.mjpg", host.streamUrl)
    }

    @Test
    fun `tv beacon and direct invite payloads round trip cleanly`() {
        val tvRaw = TvInviteChannel.buildTvBeacon("Sony Bravia 4K", 45456)
        val tv = TvInviteChannel.parseTvBeacon(tvRaw, "192.168.1.77", 5000L)
        assertNotNull(tv)
        assertEquals("Sony Bravia 4K", tv!!.name)
        assertEquals(TvProtocol.COMPANION_TV, tv.protocol)
        assertTrue(tv.supportsQuickInvite)

        val inviteRaw = TvInviteChannel.buildInvitePayload("Galaxy A14", 8080, "4821")
        val invite = TvInviteChannel.parseInvitePayload(inviteRaw, "192.168.1.12")
        assertNotNull(invite)
        assertEquals("Galaxy A14", invite!!.senderName)
        assertEquals("http://192.168.1.12:8080/stream.mjpg?pin=4821", invite.streamUrl)
    }

    @Test
    fun `ssdp headers and upnp xml friendlyName parse cleanly`() {
        val ssdp = "HTTP/1.1 200 OK\r\nST: urn:dial-multiscreen-org:service:dial:1\r\nLocation: http://192.168.1.90:52323/dmr.xml\r\n\r\n"
        val headers = TvDiscoveryScanner.parseSsdpHeaders(ssdp)
        assertEquals("http://192.168.1.90:52323/dmr.xml", headers["location"])

        val xml = "<device><friendlyName>Sony KD-55X</friendlyName><manufacturer>Sony</manufacturer></device>"
        assertEquals("Sony KD-55X", TvDiscoveryScanner.extractXmlTag(xml, "friendlyName"))
        assertEquals("Sony", TvDiscoveryScanner.extractXmlTag(xml, "manufacturer"))
    }

    @Test
    fun `subnet prefix extraction and ssdp header naming work`() {
        assertEquals("192.168.1", TvDiscoveryScanner.extractIpv4SubnetPrefix("192.168.1.42"))
        assertNull(TvDiscoveryScanner.extractIpv4SubnetPrefix("not-an-ip"))
        assertEquals(
            "Sony Bravia TV (192.168.1.50)",
            TvDiscoveryScanner.guessTvNameFromHeaders("linux/3.10 sony bravia dial/1.7", "192.168.1.50")
        )
    }
}
