from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path

import joblib
import numpy as np
import pandas as pd
from sklearn.ensemble import HistGradientBoostingClassifier, RandomForestClassifier
from sklearn.metrics import accuracy_score, balanced_accuracy_score, brier_score_loss, roc_auc_score

from mox_quant.features import add_direction_target, build_features

EXCLUDED = {
    "open_time", "close_time", "ignore", "future_return", "target", "open", "high",
    "low", "close", "volume", "quote_volume", "trades", "taker_buy_base", "taker_buy_quote",
}


def _feature_columns(frame: pd.DataFrame):
    return [c for c in frame.select_dtypes(include=[np.number]).columns if c not in EXCLUDED]


def train_model(frame: pd.DataFrame, symbol: str, interval: str, horizon_bars: int,
                model_dir: Path, train_fraction: float = 0.8):
    data = add_direction_target(build_features(frame), horizon_bars)
    columns = _feature_columns(data)
    data = data.dropna(subset=columns + ["target", "future_return"]).copy()
    if len(data) < 500:
        raise ValueError(f"Only {len(data)} usable rows; collect more history (minimum 500).")
    split = int(len(data) * train_fraction)
    train, test = data.iloc[:split], data.iloc[split:]
    if train.target.nunique() < 2 or test.target.nunique() < 2:
        raise ValueError("Train/test window has one class only; use a larger or different data window.")
    models = [
        HistGradientBoostingClassifier(max_iter=180, learning_rate=0.06, max_leaf_nodes=15,
                                       l2_regularization=1.0, random_state=42),
        RandomForestClassifier(n_estimators=250, max_depth=8, min_samples_leaf=8,
                               max_features="sqrt", n_jobs=-1, random_state=42,
                               class_weight="balanced_subsample"),
    ]
    for model in models:
        model.fit(train[columns], train.target.astype(int))
    probabilities = np.mean([m.predict_proba(test[columns])[:, 1] for m in models], axis=0)
    y = test.target.astype(int).to_numpy()
    metrics = {
        "samples_total": int(len(data)), "samples_train": int(len(train)), "samples_test": int(len(test)),
        "accuracy": float(accuracy_score(y, probabilities >= 0.5)),
        "balanced_accuracy": float(balanced_accuracy_score(y, probabilities >= 0.5)),
        "brier_score": float(brier_score_loss(y, probabilities)),
        "auc": float(roc_auc_score(y, probabilities)),
        "test_start": test.open_time.iloc[0].isoformat(),
        "test_end": test.open_time.iloc[-1].isoformat(),
        "test_up_rate": float(y.mean()),
        "baseline_accuracy": float(max(y.mean(), 1-y.mean())),
    }
    artifact = {
        "models": models, "features": columns, "symbol": symbol, "interval": interval,
        "horizon_bars": horizon_bars, "metrics": metrics,
        "trained_at": datetime.now(timezone.utc).isoformat(),
    }
    model_dir.mkdir(parents=True, exist_ok=True)
    path = model_dir / f"{symbol}_{interval}_{horizon_bars}.joblib"
    joblib.dump(artifact, path)
    path.with_suffix(".metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8")
    return {"model_path": str(path), "metrics": metrics}


def predict_latest(frame: pd.DataFrame, symbol: str, interval: str, horizon_bars: int,
                   model_dir: Path):
    path = model_dir / f"{symbol}_{interval}_{horizon_bars}.joblib"
    if not path.exists():
        raise FileNotFoundError(f"Model missing: {path}; run mox train first.")
    artifact = joblib.load(path)
    if (artifact["symbol"], artifact["interval"], artifact["horizon_bars"]) != (
        symbol, interval, horizon_bars
    ):
        raise ValueError("Saved model metadata does not match request.")
    data = build_features(frame).dropna(subset=artifact["features"])
    if data.empty:
        raise ValueError("Not enough recent candles for feature calculation.")
    row = data.iloc[[-1]][artifact["features"]]
    p_up = float(np.mean([m.predict_proba(row)[0, 1] for m in artifact["models"]]))
    last = data.iloc[-1]
    return {
        "symbol": symbol, "interval": interval, "horizon_bars": horizon_bars,
        "as_of": last.close_time.isoformat(), "last_close": float(last.close),
        "probability_up": p_up, "probability_down": 1-p_up,
        "signal": "UP" if p_up >= 0.60 else ("DOWN" if p_up <= 0.40 else "NO_EDGE"),
        "evaluation": artifact["metrics"],
        "warning": "Research estimate only; not a calibrated guarantee or trade instruction.",
    }
