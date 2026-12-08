from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path

import joblib
import numpy as np
import pandas as pd
from sklearn.ensemble import (
    HistGradientBoostingClassifier, HistGradientBoostingRegressor,
    RandomForestClassifier, RandomForestRegressor,
)
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import (
    accuracy_score, balanced_accuracy_score, brier_score_loss, mean_absolute_error,
    mean_squared_error, roc_auc_score,
)

from mox_quant.data_quality import inspect_candles
from mox_quant.features import add_direction_target, build_features
from mox_quant.market_regime import apply_market_context_gate, classify_market_regime
from mox_quant.providers.binance import INTERVAL_MS
from mox_quant.validation import evaluate_walk_forward, expected_calibration_error

EXCLUDED = {
    "open_time", "close_time", "ignore", "future_return", "target", "open", "high",
    "low", "close", "volume", "quote_volume", "trades", "taker_buy_base", "taker_buy_quote",
    "funding_mark_price", "sumOpenInterest", "sumOpenInterestValue",
}


def _feature_columns(frame: pd.DataFrame) -> list[str]:
    return [c for c in frame.select_dtypes(include=[np.number]).columns if c not in EXCLUDED]


def _raw_up_probability(models, features: pd.DataFrame) -> np.ndarray:
    return np.mean([model.predict_proba(features)[:, 1] for model in models], axis=0)


