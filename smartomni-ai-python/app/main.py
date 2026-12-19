from fastapi import FastAPI

from app.schemas import ForecastRequest, ForecastResponse
from app.trainer import train_and_forecast

app = FastAPI(
    title="SmartOmni AI Forecasting Service",
    version="1.0.0",
    docs_url=None,
    redoc_url=None,
)


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok", "service": "smartomni-ai-python"}


@app.post("/forecast/demand", response_model=ForecastResponse)
def forecast_demand(payload: ForecastRequest) -> ForecastResponse:
    return train_and_forecast(payload)
