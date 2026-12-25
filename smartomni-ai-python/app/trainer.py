from __future__ import annotations

import math
import os
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import joblib
import numpy as np
import pandas as pd
from sklearn.ensemble import HistGradientBoostingRegressor
from sklearn.inspection import permutation_importance as sklearn_permutation_importance

from app.features import (
    ANNUAL_SEASONALITY_MIN_DAYS,
    build_campaign_date_set,
    build_feature_matrix,
    build_panel,
    days_to_next_campaign,
    is_double_day,
    is_payday,
    split_cold_start,
)
from app.schemas import (
    BacktestPoint,
    FeatureImportanceItem,
    ForecastMetrics,
    ForecastRequest,
    ForecastResponse,
    SkuForecastPoint,
    SkuMetadata,
)


class _ConstantZeroRegressor:
    """Fallback predictor when all training targets are zero (Poisson loss requires positive sum)."""

    def predict(self, X: pd.DataFrame) -> np.ndarray:
        return np.zeros(len(X), dtype=np.float64)


def _new_regressor(use_sku_categorical: bool) -> HistGradientBoostingRegressor:
    return HistGradientBoostingRegressor(
        loss="poisson",
        max_iter=100,
        max_depth=5,
        learning_rate=0.08,
        min_samples_leaf=5,
        l2_regularization=1.0,
        categorical_features=[0] if use_sku_categorical else None,
        random_state=42,
    )


def _fit_model(X: pd.DataFrame, y: np.ndarray):
    if len(y) == 0 or float(np.sum(y)) <= 0.0:
        return _ConstantZeroRegressor()
    n_unique_skus = int(X["sku_idx"].nunique()) if "sku_idx" in X.columns else 0
    model = _new_regressor(use_sku_categorical=(0 < n_unique_skus <= 255))
    model.fit(X, y)
    return model


def _compute_metrics(actual: np.ndarray, predicted: np.ndarray) -> Tuple[float, float, float]:
    actual = np.asarray(actual, dtype=np.float64)
    predicted = np.clip(np.asarray(predicted, dtype=np.float64), 0.0, None)
    if len(actual) == 0:
        return 0.0, 0.0, 0.0
    diff = actual - predicted
    rmse = float(np.sqrt(np.mean(diff ** 2)))
    mae = float(np.mean(np.abs(diff)))
    total_actual = float(np.sum(actual))
    wape = float(np.sum(np.abs(diff)) / total_actual * 100.0) if total_actual > 0.0 else 0.0
    return round(rmse, 4), round(mae, 4), round(wape, 4)


def chronological_split(
    df: pd.DataFrame,
    backtest_days: int,
) -> Tuple[pd.DataFrame, pd.DataFrame, date]:
    max_date: date = df["date"].max()
    cutoff_date = max_date - timedelta(days=backtest_days)
    train_df = df[df["date"] <= cutoff_date].copy()
    val_df = df[df["date"] > cutoff_date].copy()
    return train_df, val_df, cutoff_date


def baseline_ma7(train_df: pd.DataFrame, val_df: pd.DataFrame, cutoff_date: date) -> np.ndarray:
    """Per-SKU 7-day moving average immediately preceding the holdout cutoff."""
    window_start = cutoff_date - timedelta(days=6)
    recent = train_df[train_df["date"] >= window_start]
    ma7_by_sku = recent.groupby("sku_id")["quantity"].mean().to_dict()
    fallback_mean = train_df.groupby("sku_id")["quantity"].mean().to_dict()
    preds = [
        float(ma7_by_sku.get(sku_id, fallback_mean.get(sku_id, 0.0)))
        for sku_id in val_df["sku_id"].tolist()
    ]
    return np.asarray(preds, dtype=np.float64)


