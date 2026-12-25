package com.smartomni.ai.dto;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

@Getter
@Setter
public class ForecastResultDto {
    private Long skuId;
    private LocalDate forecastDate;
    private BigDecimal predictedQuantity;
    private Integer recommendedReorderQty;
    private BigDecimal rmse;
    private String modelVersion;
}
