package com.smartomni.tenant.client;

import com.smartomni.common.security.JwtTokenProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * Internal HTTP client gọi sang smartomni-service-auth để thu hồi phiên khi Super Admin khóa Tenant (UC-26).
 * Sử dụng internal JWT với role INTERNAL_SERVICE (userId = 0) đồng bộ với chuẩn service-to-service của SmartOmni.
 */
@Slf4j
@Component
public class AuthInternalClient {

    private final JwtTokenProvider jwtTokenProvider;
    private final String authServiceBaseUrl;
    private final RestTemplate restTemplate;

    public AuthInternalClient(
            JwtTokenProvider jwtTokenProvider,
            @Value("${smartomni.services.auth-url:http://localhost:8081}") String authServiceBaseUrl) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.authServiceBaseUrl = authServiceBaseUrl.replaceAll("/+$", "");
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);
        factory.setReadTimeout(5_000);
        this.restTemplate = new RestTemplate(factory);
    }

    public void evictTenantSessions(Long tenantId) {
        if (tenantId == null) {
            return;
        }
        String url = authServiceBaseUrl + "/internal/auth/tenants/" + tenantId + "/evict";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(jwtTokenProvider.generateToken(0L, "INTERNAL_SERVICE", null));

        try {
            restTemplate.exchange(url, HttpMethod.POST, new HttpEntity<>(headers), Void.class);
            log.info("Called auth-service internal eviction successfully for tenantId={}", tenantId);
        } catch (Exception ex) {
            log.warn("Failed to call auth-service session eviction for tenantId={} (URL={}): {}",
                    tenantId, url, ex.getMessage());
        }
    }
}