def train_model(
    frame: pd.DataFrame,
    symbol: str,
    interval: str,
    horizon_bars: int,
    model_dir: Path,
    train_fraction: float = 0.8,
    market_type: str = "crypto",
) -> dict:
    if not 0.6 <= train_fraction <= 0.9:
        raise ValueError("train_fraction must be between 0.6 and 0.9")
    if horizon_bars < 1:
        raise ValueError("horizon_bars must be >= 1")
    if market_type not in {"crypto", "equity"} or (market_type == "equity" and interval != "1d"):
        raise ValueError("Equity models support daily candles only.")
    quality = inspect_candles(frame, interval, market_type=market_type)
    if not quality["ok"]:
        raise ValueError(f"Refusing to train on invalid candle history: {quality}")
    ordered = frame.sort_values("open_time").drop_duplicates("open_time").reset_index(drop=True)
    data = add_direction_target(build_features(ordered), horizon_bars)
    columns = _feature_columns(data)
    if not columns:
        raise ValueError("No numeric model features are available.")
    data = data.dropna(subset=columns + ["target", "future_return"]).copy()
    if len(data) < 500:
        raise ValueError(f"Only {len(data)} usable rows; collect more history (minimum 500).")
    deltas = data["open_time"].diff().dropna()
    if market_type == "equity":
        day_steps = deltas / pd.Timedelta(days=1)
        regular_sessions = (
            np.isclose(day_steps.to_numpy(dtype=float), np.round(day_steps.to_numpy(dtype=float))).all()
            and day_steps.between(1, 4).all()
        )
    else:
        expected_interval = pd.Timedelta(milliseconds=INTERVAL_MS[interval])
        regular_sessions = deltas.eq(expected_interval).all()
    if not regular_sessions:
        raise ValueError(
            "Feature-complete training rows contain candle gaps or irregular sessions; "
            "repair or recollect history instead of compressing time before chronological splitting."
        )

    split = int(len(data) * train_fraction)
    train_end = split - horizon_bars
    train_pool, test = data.iloc[:train_end], data.iloc[split:]
    walk_forward_metrics = evaluate_walk_forward(train_pool, columns, horizon_bars)
    calibration_split = int(len(train_pool) * 0.8)
    core_end = calibration_split - horizon_bars
    train, calibration = train_pool.iloc[:core_end], train_pool.iloc[calibration_split:]
    if len(train) < 250 or len(calibration) < 50 or len(test) < 100:
        raise ValueError("Insufficient samples after calibration and horizon purges.")
    if train.target.nunique() < 2 or test.target.nunique() < 2:
        raise ValueError("Train/test window has one class only; use a larger or different data window.")

    classifiers = [
        HistGradientBoostingClassifier(
            max_iter=180, learning_rate=0.06, max_leaf_nodes=15,
            l2_regularization=1.0, random_state=42,
        ),
        RandomForestClassifier(
            n_estimators=200, max_depth=8, min_samples_leaf=8,
            max_features="sqrt", n_jobs=-1, random_state=42,
            class_weight="balanced_subsample",
        ),
    ]
    regressors = [
        HistGradientBoostingRegressor(
            max_iter=180, learning_rate=0.05, max_leaf_nodes=15,
            l2_regularization=1.0, loss="absolute_error", random_state=42,
        ),
        RandomForestRegressor(
            n_estimators=180, max_depth=8, min_samples_leaf=8,
            max_features="sqrt", n_jobs=-1, random_state=42,
        ),
    ]
    for model in classifiers:
        model.fit(train[columns], train.target.astype(int))
    for model in regressors:
        model.fit(train[columns], train.future_return.astype(float))

    calibrator = None
    if calibration.target.nunique() == 2:
        calibration_raw = _raw_up_probability(classifiers, calibration[columns])
        calibrator = LogisticRegression(C=1.0, solver="lbfgs", random_state=42)
        calibrator.fit(calibration_raw.reshape(-1, 1), calibration.target.astype(int))
    raw_test_probabilities = _raw_up_probability(classifiers, test[columns])
    probabilities = (
        calibrator.predict_proba(raw_test_probabilities.reshape(-1, 1))[:, 1]
        if calibrator is not None else raw_test_probabilities
    )
    predicted_returns = np.mean([m.predict(test[columns]) for m in regressors], axis=0)
    y = test.target.astype(int).to_numpy()
    actual_returns = test.future_return.astype(float).to_numpy()
    predictions = (probabilities >= 0.5).astype(int)
    edge_mask = (probabilities >= 0.60) | (probabilities <= 0.40)
    up_mask, down_mask = probabilities >= 0.60, probabilities <= 0.40
    auc = float(roc_auc_score(y, probabilities)) if len(np.unique(y)) == 2 else None
    majority = int(train.target.mean() >= 0.5)
    baseline_accuracy = float(accuracy_score(y, np.full(len(y), majority)))
    baseline_probability = np.full(len(y), float(train.target.mean()))
    brier = float(brier_score_loss(y, probabilities))
    brier_baseline = float(brier_score_loss(y, baseline_probability))
    accuracy = float(accuracy_score(y, predictions))
    balanced_accuracy = float(balanced_accuracy_score(y, predictions))
    residuals = actual_returns - predicted_returns
    residual_quantiles = np.quantile(residuals, [0.10, 0.90]).tolist()
    regression_mae = float(mean_absolute_error(actual_returns, predicted_returns))
    regression_baseline_mae = float(mean_absolute_error(
        actual_returns, np.full(len(actual_returns), train.future_return.median())
    ))
    model_beats_baseline = (
        accuracy > baseline_accuracy
        and balanced_accuracy > 0.5
        and brier < brier_baseline
        and auc is not None
        and auc > 0.5
    )
    metrics = {
        "samples_total": int(len(data)),
        "samples_train": int(len(train)),
        "samples_calibration": int(len(calibration)),
        "samples_purged": int((split - train_end) + (calibration_split - core_end)),
        "samples_test": int(len(test)),
        "accuracy": accuracy,
        "balanced_accuracy": balanced_accuracy,
        "brier_score": brier,
        "expected_calibration_error": expected_calibration_error(y, probabilities, bins=10),
        "brier_baseline": brier_baseline,
        "auc": auc,
        "majority_baseline_accuracy": baseline_accuracy,
        "model_beats_majority_baseline": bool(model_beats_baseline),
        "test_up_rate": float(y.mean()),
        "edge_samples": int(edge_mask.sum()),
        "edge_coverage": float(edge_mask.mean()),
        "edge_accuracy": float((predictions[edge_mask] == y[edge_mask]).mean()) if edge_mask.any() else None,
        "up_precision": float((y[up_mask] == 1).mean()) if up_mask.any() else None,
        "down_precision": float((y[down_mask] == 0).mean()) if down_mask.any() else None,
        "return_mae": regression_mae,
        "return_rmse": float(np.sqrt(mean_squared_error(actual_returns, predicted_returns))),
        "return_baseline_mae": regression_baseline_mae,
        "regression_beats_median_baseline": bool(regression_mae < regression_baseline_mae),
        "test_start": test.open_time.iloc[0].isoformat(),
        "test_end": test.open_time.iloc[-1].isoformat(),
        "probability_mean": float(probabilities.mean()),
        "probability_std": float(probabilities.std()),
        "validation_method": "purged_expanding_walk_forward_plus_chronological_calibration_and_holdout",
        "probabilities_calibrated": calibrator is not None,
        "return_band_method": "holdout_residual_10th_90th_percentiles",
        **walk_forward_metrics,
    }
    artifact = {
        "schema_version": 5,
        "market_type": market_type,
        "classifiers": classifiers,
        "regressors": regressors,
        "probability_calibrator": calibrator,
        "features": columns,
        "symbol": symbol,
        "interval": interval,
        "horizon_bars": horizon_bars,
        "metrics": metrics,
        "residual_quantiles": residual_quantiles,
        "trained_at": datetime.now(timezone.utc).isoformat(),
        "training_end": train.open_time.iloc[-1].isoformat(),
        "calibration_end": calibration.open_time.iloc[-1].isoformat(),
    }
    model_dir.mkdir(parents=True, exist_ok=True)
    path = model_dir / f"{symbol}_{interval}_{horizon_bars}.joblib"
    joblib.dump(artifact, path)
    path.with_suffix(".metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8")

    holdout = test[["open_time", "close_time", "open", "close", "target", "future_return"]].copy()
    holdout["probability_up"] = probabilities
    holdout["predicted_return"] = predicted_returns
    predictions_path = model_dir / f"{symbol}_{interval}_{horizon_bars}.predictions.parquet"
    holdout.to_parquet(predictions_path, index=False)
    return {
        "model_path": str(path),
        "predictions_path": str(predictions_path),
        "metrics": metrics,
    }


