package com.moxquant.app.data

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class NewsHeadline(
    val id: String,
    val sourceFeed: String,
    val title: String,
    val url: String,
    val publishedAt: Long,
    val assets: String,
    val sentimentScore: Double
)

class NewsApi {
    private val feeds = listOf(
        "https://www.coindesk.com/arc/outboundfeeds/rss/",
        "https://cointelegraph.com/rss"
    )
    private val positive = setOf("surge", "rally", "approval", "adoption", "inflow", "bullish", "growth", "record", "上涨", "突破")
    private val negative = setOf("crash", "hack", "lawsuit", "ban", "outflow", "bearish", "liquidation", "exploit", "下跌", "暴跌")

    fun fetchLatest(): List<NewsHeadline> {
        val all = ArrayList<NewsHeadline>()
        feeds.forEach { feed ->
            runCatching { parseFeed(feed) }.onSuccess { all.addAll(it) }
        }
        return all.distinctBy { it.id }.sortedByDescending { it.publishedAt }
    }

    private fun parseFeed(feed: String): List<NewsHeadline> {
        val connection = URL(feed).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("User-Agent", "MOX-Quant-Android/0.1")
        connection.setRequestProperty("Accept", "application/rss+xml, application/xml, text/xml")
        try {
            connection.inputStream.use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, null)
                val items = ArrayList<NewsHeadline>()
                var inItem = false
                var tag = ""
                var title = ""
                var link = ""
                var date = ""
                var description = ""
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT && items.size < 40) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            tag = parser.name.lowercase(Locale.US)
                            if (tag == "item" || tag == "entry") {
                                inItem = true
                                title = ""; link = ""; date = ""; description = ""
                            } else if (inItem && tag == "link" && link.isBlank()) {
                                link = parser.getAttributeValue(null, "href") ?: ""
                            }
                        }
                        XmlPullParser.TEXT -> if (inItem) {
                            when (tag) {
                                "title" -> title += parser.text
                                "link" -> link += parser.text
                                "pubdate", "published", "updated" -> date += parser.text
                                "description", "summary" -> description += parser.text
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val endTag = parser.name.lowercase(Locale.US)
                            if (endTag == "item" || endTag == "entry") {
                                val cleanTitle = title.replace(Regex("<[^>]+>"), "").trim()
                                if (cleanTitle.isNotBlank()) {
                                    val searchable = (cleanTitle + " " + description).uppercase(Locale.US)
                                    val assets = listOf("BTC", "BITCOIN", "ETH", "ETHEREUM", "ETHER")
                                        .filter { token ->
                                            Regex("(^|[^A-Z])" + token + "([^A-Z]|$)").containsMatchIn(searchable)
                                        }.map {
                                            when (it) {
                                                "BITCOIN" -> "BTC"
                                                "ETHEREUM", "ETHER" -> "ETH"
                                                else -> it
                                            }
                                        }.distinct().joinToString(",")
                                    val sentiment = score(cleanTitle)
                                    val linkValue = link.trim()
                                    val stableId = sha256(feed + linkValue + cleanTitle)
                                    items.add(NewsHeadline(
                                        stableId, feed, cleanTitle, linkValue,
                                        parseDate(date), assets, sentiment
                                    ))
                                }
                                inItem = false
                            }
                            tag = ""
                        }
                    }
                    event = parser.next()
                }
                return items
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun score(title: String): Double {
        val tokens = Regex("[\\p{L}]+").findAll(title.lowercase(Locale.ROOT)).map { it.value }.toSet()
        val p = tokens.count { it in positive }
        val n = tokens.count { it in negative }
        return if (p + n == 0) 0.0 else (p - n).toDouble() / (p + n)
    }

    private fun parseDate(value: String): Long {
        val formats = listOf(
            "EEE, dd MMM yyyy HH:mm:ss z",
            "EEE, dd MMM yyyy HH:mm z",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (format in formats) {
            runCatching {
                val parser = SimpleDateFormat(format, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                return parser.parse(value.trim())?.time ?: 0L
            }
        }
        return 0L
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
