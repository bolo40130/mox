from __future__ import annotations

from datetime import datetime, timedelta, timezone

import pandas as pd
import streamlit as st

from mox_quant.backtest import align_funding_events, simulate_directional_strategy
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


st.set_page_config(page_title="Mox Quant", page_icon="📈", layout="wide")
st.title("Mox Quant")
st.caption("BTC / ETH perpetual futures · quantitative research · read-only · no order execution")

with st.sidebar:
    st.header("Research settings")
    symbol = st.selectbox("Market", ["BTCUSDT", "ETHUSDT"])
    interval = st.selectbox("Base timeframe", ["5m", "15m", "1h", "4h"])
    horizon_options = {
        "5m": [3, 12, 48, 288],
        "15m": [1, 4, 16, 96],
        "1h": [1, 4, 24, 72],
        "4h": [1, 3, 6, 18],
    }
    horizon = st.selectbox("Forecast horizon (bars)", horizon_options[interval], index=1)
    days = st.selectbox("History download", [30, 90, 180, 365], index=2)
    st.caption("1d candles are collected as higher-timeframe context, not a short-history training base.")

store = _store()
client = BinanceFuturesClient()
market_path = _path(symbol, interval)
model_path = settings.model_dir / f"{symbol}_{interval}_{horizon}.joblib"
predictions_path = settings.model_dir / f"{symbol}_{interval}_{horizon}.predictions.parquet"

col_a, col_b, col_c = st.columns(3)
with col_a:
    if st.button("Update market history", use_container_width=True):
        with st.spinner("Downloading closed candles..."):
            candles = client.collect(symbol, interval, days)
            if candles.empty:
                st.error("No candles returned by the exchange.")
            else:
                market_path.parent.mkdir(parents=True, exist_ok=True)
                if market_path.exists():
                    candles = pd.concat([pd.read_parquet(market_path), candles])
                candles = candles.drop_duplicates("open_time").sort_values("open_time")
                candles.to_parquet(market_path, index=False)
                store.upsert_candles(symbol, interval, candles)
                st.success(f"Saved {len(candles):,} candles.")
with col_b:
    if st.button("Update derivatives", use_container_width=True):
        funding_start = int((datetime.now(timezone.utc) - timedelta(days=365)).timestamp() * 1000)
        oi_start = int((datetime.now(timezone.utc) - timedelta(days=30)).timestamp() * 1000)
        with st.spinner("Downloading up to 365 days of funding and 30 days of open interest..."):
            funding = client.fetch_funding(symbol, funding_start)
            oi = client.fetch_open_interest_history(symbol, "5m", oi_start)
            store.upsert_funding(symbol, funding)
            store.upsert_open_interest(symbol, "5m", oi)
        st.success(f"Funding: {len(funding):,} · open interest: {len(oi):,}")
with col_c:
    if st.button("Fetch latest news", use_container_width=True):
        with st.spinner("Reading configured RSS feeds..."):
            items = fetch_news()
            inserted = store.upsert_news(items)
        st.success(f"Fetched {len(items):,}; inserted {inserted:,} new news items.")

if market_path.exists():
    raw = pd.read_parquet(market_path).sort_values("open_time")
    enriched = _enrich(raw, symbol, interval, store)
    report = inspect_candles(raw, interval)
    latest = raw.iloc[-1]
    m1, m2, m3, m4 = st.columns(4)
    m1.metric("Last closed price", f"{latest.close:,.4f}")
    m2.metric("Candles", f"{len(raw):,}")
    m3.metric("Data quality", "PASS" if report["ok"] else "CHECK")
    m4.metric("Last candle", latest.close_time.strftime("%Y-%m-%d %H:%M UTC"))
    st.subheader("Market history")
    chart = enriched.tail(500).set_index("open_time")
    if "close" in chart:
        st.line_chart(chart[["close"]])
    for indicator in ("rsi_14", "macd_hist_norm", "adx_14", "atr_pct"):
        if indicator in chart:
            st.caption(indicator)
            st.line_chart(chart[[indicator]])
    if not report["ok"]:
        st.warning(f"Data quality issues: {report}")
else:
    raw = pd.DataFrame()
    enriched = pd.DataFrame()
    st.info("No local market history yet. Use Update market history or collect-bundle from the CLI.")

st.divider()
left, right = st.columns(2)
with left:
    st.subheader("Model")
    if st.button("Train / refresh model", disabled=raw.empty, use_container_width=True):
        with st.spinner("Training classifiers and return regressors on a purged chronological split..."):
            result = train_model(enriched, symbol, interval, horizon, settings.model_dir)
        st.session_state["last_training"] = result
        st.success("Training completed. Review the holdout metrics below.")
    saved_metrics = model_path.with_suffix(".metrics.json")
    if saved_metrics.exists():
        import json
        metrics = json.loads(saved_metrics.read_text(encoding="utf-8"))
        st.json(metrics)
    elif "last_training" in st.session_state:
        st.json(st.session_state["last_training"]["metrics"])
    else:
        st.caption("No trained model for this market / timeframe / horizon.")