def predict_latest(
    frame: pd.DataFrame,
    symbol: str,
    interval: str,
    horizon_bars: int,
    model_dir: Path,
    market_type: str = "crypto",
) -> dict:
    path = model_dir / f"{symbol}_{interval}_{horizon_bars}.joblib"
    if not path.exists():
        raise FileNotFoundError(f"Model missing: {path}; run mox train first.")
    artifact = joblib.load(path)
    if artifact.get("schema_version") != 5:
        raise ValueError("Model artifact is outdated; retrain with the current Mox Quant version.")
    if (artifact["symbol"], artifact["interval"], artifact["horizon_bars"],
        artifact.get("market_type", "crypto")) != (symbol, interval, horizon_bars, market_type):
        raise ValueError("Saved model metadata does not match request.")
    quality = inspect_candles(frame, interval, market_type=market_type)
    if not quality["ok"]:
        raise ValueError(f"Refusing to predict from invalid candle history: {quality}")
    ordered = frame.sort_values("open_time").drop_duplicates("open_time")
    data = build_features(ordered).dropna(subset=artifact["features"])
    if data.empty:
        raise ValueError("Not enough recent candles for feature calculation.")
    if data["open_time"].iloc[-1] != ordered["open_time"].iloc[-1]:
        raise ValueError("The latest closed candle is missing required model features; refusing a stale forecast.")
    row = data.iloc[[-1]][artifact["features"]]
    raw_probability = float(_raw_up_probability(artifact["classifiers"], row)[0])
    calibrator = artifact.get("probability_calibrator")
    p_up = (
        float(calibrator.predict_proba(np.array([[raw_probability]]))[0, 1])
        if calibrator is not None else raw_probability
    )
    expected_return = float(np.mean([m.predict(row)[0] for m in artifact["regressors"]]))
    low_residual, high_residual = artifact["residual_quantiles"]
    last = data.iloc[-1]
    price = float(last.close)
    low_return = max(-0.99, expected_return + low_residual)
    high_return = max(low_return, expected_return + high_residual)
    metrics = artifact["metrics"]
    market_regime = classify_market_regime(ordered)
    model_valid = (
        metrics.get("model_beats_majority_baseline", False)
        and metrics.get("walk_forward_beats_baseline", False)
        and metrics.get("walk_forward_available", False)
        and metrics.get("walk_forward_fold_consistency", False)
    )
    candidate_signal = "NO_EDGE"
    if model_valid:
        candidate_signal = "UP" if p_up >= 0.60 else ("DOWN" if p_up <= 0.40 else "NO_EDGE")
    context_gate = apply_market_context_gate(candidate_signal, market_regime)
    signal = context_gate["signal"]
    return {
        "symbol": symbol,
        "interval": interval,
        "horizon_bars": horizon_bars,
        "as_of": last.close_time.isoformat(),
        "last_close": price,
        "probability_up": p_up,
        "probability_down": 1 - p_up,
        "signal": signal,
        "market_regime": market_regime,
        "signal_context_gate": context_gate,
        "signal_gate_reasons": context_gate["reasons"],
        "signal_gate": (
            "requires holdout accuracy, balanced accuracy, Brier skill, AUC, "
            "and stable purged walk-forward folds to beat their baselines"
        ),
        "expected_return": expected_return,
        "expected_price": price * (1 + expected_return),
        "empirical_price_band": {
            "low": price * (1 + low_return),
            "high": price * (1 + high_return),
            "method": "holdout residual band; not a guaranteed prediction interval",
        },
        "evaluation": metrics,
        "probabilities_calibrated": calibrator is not None,
        "warning": "Research estimate only; not a guaranteed prediction or trade instruction.",
    }
