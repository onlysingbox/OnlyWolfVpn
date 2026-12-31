package ir.onlywolf.vpn

import ir.onlywolf.vpn.core.MasqueEndpoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MasqueEndpointsTest {
    @Test
    fun masqueSeedsAreNarrowAndProvenFirst() {
        val seeds = MasqueEndpoints.masqueSeeds(8)
        assertEquals(8, seeds.size)
        assertEquals("162.159.198.1:443", seeds[0])
        assertTrue(seeds.all { MasqueEndpoints.isProvenMasquePeer(it) })
    }

    @Test
    fun expandedRangePeersAreNotProven() {
        assertFalse(MasqueEndpoints.isProvenMasquePeer("162.159.194.1:4500"))
        assertFalse(MasqueEndpoints.isProvenMasquePeer("188.114.96.2:443"))
        assertFalse(MasqueEndpoints.isProvenWireGuardPeer("162.159.196.1:854"))
        assertTrue(MasqueEndpoints.isProvenMasquePeer("162.159.199.1:8095"))
        assertTrue(MasqueEndpoints.isProvenWireGuardPeer("188.114.99.210:1180"))
    }

    @Test
    fun wireGuardSeedsAreNarrow() {
        val seeds = MasqueEndpoints.wireGuardSeeds(8)
        assertEquals(8, seeds.size)
        assertTrue(seeds.all { MasqueEndpoints.isProvenWireGuardPeer(it) })
    }
}
