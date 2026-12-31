package ir.onlywolf.vpn.core

/**
 * Narrow, proven Cloudflare WARP endpoint seeds.
 *
 * Regression note (build 132-137): expanding seeds across
 * 162.159.192-199 / 188.114.96-99 with many fallback ports made
 * scans force peers on addresses that do not answer MASQUE, so
 * every attempt burned its full timeout and Aether stopped
 * connecting on every network. Back to the small proven set from
 * the working builds: MASQUE anycast 162.159.197/198/199 first
 * (199.1:8095 and 198.2:443 seen in Omid's logs), WireGuard on
 * the classic WARP seeds/ports (1180 validated in his log).
 * Aether's own balanced scan stays the primary finder; these
 * seeds are only short fallbacks.
 */
object MasqueEndpoints {
    val masqueHosts = listOf(
        "162.159.198.1", "162.159.198.2",
        "162.159.197.1", "162.159.199.1", "162.159.192.1",
    )

    val masquePorts = listOf(443, 8095, 4443, 8443)

    /** Proven MASQUE seeds, best first. */
    fun masqueSeeds(count: Int = 8): List<String> = listOf(
        "162.159.198.1:443", "162.159.198.2:443",
        "162.159.197.1:443", "162.159.199.1:8095",
        "162.159.199.1:443", "162.159.198.1:8095",
        "162.159.197.1:4443", "162.159.198.2:8443",
    ).take(count)

    val wireGuardHosts = listOf(
        "162.159.192.1", "162.159.193.1", "162.159.195.1",
        "188.114.96.1", "188.114.97.1", "188.114.98.1",
        "188.114.99.1", "188.114.99.210",
    )

    val wireGuardPorts = listOf(2408, 500, 1701, 4500, 443, 53, 123, 1180)

    /** Proven WireGuard seeds, best first. */
    fun wireGuardSeeds(count: Int = 8): List<String> = listOf(
        "162.159.192.1:2408", "162.159.193.1:2408",
        "162.159.192.1:443", "188.114.96.1:53",
        "188.114.97.1:123", "188.114.98.1:500",
        "188.114.99.1:1701", "188.114.97.1:4500",
    ).take(count)

    /** True if a saved peer is in the narrow proven set. Saved
     *  peers from the expanded-range builds are poisoned (dead
     *  forced peers) and must be dropped so Aether scans fresh. */
    fun isProvenMasquePeer(peer: String): Boolean =
        peer.substringBeforeLast(':') in masqueHosts

    fun isProvenWireGuardPeer(peer: String): Boolean =
        peer.substringBeforeLast(':') in wireGuardHosts
}
