from __future__ import annotations

import numpy as np
import pandas as pd
from sklearn.ensemble import HistGradientBoostingClassifier, HistGradientBoostingRegressor
from sklearn.metrics import (
    accuracy_score, balanced_accuracy_score, brier_score_loss,
    mean_absolute_error, roc_auc_score,
)
from sklearn.model_selection import TimeSeriesSplit


def evaluate_walk_forward(
    data: pd.DataFrame,
    feature_columns: list[str],
    horizon_bars: int,
    folds: int = 3,
) -> dict:
    """Expanding-window validation with a purge gap and fold-stability diagnostics."""
    if horizon_bars < 1:
        raise ValueError("horizon_bars must be >= 1")
    if folds < 2:
        raise ValueError("folds must be >= 2")
    if len(data) <= folds * 2 + horizon_bars:
        return {"walk_forward_folds": 0, "walk_forward_available": False}

    splitter = TimeSeriesSplit(n_splits=folds, gap=horizon_bars)
    try:
        splits = list(splitter.split(data))
    except ValueError:
        return {"walk_forward_folds": 0, "walk_forward_available": False}

    fold_results = []
    for train_indices, validation_indices in splits:
        train = data.iloc[train_indices]
        validation = data.iloc[validation_indices]
        if train["target"].nunique() < 2 or validation["target"].nunique() < 2:
            continue
        classifier = HistGradientBoostingClassifier(
            max_iter=100, learning_rate=0.06, max_leaf_nodes=15,
            l2_regularization=1.0, random_state=42,
        )
        regressor = HistGradientBoostingRegressor(
            max_iter=100, learning_rate=0.05, max_leaf_nodes=15,
            l2_regularization=1.0, loss="absolute_error", random_state=42,
        )
        classifier.fit(train[feature_columns], train["target"].astype(int))
        regressor.fit(train[feature_columns], train["future_return"].astype(float))
        probabilities = classifier.predict_proba(validation[feature_columns])[:, 1]
        predicted = (probabilities >= 0.5).astype(int)
        actual = validation["target"].astype(int).to_numpy()
        returns = validation["future_return"].astype(float).to_numpy()
        predicted_returns = regressor.predict(validation[feature_columns])
        train_up_rate = float(train["target"].mean())
        baseline_probability = np.full(len(actual), train_up_rate)
        majority = int(train_up_rate >= 0.5)
        model_brier = float(brier_score_loss(actual, probabilities))
        baseline_brier = float(brier_score_loss(actual, baseline_probability))
        accuracy = float(accuracy_score(actual, predicted))
        baseline_accuracy = float(accuracy_score(actual, np.full(len(actual), majority)))
        fold_results.append({
            "accuracy": accuracy,
            "balanced_accuracy": float(balanced_accuracy_score(actual, predicted)),
            "brier_score": model_brier,
            "brier_baseline": baseline_brier,
            "auc": float(roc_auc_score(actual, probabilities)),
            "baseline_accuracy": baseline_accuracy,
            "beats_accuracy_baseline": bool(accuracy > baseline_accuracy),
            "beats_brier_baseline": bool(model_brier < baseline_brier),
            "return_mae": float(mean_absolute_error(returns, predicted_returns)),
        })

    if not fold_results:
        return {"walk_forward_folds": 0, "walk_forward_available": False}

    mean_accuracy = float(np.mean([row["accuracy"] for row in fold_results]))
    mean_baseline = float(np.mean([row["baseline_accuracy"] for row in fold_results]))
    mean_balanced = float(np.mean([row["balanced_accuracy"] for row in fold_results]))
    mean_brier = float(np.mean([row["brier_score"] for row in fold_results]))
    mean_brier_baseline = float(np.mean([row["brier_baseline"] for row in fold_results]))
    # A missing fold or a single lucky fold cannot approve the model.
    all_folds_present = len(fold_results) == folds
    fold_consistency = (
        all_folds_present
        and sum(row["beats_accuracy_baseline"] for row in fold_results) >= folds - 1
        and sum(row["beats_brier_baseline"] for row in fold_results) >= folds - 1
    )
    return {
        "walk_forward_folds": len(fold_results),
        "walk_forward_available": all_folds_present,
        "walk_forward_accuracy": mean_accuracy,
        "walk_forward_balanced_accuracy": mean_balanced,
        "walk_forward_brier_score": mean_brier,
        "walk_forward_brier_baseline": mean_brier_baseline,
        "walk_forward_auc": float(np.mean([row["auc"] for row in fold_results])),
        "walk_forward_baseline_accuracy": mean_baseline,
        "walk_forward_return_mae": float(np.mean([row["return_mae"] for row in fold_results])),
        "walk_forward_fold_consistency": bool(fold_consistency),
        "walk_forward_beats_baseline": bool(
            fold_consistency
            and mean_accuracy > mean_baseline
            and mean_balanced > 0.5
            and mean_brier < mean_brier_baseline
        ),
        "walk_forward_fold_results": fold_results,
    }
