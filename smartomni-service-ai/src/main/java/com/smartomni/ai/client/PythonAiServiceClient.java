package com.smartomni.ai.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.smartomni.ai.dto.RecommendationResultDto;
import com.smartomni.ai.dto.forecast.ForecastTrainRequest;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse;
import com.smartomni.common.exception.BusinessException;
import io.netty.channel.ChannelOption;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.json.Jackson2JsonDecoder;
import org.springframework.http.codec.json.Jackson2JsonEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;
import java.util.List;

/**
 * Client calling the lightweight Python FastAPI forecasting microservice
 * ({@code smartomni-ai-python}) over the private Docker network.
 */
@Slf4j
@Component
public class PythonAiServiceClient {

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(60);
    private static final int MAX_BUFFER_BYTES = 8 * 1024 * 1024;

    private final WebClient webClient;

    @Autowired
    public PythonAiServiceClient(
            @Value("${smartomni.ai-python-service.base-url}") String baseUrl,
            ObjectMapper objectMapper) {
        ObjectMapper isoMapper = objectMapper.copy()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MS)
                .responseTimeout(RESPONSE_TIMEOUT);

        ExchangeStrategies strategies = ExchangeStrategies.builder()
                .codecs(cfg -> {
                    cfg.defaultCodecs().maxInMemorySize(MAX_BUFFER_BYTES);
                    cfg.defaultCodecs().jackson2JsonEncoder(new Jackson2JsonEncoder(isoMapper, MediaType.APPLICATION_JSON));
                    cfg.defaultCodecs().jackson2JsonDecoder(new Jackson2JsonDecoder(isoMapper, MediaType.APPLICATION_JSON));
                })
                .build();

        this.webClient = WebClient.builder()
                .baseUrl(baseUrl)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .exchangeStrategies(strategies)
                .build();
    }

    PythonAiServiceClient(WebClient webClient) {
        this.webClient = webClient;
    }

    /** UC-14/UC-35: Send tenant daily sales panel to Python service for training & 60-day forecasting. */
    public ForecastTrainResponse trainDemandForecast(ForecastTrainRequest request) {
        try {
            ForecastTrainResponse response = webClient.post()
                    .uri("/forecast/demand")
                    .bodyValue(request)
                    .retrieve()
                    .bodyToMono(ForecastTrainResponse.class)
                    .block(RESPONSE_TIMEOUT.plusSeconds(5));
            if (response == null) {
                throw new BusinessException(
                        "Dich vu AI du bao khong tra ve ket qua.",
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "AI_ENGINE_UNAVAILABLE");
            }
            return response;
        } catch (BusinessException ex) {
            throw ex;
        } catch (WebClientResponseException ex) {
            log.warn("Python AI service returned HTTP {} for tenant={}: {}",
                    ex.getStatusCode().value(), request.tenantId(), ex.getResponseBodyAsString());
            throw new BusinessException(
                    "Dich vu AI du bao gap loi xu ly (HTTP " + ex.getStatusCode().value() + ").",
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_ENGINE_UNAVAILABLE");
        } catch (Exception ex) {
            log.warn("Python AI service unreachable for tenant={}: {}", request.tenantId(), ex.getMessage());
            throw new BusinessException(
                    "Dich vu AI du bao hien khong kha dung hoac qua thoi gian phan hoi.",
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_ENGINE_UNAVAILABLE");
        }
    }

    /** UC-07/UC-36: Request cosine similarity recommendations for top-N related SKUs. */
    public List<RecommendationResultDto> requestRecommendations(Long tenantId, Long skuId) {
        return webClient.get()
                .uri(uriBuilder -> uriBuilder.path("/recommendations")
                        .queryParam("tenantId", tenantId)
                        .queryParam("skuId", skuId)
                        .build())
                .retrieve()
                .bodyToFlux(RecommendationResultDto.class)
                .collectList()
                .block();
    }
}
