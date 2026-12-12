import numpy as np
import pandas as pd
import pytest

from mox_quant.backtest import align_funding_events, simulate_directional_strategy


def test_backtest_executes_one_bar_after_signal_and_accounts_for_costs():
    frame = pd.DataFrame({"open": [100.0, 100.5, 101.5, 102.0], "close": [100.0, 101.0, 102.0, 101.0]})
    probs = pd.Series([0.9, 0.9, 0.9, 0.1])
    result = simulate_directional_strategy(frame, probs, fee_bps=0, slippage_bps=0)
    assert result["bars"] == 4
    assert result["trades"] >= 1
    assert result["exposure"] > 0


def test_backtest_rejects_mismatched_input_lengths():
    frame = pd.DataFrame({"open": [100.0, 100.5], "close": [100.0, 101.0]})
    with pytest.raises(ValueError):
        simulate_directional_strategy(frame, pd.Series([0.7]))


def test_backtest_uses_interval_specific_annualization():
    frame = pd.DataFrame({"open": [100.0, 101.0, 100.8, 100.5], "close": [100.0, 101.0, 100.5, 102.0]})
    probs = pd.Series([0.8, 0.8, 0.8, 0.8])
    five_min = simulate_directional_strategy(frame, probs, fee_bps=0, slippage_bps=0, interval="5m")
    hourly = simulate_directional_strategy(frame, probs, fee_bps=0, slippage_bps=0, interval="1h")
    assert five_min["annualized_volatility"] > hourly["annualized_volatility"]


@pytest.mark.parametrize("probability", [np.nan, np.inf, -0.01, 1.01])
def test_backtest_rejects_invalid_probabilities(probability):
    frame = pd.DataFrame({"open": [100.0, 100.5], "close": [100.0, 101.0]})
    with pytest.raises(ValueError):
        simulate_directional_strategy(frame, pd.Series([0.7, probability]))


@pytest.mark.parametrize("fee,slippage", [(-1, 0), (0, -1), (np.inf, 0)])
def test_backtest_rejects_invalid_cost_assumptions(fee, slippage):
    frame = pd.DataFrame({"open": [100.0, 100.5], "close": [100.0, 101.0]})
    with pytest.raises(ValueError):
        simulate_directional_strategy(
            frame, pd.Series([0.7, 0.7]), fee_bps=fee, slippage_bps=slippage
        )


def test_backtest_rejects_nonfinite_prices_and_unaligned_funding():
    frame = pd.DataFrame({"open": [100.0, 101.0], "close": [100.0, np.inf]})
    with pytest.raises(ValueError):
        simulate_directional_strategy(frame, pd.Series([0.7, 0.7]))
    clean = pd.DataFrame({"open": [100.0, 100.5], "close": [100.0, 101.0]})
    with pytest.raises(ValueError):
        simulate_directional_strategy(
            clean, pd.Series([0.7, 0.7]), funding_rate=pd.Series([0.0001])
        )



def test_volatility_targeting_uses_lagged_data_and_caps_exposure():
    close = 100.0 * np.exp(np.cumsum(np.sin(np.arange(100) / 4.0) * 0.002))
    frame = pd.DataFrame({"open": close, "close": close})
    probs = pd.Series([0.9] * len(frame))
    result = simulate_directional_strategy(
        frame, probs, fee_bps=0, slippage_bps=0,
        target_annual_volatility=0.20, volatility_lookback=10, max_exposure=0.75,
    )
    assert result["risk_sizing_enabled"] is True
    assert 0 < result["average_abs_position"] <= 0.75
    assert result["max_abs_position"] <= 0.75
    assert result["exposure"] < 1.0


def test_volatility_targeting_rejects_invalid_parameters():
    frame = pd.DataFrame({"open": [100.0, 101.0, 102.0], "close": [100.0, 101.0, 102.0]})
    probs = pd.Series([0.8, 0.8, 0.8])
    with pytest.raises(ValueError):
        simulate_directional_strategy(frame, probs, target_annual_volatility=0)
    with pytest.raises(ValueError):
        simulate_directional_strategy(frame, probs, volatility_lookback=1)
    with pytest.raises(ValueError):
        simulate_directional_strategy(frame, probs, max_exposure=1.5)


