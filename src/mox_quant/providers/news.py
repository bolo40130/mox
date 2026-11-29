from __future__ import annotations

from datetime import datetime, timezone
import hashlib
import re

import feedparser
import httpx

from mox_quant.config import settings

POSITIVE = {
    "surge", "rally", "approval", "adoption", "inflow", "bullish",
    "growth", "record", "上涨", "突破",
}
NEGATIVE = {
    "crash", "hack", "lawsuit", "ban", "outflow", "bearish",
    "liquidation", "exploit", "下跌", "暴跌",
}
ASSET_PATTERNS = {
    "BTC": re.compile(r"\bBTC(?:USDT)?\b|\bBITCOIN\b", re.IGNORECASE),
    "ETH": re.compile(r"\bETH(?:USDT)?\b|\bETHEREUM\b|\bETHER\b", re.IGNORECASE),
}


def score_headline(title: str) -> float:
    """A transparent keyword baseline, not a finance-trained NLP sentiment model."""
    words = set(title.lower().replace(",", " ").replace(":", " ").split())
    positive, negative = len(words & POSITIVE), len(words & NEGATIVE)
    return 0.0 if positive + negative == 0 else (positive - negative) / (positive + negative)


def fetch_news(limit_per_feed: int = 30) -> list[dict]:
    items = []
    for feed_url in settings.news_feeds:
        try:
            response = httpx.get(
                feed_url,
                timeout=settings.http_timeout,
                headers={"User-Agent": "mox-quant/0.1"},
                follow_redirects=True,
            )
            response.raise_for_status()
            parsed = feedparser.parse(response.content)
        except httpx.HTTPError:
            continue
        for entry in parsed.entries[:limit_per_feed]:
            title = str(entry.get("title", "")).strip()
            if not title:
                continue
            stamp = entry.get("published_parsed") or entry.get("updated_parsed")
            published = datetime(*stamp[:6], tzinfo=timezone.utc).isoformat() if stamp else None
            link = str(entry.get("link", ""))
            uid = hashlib.sha256((feed_url + link + title).encode()).hexdigest()
            searchable = title + " " + str(entry.get("summary", ""))
            assets = [
                asset for asset, pattern in ASSET_PATTERNS.items()
                if pattern.search(searchable)
            ]
            items.append({
                "id": uid,
                "source_feed": feed_url,
                "title": title,
                "url": link,
                "published_at": published,
                "assets": assets,
                "sentiment_score": score_headline(title),
                "sentiment_method": "keyword_baseline",
            })
    return sorted(items, key=lambda item: item["published_at"] or "", reverse=True)