with right:
    st.subheader("Latest forecast")
    if st.button("Generate forecast", disabled=raw.empty or not model_path.exists(),
                 use_container_width=True):
        with st.spinner("Refreshing candles, funding, open interest and latest RSS news..."):
            context_status = refresh_context(symbol, store)
            latest = client.collect(symbol, interval, 5)
            frame = pd.concat([raw, latest]).drop_duplicates("open_time").sort_values("open_time")
            frame.to_parquet(market_path, index=False)
            store.upsert_candles(symbol, interval, latest)
            forecast = predict_latest(_enrich(frame, symbol, interval, store),
                                      symbol, interval, horizon, settings.model_dir)
            forecast_id = record_forecast(settings.db_path, forecast)
            st.session_state["last_forecast"] = forecast
            st.session_state["last_forecast_id"] = forecast_id
            st.session_state["refresh_warnings"] = context_status["warnings"]
    for warning in st.session_state.get("refresh_warnings", []):
        st.warning(warning)
    forecast = st.session_state.get("last_forecast")
    if forecast:
        f1, f2 = st.columns(2)
        f1.metric("Directional signal", forecast["signal"])
        f2.metric("Up probability", f"{forecast['probability_up']:.1%}")
        evaluation = forecast.get("evaluation", {})
        ece = evaluation.get("expected_calibration_error")
        if ece is not None:
            st.caption(f"Holdout probability calibration error (ECE, lower is better): {ece:.4f}")
        gate_reasons = forecast.get("signal_gate_reasons", [])
        if gate_reasons:
            st.warning("Directional signal suppressed: " + ", ".join(gate_reasons))
        f3, f4 = st.columns(2)
        f3.metric("Expected return", f"{forecast['expected_return']:.2%}")
        f4.metric("Expected price", f"{forecast['expected_price']:,.4f}")
        regime = forecast.get("market_regime", {})
        st.metric("Market regime", regime.get("regime", "UNKNOWN"),
                  help=regime.get("description", "Insufficient data for regime classification."))
        atr_text = f"{regime['atr_percent']:.3f}%" if regime.get("atr_percent") is not None else "—"
        adx_text = f"{regime['adx_14']:.1f}" if regime.get("adx_14") is not None else "—"
        percentile_text = f"{regime['atr_percentile_rank']:.0f}/100" if regime.get("atr_percentile_rank") is not None else "—"
        st.caption("Risk context: " + regime.get("risk_level", "UNKNOWN") + " · ATR " + atr_text + " · ATR rank " + percentile_text + " · ADX " + adx_text)
        consensus = regime.get("higher_timeframe_consensus", "UNAVAILABLE")
        coupling = regime.get("cross_asset_coupling", "UNAVAILABLE")
        st.caption("Higher-timeframe alignment: " + consensus + " · BTC/ETH coupling: " + coupling)
        levels = regime.get("price_levels", {})
        if levels:
            support = levels.get("support")
            resistance = levels.get("resistance")
            st.caption(
                "Prior swing levels (context only): support " +
                (f"{support:,.4f}" if support is not None else "—") +
                " · resistance " + (f"{resistance:,.4f}" if resistance is not None else "—")
            )
        st.caption("Empirical holdout residual band — not a guaranteed prediction interval.")
        st.json(forecast["empirical_price_band"])
        st.caption(f"Forecast timestamp: {forecast['as_of']} · saved ID: {st.session_state.get('last_forecast_id')}")
    else:
        st.caption("Generate a forecast after training a model.")

st.divider()
st.subheader("Holdout backtest")
if predictions_path.exists():
    if st.button("Run holdout backtest", use_container_width=True):
        predictions = pd.read_parquet(predictions_path)
        funding = store.load_funding(symbol)
        try:
            funding_rates = align_funding_events(predictions["open_time"], funding)
            result = simulate_directional_strategy(
                predictions[["close"]], predictions["probability_up"],
                fee_bps=settings.taker_fee_bps, slippage_bps=settings.slippage_bps,
                funding_rate=funding_rates, interval=interval,
            )
            equity = result.pop("equity_curve")
            equity_path = settings.model_dir / f"{symbol}_{interval}_{horizon}.equity.parquet"
            pd.DataFrame({"equity": equity}).to_parquet(equity_path, index=False)
            st.session_state["last_backtest"] = result
        except ValueError as exc:
            st.error(f"Backtest not run: {exc}")
    if "last_backtest" in st.session_state:
        st.json(st.session_state["last_backtest"])
else:
    st.caption("Train the model first to create an untouched holdout prediction set.")

st.divider()
st.subheader("Real-world forecast monitoring")
if st.button("Evaluate matured forecasts", use_container_width=True):
    latest = client.collect(symbol, interval, 5)
    if not latest.empty:
        raw = pd.concat([raw, latest]).drop_duplicates("open_time").sort_values("open_time")
        raw.to_parquet(market_path, index=False)
        store.upsert_candles(symbol, interval, latest)
    resolved = evaluate_pending_forecasts(settings.db_path, raw, symbol, interval)
    st.session_state["forecast_performance"] = forecast_performance(
        settings.db_path, symbol, interval, horizon
    )
    st.session_state["newly_resolved"] = resolved
if "forecast_performance" in st.session_state:
    st.caption(f"Newly resolved: {st.session_state.get('newly_resolved', 0)}")
    st.json(st.session_state["forecast_performance"])
else:
    st.caption("Forecasts are logged automatically. Once their horizons have elapsed, evaluate them against actual closed candles.")

st.caption("Research estimates only. No live trading. Probabilities are calibrated on a separate chronological slice when possible; past performance does not predict future results.")
