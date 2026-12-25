package com.smartomni.ai.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smartomni.ai.dto.forecast.ForecastTrainRequest;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class PythonAiServiceClientTest {

    @Test
    void trainDemandForecast_serializesLocalDatesAsIsoStrings_evenWhenMapperUsesTimestamps() throws Exception {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        String responseJson = """
                {
                  "modelVersion": "hgb-20261219055133",
                  "algorithm": "HIST_GBDT_GLOBAL",
                  "metrics": {
                    "rmse": 0.5,
                    "mae": 0.3,
                    "wape": 0.125,
                    "baselineRmse": 0.8,
                    "baselineMae": 0.4,
                    "baselineWape": 0.2,
                    "trainingRows": 100,
                    "skuCount": 1,
                    "historyDays": 30
                  },
                  "featureImportance": [
                    {
                      "feature": "sku_idx",
                      "importance": 0.4
                    }
                  ],
                  "backtestSeries": [
                    {
                      "date": "2026-12-18",
                      "actual": 10.0,
                      "predicted": 9.8,
                      "baseline": 8.5
                    }
                  ],
                  "coldStartSkuIds": [],
                  "forecasts": [
                    {
                      "skuId": 101,
                      "forecastDate": "2026-12-19",
                      "predictedQuantity": 0.3525,
                      "recommendedReorderQty": 0
                    }
                  ]
                }
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/forecast/demand", exchange -> {
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            capturedBody.set(new String(reqBytes, StandardCharsets.UTF_8));
            byte[] respBytes = responseJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, respBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(respBytes);
            }
        });
        server.start();

        try {
            ObjectMapper timestampMapper = new ObjectMapper()
                    .registerModule(new JavaTimeModule())
                    .enable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            PythonAiServiceClient client = new PythonAiServiceClient(baseUrl, timestampMapper);

            ForecastTrainRequest request = new ForecastTrainRequest(
                    1L,
                    60,
                    14,
                    LocalDate.of(2026, 12, 18),
                    List.of(LocalDate.of(2026, 12, 12)),
                    List.of(new ForecastTrainRequest.SkuMetadata(101L, 199000.0, 20, 7, 3, null, 1)),
                    List.of(new ForecastTrainRequest.DailySaleRecord(101L, LocalDate.of(2026, 12, 17), 4))
            );

            ForecastTrainResponse response = client.trainDemandForecast(request);

            assertThat(capturedBody.get())
                    .contains("\"asOfDate\":\"2026-12-18\"")
                    .contains("\"campaignDates\":[\"2026-12-12\"]")
                    .contains("\"date\":\"2026-12-17\"")
                    .doesNotContain("[2026,12,18]");
            assertThat(response.algorithm()).isEqualTo("HIST_GBDT_GLOBAL");
            assertThat(response.backtestSeries()).hasSize(1);
            assertThat(response.backtestSeries().get(0).date()).isEqualTo(LocalDate.of(2026, 12, 18));
            assertThat(response.forecasts()).hasSize(1);
            assertThat(response.forecasts().get(0).forecastDate()).isEqualTo(LocalDate.of(2026, 12, 19));
            assertThat(response.forecasts().get(0).predictedQuantity()).isEqualByComparingTo("0.3525");
        } finally {
            server.stop(0);
        }
    }
}
