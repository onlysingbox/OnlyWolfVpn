package ir.onlywolf.vpn.core

/**
 * Expanded Cloudflare WARP endpoint seed ranges for Iran.
 *
 * Official ingress: MASQUE 162.159.197.0/24 (UDP 443, fallback
 * 4443/8443/8095), consumer WARP 162.159.192.0/24, WireGuard
 * 162.159.193.0/24 (2408/500/1701/4500). MASQUE also answers on
 * 162.159.198.1/.2 and neighbouring anycast blocks; when specific
 * IPs are filtered in Iran, other addresses in these ranges often
 * stay open, so scans rotate across all of them instead of a few
 * pinned seeds.
 */
object MasqueEndpoints {
    /** MASQUE anycast blocks, .1/.2 of each. */
    val masqueHosts: List<String> =
        (192..199).flatMap { listOf("162.159.$it.1", "162.159.$it.2") } +
            (96..99).flatMap { listOf("188.114.$it.1", "188.114.$it.2") }

    val masquePorts = listOf(443, 4443, 8443, 8095, 500, 1701, 4500)

    /** Rotated seed endpoints: proven blocks first, then the rest. */
    fun masqueSeeds(count: Int = 24): List<String> {
        val priority = listOf(
            "162.159.198.1", "162.159.198.2", "162.159.197.1",
            "162.159.199.1", "162.159.192.1", "188.114.98.1",
            "188.114.99.1", "188.114.97.1", "188.114.96.1",
        )
        val hosts = (priority + masqueHosts).distinct()
        val seeds = mutableListOf<String>()
        var round = 0
        while (seeds.size < count) {
            val port = masquePorts[round % masquePorts.size]
            for (h in hosts) {
                if (seeds.size >= count) break
                // First round all on 443, later rounds fallback ports.
                seeds.add("$h:${if (round == 0) 443 else port}")
            }
            round++
        }
        return seeds.distinct()
    }

    val wireGuardPorts = listOf(
        2408, 443, 53, 123, 500, 1701, 4500, 854, 859, 864, 878, 880,
        890, 891, 894, 903, 908, 928, 934, 939, 942, 943, 945, 946,
        955, 968, 987, 988, 1002, 1010, 1014, 1018, 1070, 1074, 1180,
        1387, 1843, 2371, 2506, 3138, 3476, 3581, 3854, 4177, 4198,
        4233, 5765, 5956, 7103, 7152, 7156, 7281, 7559, 8319, 8742,
        8854, 8886)

    /**
     * WireGuard seed endpoints across all WARP ranges
     * (162.159.192-199, 188.114.96-99) rotating open ports, so a
     * filtered IP/port in Iran rotates to open neighbours.
     */
    fun wireGuardSeeds(count: Int = 24): List<String> {
        val priority = listOf(
            "162.159.192.1:443", "188.114.96.1:53", "188.114.97.1:123",
            "162.159.193.1:2408", "162.159.195.1:2408",
            "188.114.98.1:500", "188.114.99.1:1701",
            "162.159.194.1:4500", "162.159.196.1:854",
        )
        val hosts = masqueHosts
        val seeds = priority.toMutableList()
        var i = 0
        while (seeds.size < count) {
            val host = hosts[i % hosts.size]
            val port = wireGuardPorts[(i / hosts.size + i) % wireGuardPorts.size]
            val seed = "$host:$port"
            if (seed !in seeds) seeds.add(seed)
            i++
        }
        return seeds.take(count)
    }
}
