package com.smartomni.ai.storefront;

import com.smartomni.ai.storefront.StorefrontChatContextLoader.ShopSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class StorefrontChatContextLoaderTest {

    private static final String PROFILE_URL = "http://tenant:8082/api/v1/tenants/public/by-subdomain/apple";
    private static final String LIST_URL = "http://catalog:8083/api/v1/products/public/by-subdomain/apple?page=0&size=50&sort=newest";

    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
    private final StorefrontChatContextLoader loader = new StorefrontChatContextLoader(new StorefrontChatProperties(),
            "http://catalog:8083/", "http://tenant:8082", restTemplate,
            Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC));

    @Test
    void loadsProfileAndProductsOnceThenServesFromCache() {
        server.expect(once(), requestTo(PROFILE_URL)).andRespond(withSuccess("""
                {"success":true,"data":{"subdomain":"apple","storeName":"Apple Store VN","supportPhone":"0909","address":"Q1","primaryColor":"#000"}}
                """, MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(LIST_URL)).andRespond(withSuccess("""
                {"success":true,"data":{"content":[{"id":12,"name":"Áo thun","description":"<p>x</p>","imageUrl":"u",
                  "variants":[{"id":101,"variantName":"M","offers":[{"platform":"shopee","price":150000,"currency":"VND","available":true,"url":"https://s"}]}]}],
                  "page":{"size":50,"number":0,"totalElements":1,"totalPages":1}}}
                """, MediaType.APPLICATION_JSON));

        ShopSnapshot first = loader.loadShop("apple");
        ShopSnapshot second = loader.loadShop("apple");

        server.verify();
        assertSame(first, second);
        assertEquals("Apple Store VN", first.profile().storeName());
        assertEquals(1, first.products().size());
        assertEquals("shopee", first.products().get(0).variants().get(0).offers().get(0).platform());
    }

    @Test
    void upstreamFailuresDegradeToAnEmptySnapshot() {
        server.expect(requestTo(PROFILE_URL)).andRespond(withServerError());
        server.expect(requestTo(LIST_URL)).andRespond(withServerError());

        ShopSnapshot snapshot = loader.loadShop("apple");

        assertEquals("apple", snapshot.profile().storeName());
        assertTrue(snapshot.products().isEmpty());
    }

    @Test
    void productOfAnotherShopIsEmpty() {
        server.expect(requestTo("http://catalog:8083/api/v1/products/public/by-subdomain/apple/999"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertTrue(loader.loadProduct("apple", 999L).isEmpty());
    }
}
