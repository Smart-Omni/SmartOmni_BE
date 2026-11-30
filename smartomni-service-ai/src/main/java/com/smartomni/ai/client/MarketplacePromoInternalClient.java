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
import java.time.Instant;
import java.util.List;

/**
 * Service-to-service client calling {@code smartomni-service-integration} for read-only
 * live marketplace promotions (Shopee discounts/vouchers, TikTok coupons) and Shopee engagement/reviews.
 */
@Slf4j
@Component
public class MarketplacePromoInternalClient {

    public record PromotionsEnvelope(List<LivePromotionItem> promotions) {}

    public record LivePromotionItem(
            String externalKey,
            String platform,
            String promoType,
            String name,
            String code,
            String status,
            Instant startTime,
            Instant endTime,
            BigDecimal discountPercent,
            BigDecimal discountAmount,
            Integer usageQuantity,
            Integer currentUsage,
            boolean livestream
    ) {}

    public record EngagementEnvelope(
            List<ProductMetricItem> items,
            List<ReviewCommentItem> recentComments
    ) {
        public static EngagementEnvelope empty() {
            return new EngagementEnvelope(List.of(), List.of());
        }
    }

    public record ProductMetricItem(
            long itemId,
            long views,
            long likes,
            long sale,
            BigDecimal ratingStar,
            int commentCount
    ) {}

    public record ReviewCommentItem(
            long commentId,
            long itemId,
            String orderSn,
            int ratingStar,
            String comment,
            long createTime
    ) {}

    private final JwtTokenProvider jwtTokenProvider;
    private final String integrationBaseUrl;
    private final RestTemplate restTemplate;

    public MarketplacePromoInternalClient(
            JwtTokenProvider jwtTokenProvider,
            @Value("${smartomni.services.integration-url:http://localhost:8086}") String integrationBaseUrl) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.integrationBaseUrl = integrationBaseUrl.replaceAll("/+$", "");
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2_000);
        factory.setReadTimeout(6_000);
        this.restTemplate = new RestTemplate(factory);
    }

    public List<LivePromotionItem> fetchLivePromotions(Long tenantId) {
        if (tenantId == null) return List.of();
        HttpHeaders headers = internalHeaders(tenantId);
        try {
            ResponseEntity<ApiResponse<PromotionsEnvelope>> response = restTemplate.exchange(
                    integrationBaseUrl + "/internal/integrations/marketplace/promotions",
                    HttpMethod.GET,
                    new HttpEntity<>(headers),
                    new ParameterizedTypeReference<>() {}
            );
            ApiResponse<PromotionsEnvelope> body = response.getBody();
            if (body == null || body.getData() == null || body.getData().promotions() == null) {
                return List.of();
            }
            return body.getData().promotions();
        } catch (Exception ex) {
            log.debug("Live marketplace promotions unavailable for tenantId={}: {}", tenantId, ex.getMessage());
            return List.of();
        }
    }

    public EngagementEnvelope fetchEngagement(Long tenantId) {
        if (tenantId == null) return EngagementEnvelope.empty();
        HttpHeaders headers = internalHeaders(tenantId);
        try {
            ResponseEntity<ApiResponse<EngagementEnvelope>> response = restTemplate.exchange(
                    integrationBaseUrl + "/internal/integrations/marketplace/engagement",
                    HttpMethod.GET,
                    new HttpEntity<>(headers),
                    new ParameterizedTypeReference<>() {}
            );
            ApiResponse<EngagementEnvelope> body = response.getBody();
            if (body == null || body.getData() == null) {
                return EngagementEnvelope.empty();
            }
            return body.getData();
        } catch (Exception ex) {
            log.debug("Shopee engagement unavailable for tenantId={}: {}", tenantId, ex.getMessage());
            return EngagementEnvelope.empty();
        }
    }

    private HttpHeaders internalHeaders(Long tenantId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtTokenProvider.generateToken(0L, "INTERNAL_SERVICE", tenantId));
        return headers;
    }
}
