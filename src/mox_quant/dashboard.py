from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone

import pandas as pd
import plotly.graph_objects as go
import streamlit as st
from plotly.subplots import make_subplots

from mox_quant.backtest import simulate_directional_strategy
from mox_quant.cli import _enrich, _path, _store
from mox_quant.config import settings
from mox_quant.data_quality import inspect_candles
from mox_quant.forecast_history import (
    evaluate_pending_forecasts, forecast_performance, record_forecast,
)
from mox_quant.modeling import predict_latest, train_model
from mox_quant.providers.binance import BinanceFuturesClient
from mox_quant.providers.news import fetch_news
from mox_quant.refresh import refresh_context

st.set_page_config(
    page_title="MOX | Perpetual Market Intelligence",
    page_icon="◈",
    layout="wide",
    initial_sidebar_state="expanded",
)

st.markdown("""
<style>
:root { color-scheme: dark; }
.stApp { background: #0b0e11; color: #eaecef; }
[data-testid="stHeader"] { background: rgba(11,14,17,.92); }
[data-testid="stSidebar"] { background: #11161c; border-right: 1px solid #252a31; }
.block-container { padding-top: 1.15rem; padding-bottom: 2rem; max-width: 1680px; }
h1,h2,h3 { letter-spacing: -.025em; }
h1 { font-size: 1.75rem !important; }
h2 { font-size: 1.22rem !important; }
h3 { font-size: 1rem !important; }
[data-testid="stMetric"] {
  background: #151a21; border: 1px solid #252a31; border-radius: 10px;
  padding: 13px 15px; min-height: 92px;
}
[data-testid="stMetricLabel"] { color: #848e9c !important; }
[data-testid="stMetricValue"] { color: #eaecef !important; font-size: 1.35rem; }
[data-testid="stMetricDelta"] { font-size: .82rem; }
.stButton > button {
  border-radius: 8px; border: 1px solid #303841; background: #1e2329;
  color: #eaecef; min-height: 2.55rem; font-weight: 600;
}
.stButton > button[kind="primary"] {
  background: #f0b90b; border-color: #f0b90b; color: #11161c;
}
.stTabs [data-baseweb="tab-list"] { gap: 7px; border-bottom: 1px solid #252a31; }
.stTabs [data-baseweb="tab"] { background: transparent; padding: 11px 16px; }
.stTabs [aria-selected="true"] { color: #f0b90b !important; }
[data-testid="stDataFrame"] { border: 1px solid #252a31; border-radius: 8px; }
.mox-brand { color: #f0b90b; font-weight: 800; letter-spacing: .16em; font-size: .82rem; }
.mox-muted { color: #848e9c; font-size: .82rem; }
.mox-chip { display:inline-block; padding:4px 9px; border:1px solid #303841;
  border-radius:20px; color:#b7bdc6; font-size:.75rem; margin-right:6px; }
hr { border-color: #252a31; }
</style>
""", unsafe_allow_html=True)


@st.cache_data(ttl=15, show_spinner=False)
def market_ticker(symbol: str) -> dict:
    return BinanceFuturesClient().fetch_24h_ticker(symbol)


@st.cache_data(ttl=10, show_spinner=False)
def market_mark(symbol: str) -> dict:
    return BinanceFuturesClient().fetch_mark_price(symbol)


@st.cache_data(ttl=8, show_spinner=False)
def market_book(symbol: str) -> dict:
    return BinanceFuturesClient().fetch_order_book(symbol, 20)


def money(value, decimals: int = 2) -> str:
    try:
        return f"{float(value):,.{decimals}f}"
    except (TypeError, ValueError):
        return "—"


def local_frame(symbol: str, interval: str) -> pd.DataFrame:
    path = _path(symbol, interval)
    if path.exists():
        return pd.read_parquet(path).sort_values("open_time").reset_index(drop=True)
    return _store().load_candles(symbol, interval)


