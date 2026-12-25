import csv
import math
import time
from collections import defaultdict
from datetime import date, timedelta
from pathlib import Path

import numpy as np
from fastapi.testclient import TestClient

from app.main import app
from app.schemas import DailySaleRecord, ForecastRequest, SkuMetadata
from app.trainer import train_and_forecast


def _build_synthetic_seasonal_request(num_skus: int = 12, num_days: int = 90) -> ForecastRequest:
    rng = np.random.default_rng(42)
    start = date(2026, 9, 1)
    as_of = start + timedelta(days=num_days - 1)
    campaign_dates = [date(2026, 9, 9), date(2026, 10, 10), date(2026, 11, 11), date(2026, 11, 25)]

    skus = []
    sales = []
    for s in range(1, num_skus + 1):
        base_rate = 2.0 + (s % 5) * 1.5
        skus.append(SkuMetadata(skuId=s, basePrice=150000 + s * 20000, availableStock=25, leadTimeDays=7, moq=5))
        for d_idx in range(num_days):
            cur = start + timedelta(days=d_idx)
            mult = 1.0
            if cur.weekday() >= 5:
                mult *= 1.75
            if cur.month == cur.day or cur in campaign_dates:
                mult *= 2.5
            if cur.day >= 25 or cur.day <= 5:
                mult *= 1.2
            expected = base_rate * mult
            qty = max(0, int(round(expected + rng.normal(0.0, 0.35))))
            sales.append(DailySaleRecord(skuId=s, date=cur, quantity=qty))

    return ForecastRequest(
        tenantId=1,
        horizonDays=60,
        backtestDays=14,
        asOfDate=as_of,
        campaignDates=campaign_dates,
        skus=skus,
        dailySales=sales,
    )


def test_synthetic_seasonal_benchmark_beats_ma7_baseline():
    req = _build_synthetic_seasonal_request()
    res = train_and_forecast(req)

    assert res.metrics.skuCount == 12
    assert res.metrics.historyDays == 90
    assert res.metrics.rmse <= res.metrics.baselineRmse * 0.80, (
        f"Expected ML RMSE ({res.metrics.rmse}) <= 80% of MA7 baseline ({res.metrics.baselineRmse})"
    )
    assert len(res.backtestSeries) == 14
    assert len(res.forecasts) == 12 * 60
    assert all(f.predictedQuantity >= 0 for f in res.forecasts)

    top_features = {item.feature for item in res.featureImportance[:5]}
    assert top_features & {"is_weekend", "day_of_week", "is_campaign_day", "is_double_day", "is_payday"}


def test_sparse_and_all_zero_skus_do_not_crash_or_predict_negative():
    as_of = date(2026, 12, 10)
    start = as_of - timedelta(days=39)
    # SKU 1 has only 2 intermittent sales; SKU 2 has zero sales (cold-start)
    sales = [
        DailySaleRecord(skuId=1, date=start, quantity=1),
        DailySaleRecord(skuId=1, date=start + timedelta(days=20), quantity=1),
    ]
    req = ForecastRequest(
        tenantId=9,
        horizonDays=14,
        backtestDays=7,
        asOfDate=as_of,
        skus=[SkuMetadata(skuId=1), SkuMetadata(skuId=2)],
        dailySales=sales,
    )
    res = train_and_forecast(req)

    assert res.coldStartSkuIds == [2]
    assert len(res.forecasts) == 14
    for f in res.forecasts:
        assert f.predictedQuantity >= 0
        assert not math.isnan(f.predictedQuantity)


def test_slow_moving_sku_preserves_fractional_daily_forecast():
    """SKUs selling < 0.5 units/day must keep fractional daily predictions instead of rounding to 0."""
    as_of = date(2026, 12, 15)
    num_days = 120
    start = as_of - timedelta(days=num_days - 1)
    # SKU 1 sells 1 unit every 4 days (~0.25 units/day), SKU 2 sells 1 unit every 5 days (~0.20 units/day)
    sales = []
    for d_idx in range(num_days):
        cur = start + timedelta(days=d_idx)
        if d_idx % 4 == 0:
            sales.append(DailySaleRecord(skuId=1, date=cur, quantity=1))
        if d_idx % 5 == 0:
            sales.append(DailySaleRecord(skuId=2, date=cur, quantity=1))

    req = ForecastRequest(
        tenantId=10,
        horizonDays=14,
        backtestDays=14,
        asOfDate=as_of,
        skus=[
            SkuMetadata(skuId=1, basePrice=189000, availableStock=2, leadTimeDays=7, moq=1),
            SkuMetadata(skuId=2, basePrice=229000, availableStock=50, leadTimeDays=7, moq=1),
        ],
        dailySales=sales,
    )
    res = train_and_forecast(req)

    sku1_points = [f for f in res.forecasts if f.skuId == 1]
    assert len(sku1_points) == 14
    lead7_sum = sum(f.predictedQuantity for f in sku1_points[:7])
    assert lead7_sum > 0.5, f"Expected non-zero fractional 7-day demand for ~0.25/day SKU, got {lead7_sum}"
    assert any(0.0 < f.predictedQuantity < 1.0 for f in sku1_points[:7])


def test_fastapi_http_contract_health_and_validation():
    client = TestClient(app)

    health = client.get("/health")
    assert health.status_code == 200
    assert health.json()["status"] == "ok"

    bad = client.post("/forecast/demand", json={"horizonDays": -5})
    assert bad.status_code == 422

    req = _build_synthetic_seasonal_request(num_skus=4, num_days=40)
    req.horizonDays = 14
    resp = client.post("/forecast/demand", json=req.model_dump(mode="json"))
    assert resp.status_code == 200
    body = resp.json()
    assert body["algorithm"] == "HIST_GBDT_GLOBAL"
    assert len(body["forecasts"]) == 4 * 14


def test_real_seed_manifest_smoke_and_speed():
    seed_csv = Path(__file__).resolve().parents[3] / "order-history-seed-manifest.csv"
    if not seed_csv.exists():
        return

    counts = defaultdict(int)
    sku_ids = {}
    with seed_csv.open(newline="", encoding="utf-8") as fh:
        reader = csv.DictReader(fh)
        for row in reader:
            if row.get("status") != "COMPLETED" or row.get("kind") != "SALE":
                continue
            dt = date.fromisoformat(row["order_date"])
            for code in (row.get("sku_codes") or "").split("|"):
                code = code.strip()
                if not code:
                    continue
                if code not in sku_ids:
                    sku_ids[code] = len(sku_ids) + 1
                counts[(sku_ids[code], dt)] += 1

    daily_sales = [
        DailySaleRecord(skuId=sid, date=dt, quantity=qty)
        for (sid, dt), qty in counts.items()
    ]
    skus = [SkuMetadata(skuId=sid, basePrice=250000, availableStock=20) for sid in sku_ids.values()]
    as_of = max(r.date for r in daily_sales)

    t0 = time.perf_counter()
    res = train_and_forecast(
        ForecastRequest(
            tenantId=1,
            horizonDays=60,
            backtestDays=14,
            asOfDate=as_of,
            skus=skus,
            dailySales=daily_sales,
        )
    )
    elapsed = time.perf_counter() - t0

    assert elapsed < 10.0, f"Training took too long: {elapsed:.2f}s"
    assert res.metrics.skuCount > 0
    assert math.isfinite(res.metrics.rmse)
    assert math.isfinite(res.metrics.baselineRmse)
    assert all(f.predictedQuantity >= 0 for f in res.forecasts)