def test_funding_events_align_only_at_settlement_and_require_full_coverage():
    opens = pd.Series(pd.date_range("2025-01-01", periods=49, freq="h", tz="UTC"))
    events = pd.DataFrame({
        "fundingTime": pd.date_range("2025-01-01", periods=7, freq="8h", tz="UTC"),
        "fundingRate": [0.0001, 0.0002, -0.0001, 0.0001, 0.0002, -0.0001, 0.0001],
    })
    aligned = align_funding_events(opens, events)
    assert aligned.iloc[0] == 0.0001
    assert aligned.iloc[1:8].eq(0.0).all()
    assert aligned.iloc[8] == 0.0002
    assert aligned.iloc[16] == -0.0001

    incomplete = events.iloc[1:].reset_index(drop=True)
    with pytest.raises(ValueError, match="beginning"):
        align_funding_events(opens, incomplete)


def test_funding_alignment_rejects_long_gaps_inside_holdout():
    opens = pd.Series(pd.date_range("2025-01-01", periods=49, freq="h", tz="UTC"))
    events = pd.DataFrame({
        "fundingTime": pd.to_datetime(["2025-01-01T00:00:00Z", "2025-01-01T08:00:00Z",
                                       "2025-01-02T00:00:00Z"]),
        "fundingRate": [0.0001, 0.0002, 0.0001],
    })
    with pytest.raises(ValueError, match="settlement gap"):
        align_funding_events(opens, events)


def test_funding_events_inside_daily_candles_are_not_dropped():
    opens = pd.Series(pd.date_range("2025-01-01", periods=4, freq="D", tz="UTC"))
    events = pd.DataFrame({
        "fundingTime": pd.date_range("2025-01-01", periods=12, freq="8h", tz="UTC"),
        "fundingRate": [0.0001] * 12,
    })
    aligned = align_funding_events(opens, events)
    assert np.isclose(aligned.iloc[0], 0.0003)
    assert np.isclose(aligned.iloc[1], 0.0003)
    assert np.isclose(aligned.iloc[2], 0.0003)
    assert np.isclose(aligned.iloc[3], 0.0003)

def test_backtest_charges_terminal_liquidation_cost_for_open_position():
    frame = pd.DataFrame({"open": [100.0, 100.0, 100.0], "close": [100.0, 100.0, 100.0]})
    probs = pd.Series([0.9, 0.9, 0.9])
    result = simulate_directional_strategy(
        frame, probs, fee_bps=100.0, slippage_bps=0.0
    )
    # One 1% next-close entry charge and one 1% terminal exit charge.
    assert np.isclose(result["total_return"], (1.0 - 0.01) ** 2 - 1.0)
    assert result["trades"] == 2


def test_backtest_does_not_add_terminal_exit_cost_when_already_flat():
    frame = pd.DataFrame({"open": [100.0, 100.0, 100.0], "close": [100.0, 100.0, 100.0]})
    probs = pd.Series([0.9, 0.1, 0.1])
    result = simulate_directional_strategy(
        frame, probs, entry_threshold=0.99, fee_bps=100.0, slippage_bps=0.0
    )
    assert result["total_return"] == 0.0
    assert result["trades"] == 0


def test_new_position_does_not_receive_return_before_next_close_entry():
    frame = pd.DataFrame({
        "open": [100.0, 200.0, 200.0],
        "close": [100.0, 200.0, 200.0],
    })
    result = simulate_directional_strategy(
        frame, pd.Series([0.9, 0.9, 0.9]), fee_bps=0, slippage_bps=0
    )
    assert np.isclose(result["total_return"], 0.0)


def test_carried_position_receives_close_to_close_return_before_next_close_rebalance():
    frame = pd.DataFrame({
        "open": [100.0, 100.0, 110.0],
        "close": [100.0, 100.0, 110.0],
    })
    result = simulate_directional_strategy(
        frame, pd.Series([0.9, 0.9, 0.9]), fee_bps=0, slippage_bps=0
    )
    assert np.isclose(result["total_return"], 0.10)


def test_backtest_requires_close_execution_prices_but_not_unused_open_prices():
    frame = pd.DataFrame({"close": [100.0, 101.0]})
    result = simulate_directional_strategy(
        frame, pd.Series([0.9, 0.9]), fee_bps=0, slippage_bps=0
    )
    assert result["execution_model"] == "signal_at_previous_close_next_bar_close"
    with pytest.raises(ValueError, match="close prices"):
        simulate_directional_strategy(
            pd.DataFrame({"open": [100.0, 101.0]}), pd.Series([0.9, 0.9])
        )


def test_funding_is_charged_to_position_carried_during_the_candle():
    frame = pd.DataFrame({"close": [100.0, 100.0, 100.0, 100.0]})
    result = simulate_directional_strategy(
        frame,
        pd.Series([0.9, 0.9, 0.9, 0.9]),
        fee_bps=0,
        slippage_bps=0,
        funding_rate=pd.Series([0.0, 0.0, 0.01, 0.0]),
    )
    assert np.isclose(result["total_return"], -0.01)
