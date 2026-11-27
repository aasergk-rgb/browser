package com.kumo.browser

import android.net.Uri

/** Removes tracking parameters (utm_*, fbclid, gclid …) from URLs. */
object UrlCleaner {
    private val exact = setOf(
        "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "ysclid", "twclid", "ttclid",
        "li_fat_id", "igshid", "igsh", "mc_cid", "mc_eid", "_hsenc", "_hsmi", "mkt_tok", "ref_src", "ref_url",
        "spm", "vero_id", "vero_conv", "wickedid", "oly_anon_id", "oly_enc_id", "s_cid", "ncid", "_openstat",
        "__twitter_impression", "rb_clickid", "irclickid", "epik", "srsltid", "trk", "trkCampaign", "sc_campaign",
        "cmpid", "ito", "_ga", "_gl", "si", "feature",
    )
    private val prefixes = listOf("utm_", "pk_", "piwik_", "mtm_", "hsa_", "__hs", "vgo_", "oly_")

    fun clean(url: String): String {
        val u = try { Uri.parse(url) } catch (e: Exception) { return url }
        if (u.scheme != "http" && u.scheme != "https" || u.encodedQuery.isNullOrEmpty()) return url
        val host = u.host ?: ""
        val names = u.queryParameterNames
        val drop = names.filter { n ->
            val l = n.lowercase()
            // "si" / "feature" are only trackers on YouTube share links
            if ((l == "si" || l == "feature") && !host.contains("youtu")) return@filter false
            l in exact || prefixes.any { l.startsWith(it) }
        }
        if (drop.isEmpty()) return url
        val kept = u.encodedQuery!!.split('&').filter { part ->
            val name = Uri.decode(part.substringBefore('='))
            name !in drop
        }
        return u.buildUpon().encodedQuery(kept.joinToString("&").ifEmpty { null }).build().toString()
    }
}
