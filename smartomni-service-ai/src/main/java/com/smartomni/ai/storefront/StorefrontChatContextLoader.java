package com.smartomni.ai.storefront;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.smartomni.common.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads what the chatbot may know about a shop, through the same public endpoints the storefront uses
 * (tenant-service profile, catalog-service products). The chatbot therefore sees exactly what a shopper can see:
 * no cost price, SKU code, stock count or internal ids beyond the public product/variant ids.
 *
 * <p>The profile + product list is cached briefly per subdomain; a product detail is fetched per question.
 * Upstream failures degrade to an empty snapshot instead of failing the chat.
 */
@Slf4j
@Component
public class StorefrontChatContextLoader {

    private final RestTemplate restTemplate;
    private final String catalogBaseUrl;
    private final String tenantBaseUrl;
    private final StorefrontChatProperties properties;
    private final Clock clock;
    private final Map<String, CachedSnapshot> cache = new ConcurrentHashMap<>();

    @Autowired
    public StorefrontChatContextLoader(
            StorefrontChatProperties properties,
            @Value("${smartomni.services.catalog-url:http://localhost:8083}") String catalogBaseUrl,
            @Value("${smartomni.services.tenant-url:http://localhost:8082}") String tenantBaseUrl) {
        this(properties, catalogBaseUrl, tenantBaseUrl, defaultRestTemplate(), Clock.systemUTC());
    }

    StorefrontChatContextLoader(StorefrontChatProperties properties, String catalogBaseUrl, String tenantBaseUrl,
                                RestTemplate restTemplate, Clock clock) {
        this.properties = properties;
        this.catalogBaseUrl = catalogBaseUrl.replaceAll("/+$", "");
        this.tenantBaseUrl = tenantBaseUrl.replaceAll("/+$", "");
        this.restTemplate = restTemplate;
        this.clock = clock;
    }

    private static RestTemplate defaultRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2_000);
        factory.setReadTimeout(5_000);
        return new RestTemplate(factory);
    }

    /** Shop profile + newest products, cached for {@code cacheSeconds}. */
    public ShopSnapshot loadShop(String subdomain) {
        Instant now = clock.instant();
        CachedSnapshot cached = cache.get(subdomain);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.snapshot();
        }
        ShopSnapshot snapshot = new ShopSnapshot(fetchProfile(subdomain), fetchProducts(subdomain));
        if (cache.size() >= properties.getCacheMaxEntries()) {
            cache.values().removeIf(entry -> !entry.expiresAt().isAfter(now));
            if (cache.size() >= properties.getCacheMaxEntries()) {
                cache.clear();
            }
        }
        cache.put(subdomain, new CachedSnapshot(snapshot, now.plusSeconds(Math.max(0, properties.getCacheSeconds()))));
        return snapshot;
    }

    /** The product as the storefront shows it; empty when it is not this shop's, not visible, or unavailable. */
    public Optional<Product> loadProduct(String subdomain, long productId) {
        try {
            ResponseEntity<ApiResponse<Product>> response = restTemplate.exchange(
                    catalogBaseUrl + "/api/v1/products/public/by-subdomain/{subdomain}/{productId}",
                    HttpMethod.GET, null, new ParameterizedTypeReference<>() {}, subdomain, productId);
            return Optional.ofNullable(response.getBody()).map(ApiResponse::getData);
        } catch (HttpClientErrorException.NotFound ex) {
            return Optional.empty();
        } catch (Exception ex) {
            log.debug("Storefront product {} unavailable for chat: {}", productId, ex.getMessage());
            return Optional.empty();
        }
    }

    private StoreProfile fetchProfile(String subdomain) {
        try {
            ResponseEntity<ApiResponse<StoreProfile>> response = restTemplate.exchange(
                    tenantBaseUrl + "/api/v1/tenants/public/by-subdomain/{subdomain}",
                    HttpMethod.GET, null, new ParameterizedTypeReference<>() {}, subdomain);
            ApiResponse<StoreProfile> body = response.getBody();
            if (body != null && body.getData() != null) {
                return body.getData();
            }
        } catch (Exception ex) {
            log.debug("Storefront profile unavailable for chat ({}): {}", subdomain, ex.getMessage());
        }
        return new StoreProfile(subdomain, null, null);
    }

    private List<Product> fetchProducts(String subdomain) {
        int size = Math.max(1, Math.min(50, properties.getMaxProducts()));
        try {
            ResponseEntity<ApiResponse<ProductPage>> response = restTemplate.exchange(
                    catalogBaseUrl + "/api/v1/products/public/by-subdomain/{subdomain}?page=0&size={size}&sort=newest",
                    HttpMethod.GET, null, new ParameterizedTypeReference<>() {}, subdomain, size);
            ApiResponse<ProductPage> body = response.getBody();
            if (body != null && body.getData() != null && body.getData().content() != null) {
                return body.getData().content();
            }
        } catch (Exception ex) {
            log.debug("Storefront products unavailable for chat ({}): {}", subdomain, ex.getMessage());
        }
        return List.of();
    }

    void clearCache() {
        cache.clear();
    }

    private record CachedSnapshot(ShopSnapshot snapshot, Instant expiresAt) {}

    public record ShopSnapshot(StoreProfile profile, List<Product> products) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StoreProfile(String storeName, String supportPhone, String address) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProductPage(List<Product> content) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Product(Long id, String name, String description, List<Variant> variants) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Variant(Long id, String variantName, List<Offer> offers) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Offer(String platform, BigDecimal price, String currency, boolean available) {}
}
