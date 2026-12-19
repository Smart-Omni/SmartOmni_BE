from __future__ import annotations

import math
from datetime import date, timedelta
from typing import Iterable, List, Set, Tuple

import numpy as np
import pandas as pd

from app.schemas import DailySaleRecord, SkuMetadata

COLD_START_MIN_DAYS = 14
ANNUAL_SEASONALITY_MIN_DAYS = 365

BASE_FEATURE_COLUMNS: List[str] = [
    "sku_idx",
    "base_price",
    "day_of_week",
    "is_weekend",
    "day_of_month",
    "is_payday",
    "is_double_day",
    "is_campaign_day",
    "days_to_next_campaign",
    "lag_1",
    "lag_7",
    "lag_14",
    "rolling_mean_7",
    "rolling_mean_14",
    "rolling_mean_28",
    "rolling_std_7",
    "days_since_last_sale",
]

ANNUAL_FEATURE_COLUMNS: List[str] = [
    "month",
    "week_of_year",
    "sin_doy",
    "cos_doy",
    "lag_365",
]


def is_double_day(d: date) -> bool:
    return d.month == d.day and 1 <= d.month <= 12


def is_payday(d: date) -> bool:
    return d.day >= 25 or d.day <= 5


def build_campaign_date_set(
    start_date: date,
    end_date: date,
    explicit_campaigns: Iterable[date],
) -> Set[date]:
    campaigns: Set[date] = set(explicit_campaigns)
    for year in range(start_date.year, end_date.year + 2):
        for month in range(1, 13):
            campaigns.add(date(year, month, month))
    return campaigns


def days_to_next_campaign(d: date, sorted_campaigns: List[date], cap: int = 30) -> int:
    for c in sorted_campaigns:
        if c >= d:
            diff = (c - d).days
            return min(diff, cap)
    return cap


def split_cold_start(
    daily_sales: List[DailySaleRecord],
    skus: List[SkuMetadata],
    as_of_date: date,
    min_history_days: int = COLD_START_MIN_DAYS,
) -> Tuple[List[int], List[int]]:
    """
    Separate SKUs into eligible (>= min_history_days since first observed sale)
    and cold-start SKUs (< min_history_days or no sales).
    """
    first_sale_by_sku: dict[int, date] = {}
    for rec in daily_sales:
        if rec.quantity <= 0 or rec.date > as_of_date:
            continue
        prev = first_sale_by_sku.get(rec.skuId)
        if prev is None or rec.date < prev:
            first_sale_by_sku[rec.skuId] = rec.date

    all_sku_ids = sorted({s.skuId for s in skus} | set(first_sale_by_sku.keys()))
    eligible: List[int] = []
    cold_start: List[int] = []

    for sku_id in all_sku_ids:
        first_dt = first_sale_by_sku.get(sku_id)
        if first_dt is None:
            cold_start.append(sku_id)
            continue
        age_days = (as_of_date - first_dt).days + 1
        if age_days >= min_history_days:
            eligible.append(sku_id)
        else:
            cold_start.append(sku_id)

    return eligible, cold_start


def build_panel(
    daily_sales: List[DailySaleRecord],
    skus: List[SkuMetadata],
    eligible_sku_ids: List[int],
    as_of_date: date,
) -> Tuple[pd.DataFrame, dict[int, int], int]:
    """
    Build a continuous zero-filled (sku_id, date) panel up to as_of_date.
    Returns (panel_df, sku_to_idx, total_history_days).
    """
    if not eligible_sku_ids:
        return pd.DataFrame(), {}, 0

    price_by_sku = {s.skuId: float(s.basePrice) for s in skus}
    eligible_set = set(eligible_sku_ids)

    agg: dict[Tuple[int, date], int] = {}
    first_by_sku: dict[int, date] = {}
    global_min_date: date | None = None

    for rec in daily_sales:
        if rec.skuId not in eligible_set or rec.date > as_of_date:
            continue
        key = (rec.skuId, rec.date)
        agg[key] = agg.get(key, 0) + int(rec.quantity)
        if rec.quantity > 0:
            prev = first_by_sku.get(rec.skuId)
            if prev is None or rec.date < prev:
                first_by_sku[rec.skuId] = rec.date
        if global_min_date is None or rec.date < global_min_date:
            global_min_date = rec.date

    if global_min_date is None:
        return pd.DataFrame(), {}, 0

    total_history_days = (as_of_date - global_min_date).days + 1
    sku_to_idx = {sku_id: idx for idx, sku_id in enumerate(sorted(eligible_sku_ids))}

    rows = []
    for sku_id in sorted(eligible_sku_ids):
        sku_start = first_by_sku.get(sku_id, global_min_date)
        sku_idx = sku_to_idx[sku_id]
        base_price = price_by_sku.get(sku_id, 0.0)
        cur = sku_start
        while cur <= as_of_date:
            rows.append(
                {
                    "sku_id": sku_id,
                    "sku_idx": sku_idx,
                    "base_price": base_price,
                    "date": cur,
                    "quantity": agg.get((sku_id, cur), 0),
                }
            )
            cur += timedelta(days=1)

    df = pd.DataFrame(rows)
    df.sort_values(["sku_id", "date"], inplace=True, ignore_index=True)
    return df, sku_to_idx, total_history_days