def save_frame(symbol: str, interval: str, incoming: pd.DataFrame) -> pd.DataFrame:
    if incoming.empty:
        return local_frame(symbol, interval)
    path = _path(symbol, interval)
    path.parent.mkdir(parents=True, exist_ok=True)
    existing = local_frame(symbol, interval)
    merged = pd.concat([existing, incoming], ignore_index=True)
    merged = merged.drop_duplicates("open_time").sort_values("open_time").reset_index(drop=True)
    merged.to_parquet(path, index=False)
    _store().upsert_candles(symbol, interval, incoming)
    return merged


def chart_frame(frame: pd.DataFrame, title: str) -> go.Figure:
    data = frame.tail(300).copy()
    data["open_time"] = pd.to_datetime(data["open_time"], utc=True)
    fig = make_subplots(
        rows=2, cols=1, shared_xaxes=True, vertical_spacing=.035,
        row_heights=[.76, .24],
    )
    fig.add_trace(go.Candlestick(
        x=data["open_time"], open=data["open"], high=data["high"],
        low=data["low"], close=data["close"], name="Price",
        increasing_line_color="#0ecb81", decreasing_line_color="#f6465d",
        increasing_fillcolor="#0ecb81", decreasing_fillcolor="#f6465d",
    ), row=1, col=1)
    if "ema_20" in data:
        fig.add_trace(go.Scatter(
            x=data["open_time"], y=data["ema_20"], name="EMA 20",
            line={"color": "#f0b90b", "width": 1.2},
        ), row=1, col=1)
    if "ema_50" in data:
        fig.add_trace(go.Scatter(
            x=data["open_time"], y=data["ema_50"], name="EMA 50",
            line={"color": "#7b8cff", "width": 1.1},
        ), row=1, col=1)
    colors = ["#0ecb81" if c >= o else "#f6465d"
              for o, c in zip(data["open"], data["close"])]
    fig.add_trace(go.Bar(
        x=data["open_time"], y=data["volume"], marker_color=colors,
        name="Volume", opacity=.75,
    ), row=2, col=1)
    fig.update_layout(
        title={"text": title, "font": {"size": 15, "color": "#eaecef"}},
        template="plotly_dark", paper_bgcolor="#0b0e11", plot_bgcolor="#0b0e11",
        height=570, margin={"l": 8, "r": 8, "t": 48, "b": 8},
        xaxis_rangeslider_visible=False, hovermode="x unified",
        legend={"orientation": "h", "y": 1.02, "x": 0},
        font={"color": "#b7bdc6", "size": 11},
    )
    fig.update_xaxes(showgrid=True, gridcolor="#20262e", zeroline=False)
    fig.update_yaxes(showgrid=True, gridcolor="#20262e", zeroline=False)
    return fig


def render_order_book(symbol: str):
    try:
        book = market_book(symbol)
        bids = [(float(p), float(q)) for p, q in book.get("bids", [])[:10]]
        asks = [(float(p), float(q)) for p, q in book.get("asks", [])[:10]]
        if not bids or not asks:
            st.caption("Order-book snapshot unavailable.")
            return
        bid_qty, ask_qty = sum(q for _, q in bids), sum(q for _, q in asks)
        spread = asks[0][0] - bids[0][0]
        spread_bps = spread / ((asks[0][0] + bids[0][0]) / 2) * 10_000
        c1, c2, c3 = st.columns(3)
        c1.metric("Bid / ask spread", f"{spread_bps:.2f} bps")
        c2.metric("Bid depth (top 10)", money(bid_qty, 4))
        c3.metric("Depth imbalance", f"{(bid_qty - ask_qty) / max(bid_qty + ask_qty, 1e-12):+.1%}")
        bid_frame = pd.DataFrame(bids, columns=["Bid price", "Quantity"])
        ask_frame = pd.DataFrame(asks, columns=["Ask price", "Quantity"])
        left, right = st.columns(2)
        with left:
            st.caption("BIDS")
            st.dataframe(bid_frame.style.format({"Bid price": "{:,.2f}", "Quantity": "{:,.4f}"}),
                         use_container_width=True, hide_index=True)
        with right:
            st.caption("ASKS")
            st.dataframe(ask_frame.style.format({"Ask price": "{:,.2f}", "Quantity": "{:,.4f}"}),
                         use_container_width=True, hide_index=True)
    except Exception as exc:
        st.warning(f"Order-book snapshot unavailable: {exc}")


