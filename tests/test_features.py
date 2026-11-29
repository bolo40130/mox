import pandas as pd

from mox_quant.features import add_direction_target, build_features


def sample_frame(n=400):
    times = pd.date_range("2024-01-01", periods=n, freq="5min", tz="UTC")
    close = pd.Series(range(100, 100+n), dtype=float)
    return pd.DataFrame({
        "open_time": times, "close_time": times + pd.Timedelta(minutes=5),
        "open": close, "high": close+1, "low": close-1, "close": close,
        "volume": 100.0, "taker_buy_base": 55.0, "taker_buy_quote": 55.0,
        "quote_volume": 10000.0, "trades": 10, "ignore": 0,
    })


def test_features_are_created():
    result = build_features(sample_frame())
    for name in (
        "rsi_14", "macd_hist_norm", "adx_14", "stoch_k_14",
        "vwap_gap_24", "obv_change_24", "donchian_position_20", "cmf_20",
    ):
        assert name in result
    assert result["ret_1"].iloc[-1] > 0


def test_target_is_future_shifted():
    result = add_direction_target(sample_frame(), 3)
    assert result["target"].iloc[0] == 1
    assert result["target"].tail(3).isna().all()