def add_calendar_features(
    df: pd.DataFrame,
    campaign_dates: Iterable[date],
    include_annual: bool = False,
) -> pd.DataFrame:
    if df.empty:
        return df

    min_d = df["date"].min()
    max_d = df["date"].max()
    campaign_set = build_campaign_date_set(min_d, max_d, campaign_dates)
    sorted_campaigns = sorted(campaign_set)

    unique_dates = sorted(df["date"].unique())
    cal_rows = []
    for d in unique_dates:
        dow = d.weekday()
        doy = d.timetuple().tm_yday
        row = {
            "date": d,
            "day_of_week": dow,
            "is_weekend": 1 if dow >= 5 else 0,
            "day_of_month": d.day,
            "is_payday": 1 if is_payday(d) else 0,
            "is_double_day": 1 if is_double_day(d) else 0,
            "is_campaign_day": 1 if d in campaign_set else 0,
            "days_to_next_campaign": days_to_next_campaign(d, sorted_campaigns),
        }
        if include_annual:
            angle = 2.0 * math.pi * doy / 365.25
            row["month"] = d.month
            row["week_of_year"] = int(d.isocalendar().week)
            row["sin_doy"] = math.sin(angle)
            row["cos_doy"] = math.cos(angle)
        cal_rows.append(row)

    cal_df = pd.DataFrame(cal_rows)
    return df.merge(cal_df, on="date", how="left")


def _compute_days_since_last_sale(quantities: np.ndarray) -> np.ndarray:
    """Strictly causal: for index t, returns days since last strictly earlier positive sale."""
    n = len(quantities)
    out = np.zeros(n, dtype=np.float64)
    last_sale_idx = -1
    for i in range(n):
        if last_sale_idx == -1:
            out[i] = float(min(i + 1, 365))
        else:
            out[i] = float(min(i - last_sale_idx, 365))
        if quantities[i] > 0:
            last_sale_idx = i
    return out


def add_lag_rolling_features(
    df: pd.DataFrame,
    include_annual: bool = False,
) -> pd.DataFrame:
    """
    Compute strictly causal lag and rolling features per SKU.
    Every value at day t uses only quantities from days <= t - 1.
    """
    if df.empty:
        return df

    df = df.sort_values(["sku_id", "date"]).reset_index(drop=True)
    grouped = df.groupby("sku_id", sort=False)["quantity"]
    shifted = grouped.shift(1)

    df["lag_1"] = shifted.fillna(0.0)
    df["lag_7"] = grouped.shift(7).fillna(0.0)
    df["lag_14"] = grouped.shift(14).fillna(0.0)

    # Rolling statistics over strictly past values (shifted by 1)
    shifted_by_sku = df.assign(_s1=shifted).groupby("sku_id", sort=False)["_s1"]
    df["rolling_mean_7"] = shifted_by_sku.transform(
        lambda s: s.rolling(window=7, min_periods=1).mean()
    ).fillna(0.0)
    df["rolling_mean_14"] = shifted_by_sku.transform(
        lambda s: s.rolling(window=14, min_periods=1).mean()
    ).fillna(0.0)
    df["rolling_mean_28"] = shifted_by_sku.transform(
        lambda s: s.rolling(window=28, min_periods=1).mean()
    ).fillna(0.0)
    df["rolling_std_7"] = shifted_by_sku.transform(
        lambda s: s.rolling(window=7, min_periods=2).std(ddof=0)
    ).fillna(0.0)

    days_since = np.zeros(len(df), dtype=np.float64)
    for _, idx in df.groupby("sku_id", sort=False).groups.items():
        pos = np.asarray(idx)
        days_since[pos] = _compute_days_since_last_sale(df.loc[pos, "quantity"].to_numpy())
    df["days_since_last_sale"] = days_since

    if include_annual:
        df["lag_365"] = grouped.shift(365).fillna(0.0)

    return df


def feature_columns(include_annual: bool) -> List[str]:
    return BASE_FEATURE_COLUMNS + (ANNUAL_FEATURE_COLUMNS if include_annual else [])


def build_feature_matrix(
    df: pd.DataFrame,
    campaign_dates: Iterable[date],
    include_annual: bool,
) -> Tuple[pd.DataFrame, List[str]]:
    enriched = add_calendar_features(df, campaign_dates, include_annual=include_annual)
    enriched = add_lag_rolling_features(enriched, include_annual=include_annual)
    cols = feature_columns(include_annual)
    return enriched, cols