with st.sidebar:
    st.markdown('<div class="mox-brand">MOX QUANT TERMINAL</div>', unsafe_allow_html=True)
    st.caption("LOCAL RESEARCH · LIVE PUBLIC DATA")
    st.divider()
    symbol = st.selectbox("Trading pair", ["BTCUSDT", "ETHUSDT"])
    interval = st.selectbox("Chart timeframe", ["5m", "15m", "1h", "4h"])
    horizons = {"5m": [3, 12, 48, 288], "15m": [1, 4, 16, 96],
                "1h": [1, 4, 24, 72], "4h": [1, 3, 6, 18]}
    horizon = st.selectbox("Forecast horizon (bars)", horizons[interval], index=1)
    days = st.selectbox("History range to sync", [30, 90, 180, 365], index=2)
    st.divider()
    st.caption("CONNECTION")
    st.markdown('<span class="mox-chip">Binance USDⓈ-M</span><span class="mox-chip">Read only</span>',
                unsafe_allow_html=True)
    st.caption("No API keys · No order execution · Data stored locally")

store = _store()
client = BinanceFuturesClient()
model_path = settings.model_dir / f"{symbol}_{interval}_{horizon}.joblib"
predictions_path = settings.model_dir / f"{symbol}_{interval}_{horizon}.predictions.parquet"

st.markdown(
    '<div class="mox-brand">MOX / MARKET INTELLIGENCE</div>',
    unsafe_allow_html=True,
)
st.title("Perpetual Futures")
st.caption("BTC / ETH · USDⓈ-M perpetual markets · Local-first quantitative research")

# Live market strip: each symbol is isolated so one endpoint failure does not hide the other.
ticker_columns = st.columns(2)
for column, market in zip(ticker_columns, ["BTCUSDT", "ETHUSDT"]):
    with column:
        try:
            ticker = market_ticker(market)
            change = float(ticker.get("priceChangePercent", 0))
            column.metric(
                market, f"$ {money(ticker.get('lastPrice'))}",
                f"{change:+.2f}% · 24h",
                delta_color="normal",
            )
        except Exception as exc:
            column.metric(market, "Unavailable")
            column.caption(str(exc)[:140])

tabs = st.tabs(["Market", "Forecast", "Backtest", "News & Sentiment", "Data Center"])

