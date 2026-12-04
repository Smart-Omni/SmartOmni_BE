package com.smartomni.ai.storefront;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StorefrontChatControllerTest {

    private static MockHttpServletRequest request(String forwardedFor, String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        request.setRemoteAddr(remoteAddr);
        return request;
    }

    @Test
    void usesRightMostPublicHopSoPrependedFakeEntriesAreIgnored() {
        assertEquals("203.0.113.9", StorefrontChatController.clientIp(request("1.1.1.1, 203.0.113.9, 172.18.0.1", "172.18.0.5")));
        assertEquals("203.0.113.9", StorefrontChatController.clientIp(request("203.0.113.9", "10.0.0.2")));
    }

    @Test
    void localDockerAllPrivateUsesLastHopAndNoHeaderUsesSocket() {
        assertEquals("172.18.0.1", StorefrontChatController.clientIp(request("unknown, 172.18.0.1", "172.18.0.5")));
        assertEquals("127.0.0.1", StorefrontChatController.clientIp(request(null, "127.0.0.1")));
    }
}