def compute_feature_importance(
    model,
    X_val: pd.DataFrame,
    y_val: np.ndarray,
    feature_cols: List[str],
    top_k: int = 8,
) -> List[FeatureImportanceItem]:
    if isinstance(model, _ConstantZeroRegressor) or len(X_val) < 5:
        return []
    result = sklearn_permutation_importance(
        model,
        X_val,
        y_val,
        n_repeats=5,
        random_state=42,
        scoring="neg_root_mean_squared_error",
    )
    raw_scores = np.maximum(result.importances_mean, 0.0)
    total = float(np.sum(raw_scores))
    items: List[Tuple[str, float]] = []
    if total > 0.0:
        for col, score in zip(feature_cols, raw_scores):
            if score > 0.0:
                items.append((col, float(score / total)))
    else:
        for col in feature_cols[:top_k]:
            items.append((col, round(1.0 / min(len(feature_cols), top_k), 4)))

    items.sort(key=lambda pair: pair[1], reverse=True)
    top_items = items[:top_k]
    top_sum = sum(v for _, v in top_items) or 1.0
    return [
        FeatureImportanceItem(feature=name, importance=round(val / top_sum, 4))
        for name, val in top_items
    ]


def recursive_forecast(
    model,
    panel_df: pd.DataFrame,
    sku_meta_map: Dict[int, SkuMetadata],
    sku_to_idx: Dict[int, int],
    as_of_date: date,
    horizon_days: int,
    campaign_dates: List[date],
    include_annual: bool,
    feature_cols: List[str],
) -> List[SkuForecastPoint]:
    """
    Fast vectorized recursive multi-step forecast: predicts all eligible SKUs
    together for each future day d in [as_of_date + 1 .. as_of_date + horizon_days].
    """
    eligible_sku_ids = sorted(sku_to_idx.keys())
    if not eligible_sku_ids:
        return []

    max_lookback = 366 if include_annual else 30
    histories: Dict[int, List[float]] = {}
    last_sale_gap: Dict[int, int] = {}

    for sku_id, grp in panel_df.groupby("sku_id", sort=False):
        vals = grp.sort_values("date")["quantity"].to_numpy(dtype=np.float64)
        histories[sku_id] = vals[-max_lookback:].tolist()
        pos = np.where(vals > 0)[0]
        if len(pos) > 0:
            last_sale_gap[sku_id] = int(len(vals) - 1 - pos[-1])
        else:
            last_sale_gap[sku_id] = min(len(vals), 365)

    end_date = as_of_date + timedelta(days=horizon_days)
    campaign_set = build_campaign_date_set(as_of_date, end_date, campaign_dates)
    sorted_campaigns = sorted(campaign_set)

    # First pass: collect daily predictions per SKU (keep fractional expected demand so slow-moving SKUs don't round to 0)
    daily_preds: Dict[int, List[Tuple[date, float]]] = {sid: [] for sid in eligible_sku_ids}
    cum_expected: Dict[int, float] = {sid: 0.0 for sid in eligible_sku_ids}

    for step in range(1, horizon_days + 1):
        target_date = as_of_date + timedelta(days=step)
        dow = target_date.weekday()
        weekend_flag = 1 if dow >= 5 else 0
        payday_flag = 1 if is_payday(target_date) else 0
        dd_flag = 1 if is_double_day(target_date) else 0
        camp_flag = 1 if target_date in campaign_set else 0
        dist_camp = days_to_next_campaign(target_date, sorted_campaigns)

        if include_annual:
            doy = target_date.timetuple().tm_yday
            angle = 2.0 * math.pi * doy / 365.25
            month_val = target_date.month
            week_val = int(target_date.isocalendar().week)
            sin_doy = math.sin(angle)
            cos_doy = math.cos(angle)

        step_rows = []
        for sku_id in eligible_sku_ids:
            hist = histories[sku_id]
            n = len(hist)
            lag_1 = hist[-1] if n >= 1 else 0.0
            lag_7 = hist[-7] if n >= 7 else 0.0
            lag_14 = hist[-14] if n >= 14 else 0.0
            w7 = hist[-7:] if n >= 1 else [0.0]
            w14 = hist[-14:] if n >= 1 else [0.0]
            w28 = hist[-28:] if n >= 1 else [0.0]
            rm7 = float(np.mean(w7))
            rm14 = float(np.mean(w14))
            rm28 = float(np.mean(w28))
            rs7 = float(np.std(w7, ddof=0)) if len(w7) >= 2 else 0.0
            gap_days = float(min(last_sale_gap[sku_id] + 1, 365))

            meta = sku_meta_map.get(sku_id)
            base_price = float(meta.basePrice) if meta else 0.0

            row = {
                "sku_idx": sku_to_idx[sku_id],
                "base_price": base_price,
                "day_of_week": dow,
                "is_weekend": weekend_flag,
                "day_of_month": target_date.day,
                "is_payday": payday_flag,
                "is_double_day": dd_flag,
                "is_campaign_day": camp_flag,
                "days_to_next_campaign": dist_camp,
                "lag_1": lag_1,
                "lag_7": lag_7,
                "lag_14": lag_14,
                "rolling_mean_7": rm7,
                "rolling_mean_14": rm14,
                "rolling_mean_28": rm28,
                "rolling_std_7": rs7,
                "days_since_last_sale": gap_days,
            }
            if include_annual:
                row["month"] = month_val
                row["week_of_year"] = week_val
                row["sin_doy"] = sin_doy
                row["cos_doy"] = cos_doy
                row["lag_365"] = hist[-365] if n >= 365 else 0.0
            step_rows.append(row)

        X_step = pd.DataFrame(step_rows, columns=feature_cols)
        raw_preds = np.clip(model.predict(X_step), 0.0, None)

        for sku_id, raw_val in zip(eligible_sku_ids, raw_preds):
            pred_val = round(max(0.0, float(raw_val)), 4)
            daily_preds[sku_id].append((target_date, pred_val))
            histories[sku_id].append(pred_val)
            if len(histories[sku_id]) > max_lookback:
                histories[sku_id].pop(0)
            cum_expected[sku_id] += pred_val
            if cum_expected[sku_id] >= 1.0:
                last_sale_gap[sku_id] = 0
                cum_expected[sku_id] -= math.floor(cum_expected[sku_id])
            else:
                last_sale_gap[sku_id] = min(last_sale_gap[sku_id] + 1, 365)

    # Second pass: compute SKU recommendedReorderQty over leadTimeDays + safetyStock
    results: List[SkuForecastPoint] = []
    for sku_id in eligible_sku_ids:
        meta = sku_meta_map.get(sku_id)
        lead_time = meta.leadTimeDays if meta else 7
        safety_days = meta.safetyStockDays if meta else 3
        safety_units_override = meta.safetyStockUnits if meta else None
        available = meta.availableStock if meta else 0
        moq = meta.moq if meta else 1

        sku_series = daily_preds[sku_id]
        lead_slice = [q for _, q in sku_series[: min(lead_time, len(sku_series))]]
        lead_demand = sum(lead_slice)
        daily_vel = lead_demand / float(max(1, len(lead_slice)))
        safety_units = (
            safety_units_override
            if safety_units_override is not None
            else int(math.ceil(daily_vel * safety_days))
        )
        reorder_point = int(math.ceil(lead_demand + safety_units))
        shortage = max(0, reorder_point - available)
        reorder_qty = int(math.ceil(shortage / float(moq)) * moq) if shortage > 0 else 0

        for forecast_dt, pred_qty in sku_series:
            results.append(
                SkuForecastPoint(
                    skuId=sku_id,
                    forecastDate=forecast_dt,
                    predictedQuantity=pred_qty,
                    recommendedReorderQty=reorder_qty,
                )
            )

    return results