with tabs[0]:
    raw = local_frame(symbol, interval)
    top = st.columns(4)
    if not raw.empty:
        latest = raw.iloc[-1]
        quality = inspect_candles(raw, interval)
        top[0].metric("Last closed price", f"$ {money(latest['close'])}")
        top[1].metric("24h high / low (local)", f"{money(raw.tail(288)['high'].max())} / {money(raw.tail(288)['low'].min())}")
        top[2].metric("Local candles", f"{len(raw):,}")
        top[3].metric("Data integrity", "PASS" if quality["ok"] else "CHECK")
        enriched = _enrich(raw, symbol, interval, store)
        st.plotly_chart(chart_frame(enriched, f"{symbol} · {interval} · Closed candles"),
                        use_container_width=True, config={"displaylogo": False, "scrollZoom": True})
        indicator_names = [
            ("RSI 14", "rsi_14", 1), ("MACD histogram", "macd_hist_norm", 1),
            ("ADX 14", "adx_14", 1), ("ATR %", "atr_pct", 1),
        ]
        cols = st.columns(4)
        for col, (label, key, _) in zip(cols, indicator_names):
            if key in enriched and pd.notna(enriched.iloc[-1][key]):
                col.metric(label, money(enriched.iloc[-1][key], 3))
        if not quality["ok"]:
            st.warning(f"Data-quality report: {quality}")
    else:
        enriched = pd.DataFrame()
        st.info("No local candle history for this pair/timeframe. Open Data Center and sync market history.")
    st.divider()
    left, right = st.columns([1.15, 1])
    with left:
        st.subheader("Order book · Top 10")
        render_order_book(symbol)
    with right:
        st.subheader("Perpetual contract context")
        try:
            mark = market_mark(symbol)
            m1, m2 = st.columns(2)
            m1.metric("Mark price", f"$ {money(mark.get('markPrice'))}")
            m2.metric("Index price", f"$ {money(mark.get('indexPrice'))}")
            m3, m4 = st.columns(2)
            m3.metric("Last funding rate", f"{float(mark.get('lastFundingRate', 0)) * 100:.4f}%")
            next_funding = pd.to_datetime(int(mark.get("nextFundingTime", 0)), unit="ms", utc=True)
            m4.metric("Next funding (UTC)", next_funding.strftime("%H:%M"))
            oi = store.load_open_interest(symbol, "5m")
            if not oi.empty:
                st.metric("Latest stored open interest", money(oi.iloc[-1]["sumOpenInterestValue"], 0) + " USDT")
                st.caption(f"OI observation: {oi.iloc[-1]['timestamp']}")
            else:
                st.caption("No historical OI stored yet. Sync derivatives in Data Center.")
        except Exception as exc:
            st.warning(f"Contract context unavailable: {exc}")

with tabs[1]:
    st.subheader("Model & forecast")
    st.caption(f"{symbol} · {interval} · {horizon} bars · forecasts are research estimates, not trading instructions")
    raw = local_frame(symbol, interval)
    enriched = _enrich(raw, symbol, interval, store) if not raw.empty else pd.DataFrame()
    action1, action2, action3 = st.columns(3)
    with action1:
        if st.button("Train / refresh model", disabled=raw.empty, use_container_width=True, type="primary"):
            with st.spinner("Training with chronological walk-forward validation and purged holdout..."):
                result = train_model(enriched, symbol, interval, horizon, settings.model_dir)
            st.session_state["training_result"] = result
            st.success("Training finished. Review out-of-sample metrics below.")
    with action2:
        if st.button("Refresh live context", use_container_width=True):
            with st.spinner("Updating recent funding, OI and RSS headlines..."):
                status = refresh_context(symbol, store)
            st.session_state["context_refresh"] = status
    with action3:
        can_forecast = not raw.empty and model_path.exists()
        if st.button("Generate forecast", disabled=not can_forecast, use_container_width=True, type="primary"):
            with st.spinner("Refreshing closed candles and generating forecast..."):
                refresh_status = refresh_context(symbol, store)
                latest = client.collect(symbol, interval, 5)
                frame = save_frame(symbol, interval, latest)
                forecast = predict_latest(_enrich(frame, symbol, interval, store),
                                          symbol, interval, horizon, settings.model_dir)
                forecast_id = record_forecast(settings.db_path, forecast)
                st.session_state["last_forecast"] = forecast
                st.session_state["last_forecast_id"] = forecast_id
                st.session_state["forecast_warnings"] = refresh_status["warnings"]
    for warning in st.session_state.get("forecast_warnings", []):
        st.warning(warning)
    status = st.session_state.get("context_refresh")
    if status:
        st.caption(f"Context refresh · funding {status['funding_rows']} · OI {status['open_interest_rows']} · news {status['news_rows']}")
        for warning in status["warnings"]:
            st.warning(warning)

    forecast = st.session_state.get("last_forecast")
    if forecast:
        st.divider()
        a, b, c, d = st.columns(4)
        signal = forecast.get("signal", "NO_EDGE")
        a.metric("Model signal", signal)
        b.metric("Probability up", f"{forecast.get('probability_up', 0):.1%}")
        c.metric("Expected return", f"{forecast.get('expected_return', 0):+.2%}")
        d.metric("Expected price", f"$ {money(forecast.get('expected_price'))}")
        st.caption("Empirical holdout residual band — not a guaranteed or formally calibrated interval.")
        st.json(forecast.get("empirical_price_band", {}))
        st.caption(f"As of {forecast.get('as_of')} · forecast record #{st.session_state.get('last_forecast_id')}")
    else:
        st.info("Train a model on locally collected history, then generate a forecast. The signal remains NO_EDGE unless validation beats the baseline.")

    metrics_path = model_path.with_suffix(".metrics.json")
    if metrics_path.exists():
        st.divider()
        st.subheader("Out-of-sample model diagnostics")
        metrics = json.loads(metrics_path.read_text(encoding="utf-8"))
        st.json(metrics)
    elif "training_result" in st.session_state:
        st.json(st.session_state["training_result"]["metrics"])

