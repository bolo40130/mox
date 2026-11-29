import numpy as np
import pytest

from mox_quant.monte_carlo import (
    simulate_correlated_price_paths,
    summarize_terminal_risk,
)


def test_bootstrap_simulation_is_reproducible_and_preserves_asset_shape():
    rng = np.random.default_rng(3)
    btc = rng.normal(0.0002, 0.02, 500)
    eth = 0.7 * btc + rng.normal(0.0001, 0.015, 500)
    returns = np.column_stack([btc, eth])
    first = simulate_correlated_price_paths(returns, [85000, 2800], 30, 2000, seed=9)
    second = simulate_correlated_price_paths(returns, [85000, 2800], 30, 2000, seed=9)
    assert first.shape == (31, 2000, 2)
    assert np.array_equal(first, second)
    assert np.all(first > 0)


def test_joint_bootstrap_preserves_positive_cross_asset_dependence():
    rng = np.random.default_rng(11)
    btc = rng.normal(0, 0.02, 1000)
    eth = 0.8 * btc + rng.normal(0, 0.01, 1000)
    returns = np.column_stack([btc, eth])
    paths = simulate_correlated_price_paths(returns, [85000, 2800], 1, 20_000, seed=4)
    simulated_returns = np.log(paths[-1] / paths[0])
    assert np.corrcoef(simulated_returns.T)[0, 1] > 0.7


def test_simulation_rejects_invalid_inputs_and_summarizes_risk():
    with pytest.raises(ValueError):
        simulate_correlated_price_paths(np.ones((20, 2)), [1, 1])
    paths = simulate_correlated_price_paths(np.zeros((100, 2)), [100, 10], 5, 100)
    summary = summarize_terminal_risk(paths, [100, 10])
    assert set(summary) == {"0", "1"}
    assert summary["0"]["probability_below_start"] == 0.0
