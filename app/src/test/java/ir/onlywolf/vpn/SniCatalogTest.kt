package ir.onlywolf.vpn

import ir.onlywolf.vpn.core.SniCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SniCatalogTest {
    @Test fun catalogIsCuratedAndUnique() {
        assertTrue(SniCatalog.domains.size >= 30)
        assertEquals(SniCatalog.domains.size, SniCatalog.domains.distinct().size)
        assertTrue("chatgpt.com" in SniCatalog.domains)
        assertTrue(SniCatalog.domains.all { SniCatalog.isValid(it) })
    }

    @Test fun parseKeepsOnlyValidNames() {
        assertEquals(
            listOf("chatgpt.com", "www.tgju.org"),
            SniCatalog.parse("chatgpt.com, not a domain!, www.tgju.org"),
        )
        assertEquals(emptyList<String>(), SniCatalog.parse(""))
    }

    @Test fun chatgptIsDefaultFirstInPool() {
        assertEquals("chatgpt.com", SniCatalog.pool("www.cloudflare.com").first())
        assertEquals("chatgpt.com", SniCatalog.pool("").first())
        assertTrue("www.digikala.com" in SniCatalog.pool("www.digikala.com"))
    }
}
