package com.moxquant.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsApiTest {
    @Test
    fun returnsAvailableFeedWhenAnotherFeedFails() {
        val api = NewsApi { feed ->
            if (feed.contains("coindesk")) {
                listOf(headline("one", 10L))
            } else {
                throw IllegalStateException("feed unavailable")
            }
        }

        val result = api.fetchLatest()

        assertEquals(listOf("one"), result.map { it.id })
    }

    @Test
    fun failsClearlyWhenEveryFeedFails() {
        val api = NewsApi { throw IllegalStateException("offline") }

        val error = assertThrows(IllegalStateException::class.java) {
            api.fetchLatest()
        }

        assertTrue(error.message.orEmpty().contains("All configured news feeds failed"))
        assertTrue(error.message.orEmpty().contains("offline"))
    }

    @Test
    fun deduplicatesAndSortsHeadlinesFromSuccessfulFeeds() {
        val shared = headline("shared", 10L)
        val api = NewsApi { feed ->
            if (feed.contains("coindesk")) listOf(shared, headline("older", 2L))
            else listOf(shared, headline("newer", 20L))
        }

        assertEquals(listOf("newer", "shared", "older"), api.fetchLatest().map { it.id })
    }

    @Test
    fun sentimentUsesArticleDescriptionWhenTitleHasNoSignal() {
        val api = NewsApi { emptyList() }
        assertTrue(api.score("Bitcoin market update", "Institutional inflow and adoption surge") > 0.0)
        assertTrue(api.score("Bitcoin market update", "Exchange hack and liquidation") < 0.0)
        assertEquals(0.0, api.score("Bitcoin market update", "No directional event reported"), 0.0)
    }

    @Test
    fun onlyAbsoluteHttpsArticleLinksAreSafeToOpen() {
        assertTrue(isSafeNewsUrl("https://example.com/article?id=1"))
        assertFalse(isSafeNewsUrl("http://example.com/article"))
        assertFalse(isSafeNewsUrl("javascript:alert(1)"))
        assertFalse(isSafeNewsUrl("https://"))
        assertFalse(isSafeNewsUrl("//example.com/article"))
    }

    private fun headline(id: String, publishedAt: Long) = NewsHeadline(
        id = id,
        sourceFeed = "https://example.com/rss",
        title = id,
        url = "https://example.com/$id",
        publishedAt = publishedAt,
        assets = "BTC",
        sentimentScore = 0.0
    )
}
