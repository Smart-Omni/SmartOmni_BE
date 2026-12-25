from datetime import date
from typing import List, Optional

from pydantic import BaseModel, Field


class SkuMetadata(BaseModel):
    skuId: int
    basePrice: float = Field(default=0.0, ge=0.0)
    availableStock: int = Field(default=0, ge=0)
    leadTimeDays: int = Field(default=7, ge=1, le=180)
    safetyStockDays: int = Field(default=3, ge=0, le=90)
    safetyStockUnits: Optional[int] = Field(default=None, ge=0)
    moq: int = Field(default=1, ge=1)


class DailySaleRecord(BaseModel):
    skuId: int
    date: date
    quantity: int = Field(ge=0)


class ForecastRequest(BaseModel):
    tenantId: int
    horizonDays: int = Field(default=60, ge=1, le=90)
    backtestDays: int = Field(default=14, ge=7, le=30)
    asOfDate: Optional[date] = None
    campaignDates: List[date] = Field(default_factory=list)
    skus: List[SkuMetadata] = Field(default_factory=list)
    dailySales: List[DailySaleRecord] = Field(default_factory=list)


class ForecastMetrics(BaseModel):
    rmse: float
    mae: float
    wape: float
    baselineRmse: float
    baselineMae: float
    baselineWape: float
    trainingRows: int
    skuCount: int
    historyDays: int


class FeatureImportanceItem(BaseModel):
    feature: str
    importance: float


class BacktestPoint(BaseModel):
    date: date
    actual: float
    predicted: float
    baseline: float


class SkuForecastPoint(BaseModel):
    skuId: int
    forecastDate: date
    predictedQuantity: float
    recommendedReorderQty: int


class ForecastResponse(BaseModel):
    modelVersion: str
    algorithm: str = "HIST_GBDT_GLOBAL"
    metrics: ForecastMetrics
    featureImportance: List[FeatureImportanceItem]
    backtestSeries: List[BacktestPoint]
    coldStartSkuIds: List[int]
    forecasts: List[SkuForecastPoint]
