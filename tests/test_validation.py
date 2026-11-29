import numpy as np
import pandas as pd

from mox_quant.validation import evaluate_walk_forward


def test_walk_forward_requires_complete_purged_folds_and_reports_baselines():
    rng = np.random.default_rng(42)
    n = 900
    feature = rng.normal(size=n)
    target = (feature + rng.normal(scale=0.15, size=n) > 0).astype(int)
    frame = pd.DataFrame({
        "feature": feature,
        "target": target,
        "future_return": np.where(target == 1, 0.01, -0.01) + rng.normal(0, 0.002, n),
    })

    result = evaluate_walk_forward(frame, ["feature"], horizon_bars=5, folds=3)

    assert result["walk_forward_folds"] == 3
    assert result["walk_forward_available"] is True
    assert len(result["walk_forward_fold_results"]) == 3
    assert all("brier_baseline" in row for row in result["walk_forward_fold_results"])
    assert "walk_forward_fold_consistency" in result
    assert "walk_forward_beats_baseline" in result


def test_walk_forward_rejects_invalid_horizon_or_too_few_folds():
    frame = pd.DataFrame({
        "feature": np.arange(30, dtype=float),
        "target": np.tile([0, 1], 15),
        "future_return": np.zeros(30),
    })
    import pytest

    with pytest.raises(ValueError):
        evaluate_walk_forward(frame, ["feature"], horizon_bars=0)
    with pytest.raises(ValueError):
        evaluate_walk_forward(frame, ["feature"], horizon_bars=1, folds=1)
    result = evaluate_walk_forward(frame.iloc[:5], ["feature"], horizon_bars=1)
    assert result["walk_forward_available"] is False
