import pandas as pd

from mox_quant.derivatives import merge_derivatives_features


def test_derivative_join_never_uses_future_observations():
    candles = pd.DataFrame({
        "open_time": pd.to_datetime([
            "2025-01-01T00:00:00Z", "2025-01-01T00:05:00Z",
            "2025-01-01T00:10:00Z", "2025-01-01T00:15:00Z",
        ]),
        "close": [100.0, 101.0, 102.0, 103.0],
    })
    funding = pd.DataFrame({
        "fundingTime": pd.to_datetime(["2025-01-01T00:07:00Z"]),
        "fundingRate": [0.001],
    })
    oi = pd.DataFrame({
        "timestamp": pd.to_datetime(["2025-01-01T00:07:00Z"]),
        "sumOpenInterest": [10.0], "sumOpenInterestValue": [1000.0],
    })
    merged = merge_derivatives_features(candles, funding, oi)
    assert pd.isna(merged.loc[0, "funding_rate"])
    assert pd.isna(merged.loc[1, "funding_rate"])
    assert merged.loc[2, "funding_rate"] == 0.001
    assert pd.isna(merged.loc[1, "sumOpenInterest"])
    assert merged.loc[2, "sumOpenInterest"] == 10.0
