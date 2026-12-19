"""Stateless calculator over an authorized, aggregate-only core snapshot."""
from datetime import date
from decimal import Decimal, ROUND_HALF_UP
from typing import Annotated
from fastapi import FastAPI, Depends, HTTPException
from pydantic import BaseModel, Field, ConfigDict
from common import require_token

Money = Annotated[Decimal, Field(ge=0, max_digits=30, decimal_places=4)]
class Snapshot(BaseModel):
    model_config = ConfigDict(extra="forbid")
    startDate: date
    endDate: date
    months: int = Field(ge=1, le=24)
    daily: dict[date, Money] = Field(max_length=750)
    heatmap: dict[date, Annotated[int, Field(gt=0)]] = Field(max_length=750)
    currentCategories: dict[str, Money] = Field(max_length=1000)
    previousCategories: dict[str, Money] = Field(max_length=1000)
    currentYear: Money
    previousYear: Money

app = FastAPI(title="SEM Analytics", docs_url=None, redoc_url=None, openapi_url=None)

@app.get("/health")
def health():
    return {"status": "ok"}

def rounded(value, scale="0.01"):
    return value.quantize(Decimal(scale), rounding=ROUND_HALF_UP)

def growth(current, previous, zero):
    return float(rounded((current - previous) / previous, "0.0001") * 100) if previous else zero

@app.post("/internal/v1/analytics", dependencies=[Depends(require_token)])
def analyze(s: Snapshot):
    days = (s.endDate - s.startDate).days + 1
    if not 1 <= days <= 733 or set(s.daily) != set(s.heatmap) or any(not s.startDate <= d <= s.endDate for d in s.daily):
        raise HTTPException(422, "Inconsistent aggregate snapshot")
    keys = sorted(s.daily)
    total = sum(s.daily.values(), Decimal(0))
    average = rounded(total / days)
    def point(d):
        return {"date": d.isoformat(), "amount": str(s.daily.get(d, Decimal(0)))}
    high = max(keys, key=s.daily.get) if keys else s.endDate
    low = min(keys, key=s.daily.get) if keys else s.endDate
    moving = []
    for i, d in enumerate(keys):
        window = keys[max(0, i-6):i+1]
        moving.append({"date": d.isoformat(), "value": str(rounded(sum(s.daily[k] for k in window) / len(window)))})
    return {"averageDailySpending": str(average), "highestSpendingDay": point(high),
            "lowestSpendingDay": point(low), "spendingVelocity": str(average),
            "movingAverage": moving, "expenseHeatmap": {d.isoformat(): n for d,n in s.heatmap.items()},
            "categoryGrowth": {k: growth(v, s.previousCategories.get(k, Decimal(0)), 100.0) for k,v in s.currentCategories.items()},
            "yearOverYearComparison": {"currentYearSpending": str(s.currentYear), "previousYearSpending": str(s.previousYear),
                                       "percentageChange": growth(s.currentYear, s.previousYear, 0.0)},
            "savingsTrend": [], "forecastNextMonthSpending": str(rounded(total / s.months) * Decimal("1.05"))}
