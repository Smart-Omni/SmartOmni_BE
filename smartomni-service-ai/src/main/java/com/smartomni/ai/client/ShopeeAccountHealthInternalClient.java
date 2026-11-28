package com.smartomni.ai.client;

import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.security.JwtTokenProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.util.List;

@Slf4j
@Component
public class ShopeeAccountHealthInternalClient {

    public record Snapshot(
            String state,
            String unavailableReason,
            Integer overallRating,
            Integer fulfillmentFailed,
            Integer listingFailed,
            Integer customerServiceFailed,
            List<MetricItem> metrics,
            List<PenaltyRecord> penaltyPoints,
            int totalPenaltyPoints,
            List<PunishmentRecord> ongoingPunishments,
            List<LateOrderRecord> lateOrders,
            int totalLateOrders
    ) {
        public static Snapshot unavailable(String reason) {
            return new Snapshot("UNAVAILABLE", reason, null, null, null, null,
                    List.of(), List.of(), 0, List.of(), List.of(), 0);
        }
    }

    public record MetricItem(
            long metricId,
            int metricType,
            String metricName,
            BigDecimal currentPeriod,
            BigDecimal lastPeriod,
            int unit,
            BigDecimal targetValue,
            String targetComparator,
            Integer affectedCount
    ) {}

    public record PenaltyRecord(
            long referenceId,
            int violationType,
            int originalPointNum,
            int latestPointNum,
            long issueTime
    ) {}

    public record PunishmentRecord(
            long referenceId,
            int punishmentType,
            int reason,
            long issueTime,
            long startTime,
            long endTime,
            Integer listingLimit,
            String orderLimit
    ) {}

    public record LateOrderRecord(
            String orderSn,
            long shippingDeadline,
            int lateByDays
    ) {}

    private final JwtTokenProvider jwtTokenProvider;
    private final String integrationBaseUrl;
    private final RestTemplate restTemplate;

    public ShopeeAccountHealthInternalClient(
            JwtTokenProvider jwtTokenProvider,
            @Value("${smartomni.services.integration-url:http://localhost:8086}") String integrationBaseUrl) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.integrationBaseUrl = integrationBaseUrl.replaceAll("/+$", "");
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);
        factory.setReadTimeout(10_000);
        this.restTemplate = new RestTemplate(factory);
    }

    public Snapshot fetchSnapshot(Long tenantId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtTokenProvider.generateToken(0L, "INTERNAL_SERVICE", tenantId));
        try {
            ResponseEntity<ApiResponse<Snapshot>> response = restTemplate.exchange(
                    integrationBaseUrl + "/internal/integrations/shopee/account-health",
                    HttpMethod.GET,
                    new HttpEntity<>(headers),
                    new ParameterizedTypeReference<>() {}
            );
            ApiResponse<Snapshot> body = response.getBody();
            if (body == null || body.getData() == null) {
                return Snapshot.unavailable("Không nhận được phản hồi từ dịch vụ tích hợp Shopee.");
            }
            return body.getData();
        } catch (Exception ex) {
            log.warn("Failed to call internal Shopee AccountHealth for tenantId={}: {}", tenantId, ex.getMessage());
            return Snapshot.unavailable("Không thể kết nối tới dịch vụ tích hợp Shopee.");
        }
    }
}