def _persist_artifact(tenant_id: int, version: str, model, feature_cols: List[str]) -> None:
    artifacts_dir = os.environ.get("ARTIFACTS_DIR", "/app/artifacts")
    try:
        target_dir = Path(artifacts_dir) / f"tenant_{tenant_id}"
        target_dir.mkdir(parents=True, exist_ok=True)
        joblib.dump(
            {"version": version, "model": model, "features": feature_cols},
            target_dir / f"{version}.joblib",
        )
    except OSError:
        # Artifact caching is best-effort; never fail training if volume is read-only in tests
        pass


def train_and_forecast(request: ForecastRequest) -> ForecastResponse:
    as_of_date = request.asOfDate or (
        max((r.date for r in request.dailySales), default=date.today() - timedelta(days=1))
    )
    version = f"hgb-{datetime.now(timezone.utc).strftime('%Y%m%d%H%M%S')}"

    eligible_sku_ids, cold_start_sku_ids = split_cold_start(
        request.dailySales, request.skus, as_of_date
    )
    if not eligible_sku_ids:
        return ForecastResponse(
            modelVersion=version,
            metrics=ForecastMetrics(
                rmse=0.0,
                mae=0.0,
                wape=0.0,
                baselineRmse=0.0,
                baselineMae=0.0,
                baselineWape=0.0,
                trainingRows=0,
                skuCount=0,
                historyDays=0,
            ),
            featureImportance=[],
            backtestSeries=[],
            coldStartSkuIds=cold_start_sku_ids,
            forecasts=[],
        )

    panel_df, sku_to_idx, history_days = build_panel(
        request.dailySales, request.skus, eligible_sku_ids, as_of_date
    )
    include_annual = history_days >= ANNUAL_SEASONALITY_MIN_DAYS
    enriched_df, feature_cols = build_feature_matrix(
        panel_df, request.campaignDates, include_annual=include_annual
    )

    effective_backtest_days = min(request.backtestDays, max(7, history_days // 4))
    train_df, val_df, cutoff_date = chronological_split(enriched_df, effective_backtest_days)

    if train_df.empty or val_df.empty:
        # Not enough span for holdout split; evaluate in-sample safely
        train_df = enriched_df
        val_df = enriched_df
        cutoff_date = enriched_df["date"].max()

    X_train = train_df[feature_cols]
    y_train = train_df["quantity"].to_numpy(dtype=np.float64)
    X_val = val_df[feature_cols]
    y_val = val_df["quantity"].to_numpy(dtype=np.float64)

    eval_model = _fit_model(X_train, y_train)
    val_preds = np.clip(eval_model.predict(X_val), 0.0, None)
    base_preds = baseline_ma7(train_df, val_df, cutoff_date)

    rmse, mae, wape = _compute_metrics(y_val, val_preds)
    base_rmse, base_mae, base_wape = _compute_metrics(y_val, base_preds)

    importances = compute_feature_importance(eval_model, X_val, y_val, feature_cols)

    # Aggregate 14-day backtest curve across all eligible SKUs per date for clean UI visualization
    backtest_frame = pd.DataFrame(
        {
            "date": val_df["date"].to_numpy(),
            "actual": y_val,
            "predicted": val_preds,
            "baseline": base_preds,
        }
    )
    daily_bt = (
        backtest_frame.groupby("date", as_index=False)[["actual", "predicted", "baseline"]]
        .sum()
        .sort_values("date")
    )
    backtest_series = [
        BacktestPoint(
            date=row.date,
            actual=round(float(row.actual), 2),
            predicted=round(float(row.predicted), 2),
            baseline=round(float(row.baseline), 2),
        )
        for row in daily_bt.itertuples(index=False)
    ]

    # Retrain on full history [1 .. T] for production future forecasts
    X_full = enriched_df[feature_cols]
    y_full = enriched_df["quantity"].to_numpy(dtype=np.float64)
    final_model = _fit_model(X_full, y_full)
    _persist_artifact(request.tenantId, version, final_model, feature_cols)

    sku_meta_map = {s.skuId: s for s in request.skus}
    forecasts = recursive_forecast(
        model=final_model,
        panel_df=panel_df,
        sku_meta_map=sku_meta_map,
        sku_to_idx=sku_to_idx,
        as_of_date=as_of_date,
        horizon_days=request.horizonDays,
        campaign_dates=request.campaignDates,
        include_annual=include_annual,
        feature_cols=feature_cols,
    )

    return ForecastResponse(
        modelVersion=version,
        metrics=ForecastMetrics(
            rmse=rmse,
            mae=mae,
            wape=wape,
            baselineRmse=base_rmse,
            baselineMae=base_mae,
            baselineWape=base_wape,
            trainingRows=int(len(enriched_df)),
            skuCount=len(eligible_sku_ids),
            historyDays=history_days,
        ),
        featureImportance=importances,
        backtestSeries=backtest_series,
        coldStartSkuIds=cold_start_sku_ids,
        forecasts=forecasts,
    )
