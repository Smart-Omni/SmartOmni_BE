package com.smartomni.ai.storefront;

import com.smartomni.common.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;

/**
 * Public storefront chatbot. Anonymous (permitted in {@code ServiceSecurityAutoConfiguration}); the store comes from
 * the path only, never from a JWT or tenant header.
 */
@RestController
@RequestMapping("/api/v1/ai/public/storefront/{subdomain}")
@RequiredArgsConstructor
public class StorefrontChatController {

    private final StorefrontChatService chatService;

    @PostMapping("/chat")
    public ApiResponse<StorefrontChatResponse> chat(@PathVariable String subdomain,
                                                    @RequestBody(required = false) StorefrontChatRequest request,
                                                    HttpServletRequest httpRequest) {
        return ApiResponse.success(chatService.chat(subdomain, request, clientIp(httpRequest)));
    }

    /**
     * Rate-limit key for the caller. A client can prepend fake X-Forwarded-For entries but cannot change what our
     * proxies append, so the right-most public address is the real client. When every hop is private
     * (local Docker) the last hop is used; with no header, the socket address.
     */
    static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] hops = forwarded.split(",");
            String last = null;
            for (int i = hops.length - 1; i >= 0; i--) {
                String hop = hops[i].trim();
                if (hop.isEmpty()) {
                    continue;
                }
                if (last == null) {
                    last = hop;
                }
                if (!isPrivate(hop)) {
                    return hop;
                }
            }
            if (last != null) {
                return last;
            }
        }
        return request.getRemoteAddr();
    }

    private static boolean isPrivate(String ip) {
        if (!ip.matches("[0-9a-fA-F:.]+")) {
            return true; // not an IP literal (e.g. "unknown"): never treat it as the client
        }
        try {
            InetAddress address = InetAddress.getByName(ip);
            return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                    || address.isAnyLocalAddress() || ip.toLowerCase().startsWith("fc") || ip.toLowerCase().startsWith("fd");
        } catch (Exception ex) {
            return true;
        }
    }
}
