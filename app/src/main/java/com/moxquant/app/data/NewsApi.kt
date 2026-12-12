package com.moxquant.app.data

import android.util.Xml
import android.text.Html
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.URI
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
    val sentimentScore: Double,
    val description: String = ""
)

class NewsApi(
    private val feedLoader: ((String) -> List<NewsHeadline>)? = null
) {
    private val feeds = listOf(
        "https://www.coindesk.com/arc/outboundfeeds/rss/",
        "https://cointelegraph.com/rss"
    )
    private val positive = setOf("surge", "rally", "approval", "adoption", "inflow", "bullish", "growth", "record", "上涨", "突破")
    private val negative = setOf("crash", "hack", "lawsuit", "ban", "outflow", "bearish", "liquidation", "exploit", "下跌", "暴跌")

    fun fetchLatest(): List<NewsHeadline> {
        val all = ArrayList<NewsHeadline>()
        val failures = ArrayList<Exception>()
        var successfulFeeds = 0
        feeds.forEach { feed ->
            try {
                all.addAll(feedLoader?.invoke(feed) ?: parseFeed(feed))
                successfulFeeds++
            } catch (error: Exception) {
                failures.add(error)
            }
        }
        if (successfulFeeds == 0) {
            throw IllegalStateException(
                "All configured news feeds failed: " +
                    failures.joinToString("; ") { it.message ?: it.javaClass.simpleName },
                failures.firstOrNull()
            )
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
                        XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (inItem) {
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
                                val cleanTitle = cleanHtml(title)
                                val cleanDescription = cleanHtml(description).take(2_000)
                                if (cleanTitle.isNotBlank()) {
                                    val searchable = (cleanTitle + " " + cleanDescription).uppercase(Locale.US)
                                    val assets = listOf("BTCUSDT", "BTC", "BITCOIN", "ETHUSDT", "ETH", "ETHEREUM", "ETHER")
                                        .filter { token ->
                                            Regex("(^|[^A-Z])" + token + "([^A-Z]|$)").containsMatchIn(searchable)
                                        }.map {
                                            if (it.startsWith("BTC")) "BTC" else "ETH"
                                        }.distinct().joinToString(",")
                                    val sentiment = score(cleanTitle, cleanDescription)
                                    val linkValue = link.trim()
                                    val stableId = sha256(feed + linkValue + cleanTitle)
                                    items.add(NewsHeadline(
                                        stableId, feed, cleanTitle, linkValue,
                                        parseDate(date), assets, sentiment, cleanDescription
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

    internal fun score(title: String, description: String = ""): Double {
        val titleTokens = Regex("[\\p{L}]+").findAll(title.lowercase(Locale.ROOT)).map { it.value }.toList()
        val bodyTokens = Regex("[\\p{L}]+").findAll(description.lowercase(Locale.ROOT)).map { it.value }.toList()
        val p = titleTokens.count { it in positive } * 2 + bodyTokens.count { it in positive }
        val n = titleTokens.count { it in negative } * 2 + bodyTokens.count { it in negative }
        return if (p + n == 0) 0.0 else (p - n).toDouble() / (p + n)
    }

    private fun cleanHtml(value: String): String = Html.fromHtml(
        value.replace(Regex("<script[\\s\\S]*?</script>|<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " "),
        Html.FROM_HTML_MODE_COMPACT
    ).toString().replace(Regex("\\s+"), " ").trim()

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


/** Only allow absolute HTTPS article links with a real host. */
fun isSafeNewsUrl(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
}.getOrDefault(false)