with tabs[2]:
    st.subheader("Holdout backtest")
    st.caption("Uses chronological holdout predictions, next-bar execution assumptions, fees, slippage and stored funding events.")
    if predictions_path.exists():
        if st.button("Run holdout backtest", type="primary", use_container_width=True):
            predictions = pd.read_parquet(predictions_path)
            funding = store.load_funding(symbol)
            if funding.empty:
                predictions["funding_cost"] = 0.0
            else:
                mapping = funding.set_index("fundingTime")["fundingRate"].to_dict()
                predictions["funding_cost"] = predictions["open_time"].map(mapping).fillna(0.0)
            result = simulate_directional_strategy(
                predictions[["close"]], predictions["probability_up"],
                fee_bps=settings.taker_fee_bps, slippage_bps=settings.slippage_bps,
                funding_rate=predictions["funding_cost"], interval=interval,
            )
            equity = result.pop("equity_curve")
            equity_frame = pd.DataFrame({"step": range(len(equity)), "equity": equity})
            equity_path = settings.model_dir / f"{symbol}_{interval}_{horizon}.equity.parquet"
            equity_frame.to_parquet(equity_path, index=False)
            st.session_state["backtest_metrics"] = result
            st.session_state["backtest_equity"] = equity_frame
        if "backtest_metrics" in st.session_state:
            metrics = st.session_state["backtest_metrics"]
            cols = st.columns(4)
            for col, key, label in zip(cols, ["total_return", "max_drawdown", "sharpe", "profit_factor"],
                                       ["Total return", "Max drawdown", "Sharpe", "Profit factor"]):
                value = metrics.get(key)
                col.metric(label, f"{value:.3f}" if isinstance(value, (int, float)) else str(value))
            st.json(metrics)
            curve = st.session_state.get("backtest_equity")
            if curve is not None:
                fig = go.Figure(go.Scatter(x=curve["step"], y=curve["equity"], mode="lines", name="Equity"))
                fig.update_layout(template="plotly_dark", paper_bgcolor="#0b0e11", plot_bgcolor="#0b0e11",
                                  height=320, margin={"l": 8, "r": 8, "t": 20, "b": 8})
                st.plotly_chart(fig, use_container_width=True)
    else:
        st.info("No holdout predictions found. Train a model first.")

    st.divider()
    st.subheader("Realized forecast monitoring")
    if st.button("Evaluate matured forecasts", use_container_width=True):
        raw = local_frame(symbol, interval)
        latest = client.collect(symbol, interval, 5)
        raw = save_frame(symbol, interval, latest) if not raw.empty else latest
        resolved = evaluate_pending_forecasts(settings.db_path, raw, symbol, interval)
        st.session_state["resolved_forecasts"] = resolved
        st.session_state["forecast_performance"] = forecast_performance(
            settings.db_path, symbol, interval, horizon
        )
    if "forecast_performance" in st.session_state:
        st.caption(f"Newly resolved forecasts: {st.session_state.get('resolved_forecasts', 0)}")
        st.json(st.session_state["forecast_performance"])
    else:
        st.caption("Forecasts are recorded locally and scored only after their exact future candle horizon has closed.")

