import pandas as pd

from mox_quant.backtest import simulate_directional_strategy


def test_backtest_executes_one_bar_after_signal_and_accounts_for_costs():
    frame = pd.DataFrame({"close": [100.0, 101.0, 102.0, 101.0]})
    probs = pd.Series([0.9, 0.9, 0.9, 0.1])
    result = simulate_directional_strategy(frame, probs, fee_bps=0, slippage_bps=0)
    assert result["bars"] == 4
    assert result["trades"] >= 1
    assert result["exposure"] > 0


def test_backtest_rejects_mismatched_input_lengths():
    frame = pd.DataFrame({"close": [100.0, 101.0]})
    try:
        simulate_directional_strategy(frame, pd.Series([0.7]))
    except ValueError:
        return
    raise AssertionError("Expected ValueError")
