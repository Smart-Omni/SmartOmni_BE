from datetime import date, timedelta

import numpy as np

from app.features import (
    ANNUAL_FEATURE_COLUMNS,
    BASE_FEATURE_COLUMNS,
    build_feature_matrix,
    build_panel,
    split_cold_start,
)
from app.schemas import DailySaleRecord, SkuMetadata


def _make_daily_sales(sku_id: int, start: date, days: int, qty: int = 2):
    return [
        DailySaleRecord(skuId=sku_id, date=start + timedelta(days=i), quantity=qty)
        for i in range(days)
    ]


def test_split_cold_start_separates_new_and_mature_skus():
    as_of = date(2026, 12, 14)
    sales = [
        DailySaleRecord(skuId=1, date=as_of - timedelta(days=29), quantity=3),  # 30d history -> eligible
        DailySaleRecord(skuId=2, date=as_of - timedelta(days=13), quantity=1),  # 14d history -> eligible
        DailySaleRecord(skuId=3, date=as_of - timedelta(days=5), quantity=5),   # 6d history -> cold start
    ]
    skus = [SkuMetadata(skuId=i) for i in (1, 2, 3, 4)]  # sku 4 has no sales

    eligible, cold_start = split_cold_start(sales, skus, as_of)

    assert eligible == [1, 2]
    assert cold_start == [3, 4]


def test_panel_zero_fills_missing_days():
    start = date(2026, 10, 1)
    as_of = date(2026, 10, 20)
    sales = [
        DailySaleRecord(skuId=10, date=start, quantity=4),
        DailySaleRecord(skuId=10, date=date(2026, 10, 10), quantity=6),
    ]
    panel, sku_to_idx, history_days = build_panel(sales, [SkuMetadata(skuId=10, basePrice=199000)], [10], as_of)

    assert history_days == 20
    assert sku_to_idx == {10: 0}
    assert len(panel) == 20
    assert int(panel["quantity"].sum()) == 10
    assert int((panel["quantity"] == 0).sum()) == 18


def test_no_data_leakage_mutating_day_t_leaves_features_at_day_t_unchanged():
    start = date(2026, 9, 1)
    as_of = start + timedelta(days=44)
    sales = _make_daily_sales(101, start, 45, qty=3)
    skus = [SkuMetadata(skuId=101, basePrice=250000)]

    panel_a, _, _ = build_panel(sales, skus, [101], as_of)
    feat_a, cols = build_feature_matrix(panel_a, [], include_annual=False)

    # Mutate quantity on target day T (the final day) to 10,000
    sales_mutated = list(sales)
    sales_mutated[-1] = DailySaleRecord(skuId=101, date=as_of, quantity=10000)
    panel_b, _, _ = build_panel(sales_mutated, skus, [101], as_of)
    feat_b, _ = build_feature_matrix(panel_b, [], include_annual=False)

    row_a = feat_a.loc[feat_a["date"] == as_of, cols].to_numpy(dtype=np.float64)
    row_b = feat_b.loc[feat_b["date"] == as_of, cols].to_numpy(dtype=np.float64)

    assert np.allclose(row_a, row_b), "Feature vector at day T must not depend on quantity at day T!"


def test_annual_seasonality_activates_only_when_history_reaches_365_days():
    start_short = date(2026, 9, 1)
    as_of_short = start_short + timedelta(days=89)
    panel_short, _, days_short = build_panel(
        _make_daily_sales(1, start_short, 90, qty=2), [SkuMetadata(skuId=1)], [1], as_of_short
    )
    _, cols_short = build_feature_matrix(panel_short, [], include_annual=(days_short >= 365))
    assert cols_short == BASE_FEATURE_COLUMNS

    start_long = date(2025, 12, 1)
    as_of_long = start_long + timedelta(days=369)
    panel_long, _, days_long = build_panel(
        _make_daily_sales(1, start_long, 370, qty=2), [SkuMetadata(skuId=1)], [1], as_of_long
    )
    _, cols_long = build_feature_matrix(panel_long, [], include_annual=(days_long >= 365))
    assert days_long >= 365
    assert cols_long == BASE_FEATURE_COLUMNS + ANNUAL_FEATURE_COLUMNS
