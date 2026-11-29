from __future__ import annotations

from datetime import datetime, timezone
import hashlib

import feedparser

from mox_quant.config import settings

POSITIVE = {"surge", "rally", "approval", "adoption", "inflow", "bullish", "growth", "record", "上涨", "突破"}
NEGATIVE = {"crash", "hack", "lawsuit", "ban", "outflow", "bearish", "liquidation", "exploit", "下跌", "暴跌"}


def score_headline(title: str) -> float:
    """A transparent keyword baseline, not a finance-trained NLP sentiment model."""
    words = set(title.lower().replace(",", " ").replace(":", " ").split())
    pos, neg = len(words & POSITIVE), len(words & NEGATIVE)
    return 0.0 if pos + neg == 0 else (pos - neg) / (pos + neg)


def fetch_news(limit_per_feed: int = 30) -> list[dict]:
    items = []
    for feed_url in settings.news_feeds:
        parsed = feedparser.parse(feed_url)
        for entry in parsed.entries[:limit_per_feed]:
            title = str(entry.get("title", "")).strip()
            if not title:
                continue
            stamp = entry.get("published_parsed") or entry.get("updated_parsed")
            published = datetime(*stamp[:6], tzinfo=timezone.utc).isoformat() if stamp else None
            link = str(entry.get("link", ""))
            uid = hashlib.sha256((feed_url + link + title).encode()).hexdigest()
            searchable = (title + " " + str(entry.get("summary", ""))).upper()
            assets = [s for s in ("BTC", "ETH") if s in searchable]
            items.append({
                "id": uid, "source_feed": feed_url, "title": title, "url": link,
                "published_at": published, "assets": assets,
                "sentiment_score": score_headline(title), "sentiment_method": "keyword_baseline",
            })
    return sorted(items, key=lambda x: x["published_at"] or "", reverse=True)
