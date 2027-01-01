package ir.onlywolf.vpn.core

/**
 * Curated MASQUE SNI names. Only the TLS ClientHello name changes;
 * Aether still dials a Cloudflare gateway and keeps the HTTP
 * authority unchanged. The list mixes names Cloudflare itself uses,
 * large Cloudflare-fronted services, and popular Iranian sites whose
 * names are commonly allowed through DPI. "Healthy" can only be
 * proven on the user's own network, so connect-time rotation still
 * real-traffic tests names in order and remembers the winner.
 */
object SniCatalog {
    data class Entry(val domain: String, val groupFa: String, val groupEn: String)

    val entries: List<Entry> = listOf(
        // Proven / recommended first (chatgpt.com is the documented
        // MASQUE H2 workaround; consumer-masque is WARP's own name).
        Entry("chatgpt.com", "پیشنهادی", "Recommended"),
        Entry("consumer-masque.cloudflareclient.com", "پیشنهادی", "Recommended"),
        Entry("www.cloudflare.com", "پیشنهادی", "Recommended"),
        Entry("cloudflareaccess.com", "پیشنهادی", "Recommended"),
        Entry("speed.cloudflare.com", "پیشنهادی", "Recommended"),
        Entry("www.chatgpt.com", "پیشنهادی", "Recommended"),
        Entry("chat.openai.com", "پیشنهادی", "Recommended"),
        Entry("warp.cloudflare.com", "پیشنهادی", "Recommended"),
        // Cloudflare / large services
        Entry("one.one.one.one", "کلادفلر", "Cloudflare"),
        Entry("cdnjs.cloudflare.com", "کلادفلر", "Cloudflare"),
        Entry("ajax.cloudflare.com", "کلادفلر", "Cloudflare"),
        Entry("api.cloudflare.com", "کلادفلر", "Cloudflare"),
        Entry("dash.cloudflare.com", "کلادفلر", "Cloudflare"),
        Entry("discord.com", "جهانی", "Global"),
        Entry("gateway.discord.gg", "جهانی", "Global"),
        Entry("github.com", "جهانی", "Global"),
        Entry("api.github.com", "جهانی", "Global"),
        Entry("gitlab.com", "جهانی", "Global"),
        Entry("npmjs.com", "جهانی", "Global"),
        Entry("registry.npmjs.org", "جهانی", "Global"),
        Entry("pypi.org", "جهانی", "Global"),
        Entry("files.pythonhosted.org", "جهانی", "Global"),
        Entry("chess.com", "جهانی", "Global"),
        Entry("grok.com", "جهانی", "Global"),
        Entry("www.speedtest.net", "جهانی", "Global"),
        Entry("zoom.us", "جهانی", "Global"),
        Entry("www.udemy.com", "جهانی", "Global"),
        Entry("www.canva.com", "جهانی", "Global"),
        // Popular Iranian names, commonly DPI-allowed
        Entry("www.tgju.org", "ایرانی", "Iranian"),
        Entry("www.digikala.com", "ایرانی", "Iranian"),
        Entry("www.aparat.com", "ایرانی", "Iranian"),
        Entry("snapp.ir", "ایرانی", "Iranian"),
        Entry("divar.ir", "ایرانی", "Iranian"),
        Entry("www.namava.ir", "ایرانی", "Iranian"),
        Entry("www.filimo.com", "ایرانی", "Iranian"),
        Entry("www.varzesh3.com", "ایرانی", "Iranian"),
        Entry("www.isna.ir", "ایرانی", "Iranian"),
        Entry("www.mehrnews.com", "ایرانی", "Iranian"),
        Entry("www.shahrekhabar.com", "ایرانی", "Iranian"),
        Entry("www.balad.ir", "ایرانی", "Iranian"),
    )

    val domains: List<String> get() = entries.map { it.domain }

    private val domainRegex =
        Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

    fun isValid(raw: String): Boolean {
        val v = raw.trim().lowercase()
        return v.isNotEmpty() && v.length <= 253 && domainRegex.matches(v)
    }

    /** Parse a stored comma/space list, keeping ONLY valid names. */
    fun parse(raw: String): List<String> = raw
        .split(',', ';', '\n', ' ', '\t')
        .map { it.trim().lowercase() }
        .filter { isValid(it) }
        .distinct()
        .take(64)

    /** chatgpt.com is the default/first SNI (Omid); user picks next. */
    fun pool(userRaw: String): List<String> =
        (listOf("chatgpt.com") + parse(userRaw) + domains).distinct().take(64)
}
