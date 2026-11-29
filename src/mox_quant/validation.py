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
    """Expanding-window validation with a purge gap before every validation fold."""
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
        majority = int(train["target"].mean() >= 0.5)
        fold_results.append({
            "accuracy": float(accuracy_score(actual, predicted)),
            "balanced_accuracy": float(balanced_accuracy_score(actual, predicted)),
            "brier_score": float(brier_score_loss(actual, probabilities)),
            "auc": float(roc_auc_score(actual, probabilities)),
            "baseline_accuracy": float(accuracy_score(actual, np.full(len(actual), majority))),
            "return_mae": float(mean_absolute_error(returns, predicted_returns)),
        })
    if not fold_results:
        return {"walk_forward_folds": 0, "walk_forward_available": False}
    return {
        "walk_forward_folds": len(fold_results),
        "walk_forward_available": True,
        "walk_forward_accuracy": float(np.mean([row["accuracy"] for row in fold_results])),
        "walk_forward_balanced_accuracy": float(np.mean([row["balanced_accuracy"] for row in fold_results])),
        "walk_forward_brier_score": float(np.mean([row["brier_score"] for row in fold_results])),
        "walk_forward_auc": float(np.mean([row["auc"] for row in fold_results])),
        "walk_forward_baseline_accuracy": float(np.mean([row["baseline_accuracy"] for row in fold_results])),
        "walk_forward_return_mae": float(np.mean([row["return_mae"] for row in fold_results])),
        "walk_forward_beats_baseline": bool(
            np.mean([row["accuracy"] for row in fold_results])
            > np.mean([row["baseline_accuracy"] for row in fold_results])
        ),
    }
