# Experimental quantitative risk models

This branch adds two Python research-only tools. They are intentionally not wired into
the Android forecast or signal path until comparative out-of-sample evidence supports
their inclusion.

## GARCH(1,1)

`mox_quant.garch.fit_garch11` fits a Gaussian quasi-maximum-likelihood GARCH(1,1)
model to decimal log returns and returns conditional variance forecasts. The estimator
uses SciPy's optimizer (already available through the scikit-learn dependency), imposes
positive parameters and alpha + beta < 1, and does not add a new package dependency.

Use returns such as `np.log(close).diff().dropna().to_numpy()`. Do not pass percentage
points (e.g. 2.0 for 2%) unless all inputs and interpretations are deliberately scaled.

## Joint bootstrap Monte Carlo

`mox_quant.monte_carlo.simulate_correlated_price_paths` resamples paired rows of BTC
and ETH log returns. Sampling whole rows preserves empirical contemporaneous dependence
and observed tail shapes better than assuming independent normal shocks. It returns
prices shaped `(steps + 1, paths, assets)`.

This is an unconditional historical bootstrap, not a forecast of the true future
distribution. It assumes the selected historical return sample is representative.
It does not yet model changing volatility, regime shifts, serial dependence, fees,
funding, slippage, liquidation or execution.

## Evaluation before adoption

Compare risk forecasts against existing rolling standard deviation / ATR baselines
using chronological walk-forward splits. Evaluate volatility forecasts with QLIKE and
realized-variance loss, and evaluate simulated loss quantiles with out-of-sample
coverage and exceedance clustering. Do not select a model by in-sample fit or a single
backtest period. These modules remain research-only until those comparisons pass.