with tabs[3]:
    st.subheader("News & market sentiment")
    st.caption("RSS headlines are archived locally with publication timestamps. Sentiment is a transparent keyword baseline, not an AI financial-news model.")
    news_left, news_right = st.columns([1, 2])
    with news_left:
        if st.button("Fetch latest headlines", use_container_width=True, type="primary"):
            with st.spinner("Fetching configured public RSS feeds..."):
                items = fetch_news()
                inserted = store.upsert_news(items)
            st.success(f"Fetched {len(items)} · {inserted} new records")
    with news_right:
        st.caption("Only timestamped headlines published before each historical candle are eligible for its news features.")
    news_frame = store.load_news()
    if not news_frame.empty:
        assets = st.selectbox("Filter headlines", ["All", "BTC", "ETH"])
        if assets != "All":
            token = f'"{assets}"'
            news_frame = news_frame[news_frame["assets_json"].str.contains(token, regex=False)]
        st.dataframe(
            news_frame[["published_at", "source_feed", "title", "sentiment_score", "url"]].head(100),
            use_container_width=True, hide_index=True,
            column_config={"url": st.column_config.LinkColumn("Article", display_text="Open")},
        )
    else:
        st.info("No news stored yet. Fetch RSS headlines to populate the local archive.")

with tabs[4]:
    st.subheader("Local data center")
    st.caption("Synchronize only public market data. Historical data, model artifacts, SQLite and Parquet files remain on this machine.")
    col1, col2, col3 = st.columns(3)
    with col1:
        if st.button(f"Sync {symbol} {interval} history", use_container_width=True, type="primary"):
            with st.spinner(f"Downloading up to {days} days of closed candles..."):
                incoming = client.collect(symbol, interval, days)
                saved = save_frame(symbol, interval, incoming)
            st.success(f"Stored {len(incoming):,} new/updated candles · {len(saved):,} total local rows")
            st.cache_data.clear()
    with col2:
        if st.button("Sync funding & open interest", use_container_width=True):
            start_ms = int((datetime.now(timezone.utc) - timedelta(days=30)).timestamp() * 1000)
            with st.spinner("Downloading derivative observations..."):
                funding = client.fetch_funding(symbol, start_ms)
                oi = client.fetch_open_interest_history(symbol, "5m", start_ms)
                funding_count = store.upsert_funding(symbol, funding)
                oi_count = store.upsert_open_interest(symbol, "5m", oi)
            st.success(f"Funding {funding_count:,} · OI {oi_count:,}")
    with col3:
        if st.button("Run local data checks", use_container_width=True):
            st.session_state["data_check"] = inspect_candles(local_frame(symbol, interval), interval)
    if "data_check" in st.session_state:
        st.json(st.session_state["data_check"])
    raw = local_frame(symbol, interval)
    if not raw.empty:
        report = inspect_candles(raw, interval)
        st.divider()
        st.subheader("Selected dataset")
        m1, m2, m3, m4 = st.columns(4)
        m1.metric("Rows", f"{len(raw):,}")
        m2.metric("First candle", pd.to_datetime(raw.iloc[0]["open_time"], utc=True).strftime("%Y-%m-%d"))
        m3.metric("Latest candle", pd.to_datetime(raw.iloc[-1]["open_time"], utc=True).strftime("%Y-%m-%d %H:%M UTC"))
        m4.metric("Integrity", "PASS" if report["ok"] else "CHECK")
        st.json(report)
    funding = store.load_funding(symbol)
    oi = store.load_open_interest(symbol, "5m")
    st.caption(f"Locally archived derivative rows · funding: {len(funding):,} · open interest: {len(oi):,} · news: {len(store.load_news()):,}")

st.divider()
st.markdown(
    '<span class="mox-muted">MOX QUANT · Local-first market intelligence · Public data only · '
    'No order placement, no custody, no financial advice.</span>',
    unsafe_allow_html=True,
)
