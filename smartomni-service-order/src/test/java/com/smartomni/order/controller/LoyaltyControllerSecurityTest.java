package com.smartomni.order.controller;

import com.smartomni.common.tenant.TenantContext;
import com.smartomni.order.service.loyalty.LoyaltyCampaignService;
import com.smartomni.order.service.loyalty.LoyaltyClaimService;
import com.smartomni.order.service.loyalty.LoyaltyCustomerService;
import com.smartomni.order.service.loyalty.LoyaltyMemberService;
import com.smartomni.order.service.loyalty.LoyaltyRewardService;
import com.smartomni.order.service.loyalty.LoyaltyTierService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Customers never see the shop's customer list; managers can never grant consent on a customer's behalf. */
@SpringJUnitWebConfig(LoyaltyControllerSecurityTest.TestConfig.class)
class LoyaltyControllerSecurityTest {

    @Configuration
    @EnableWebMvc
    @EnableMethodSecurity
    static class TestConfig {
        @Bean LoyaltyMemberService memberService() { return mock(LoyaltyMemberService.class); }
        @Bean LoyaltyController controller(LoyaltyMemberService memberService) {
            return new LoyaltyController(mock(LoyaltyCustomerService.class), mock(LoyaltyClaimService.class),
                    mock(LoyaltyTierService.class), mock(LoyaltyCampaignService.class),
                    mock(LoyaltyRewardService.class), memberService);
        }
    }

    private final LoyaltyMemberService memberService;
    private final MockMvc mockMvc;

    LoyaltyControllerSecurityTest(@Autowired WebApplicationContext context, @Autowired LoyaltyMemberService memberService) {
        this.memberService = memberService;
        this.mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    private static void loginAs(String role) {
        TenantContext.setTenantId(1L);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                9L, null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @Test
    void adminAndManagerSeeCustomersButCustomersDoNot() throws Exception {
        for (String role : new String[]{"TENANT_ADMIN", "MANAGER", "ADMIN"}) {
            loginAs(role);
            mockMvc.perform(get("/api/v1/loyalty/customers")).andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/loyalty/customers/5")).andExpect(status().isOk());
        }
        loginAs("CUSTOMER");
        assertDenied(get("/api/v1/loyalty/customers"));
        assertDenied(get("/api/v1/loyalty/customers/5"));
    }

    @Test
    void onlyTheCustomerSetsTheirOwnConsent() throws Exception {
        var request = put("/api/v1/loyalty/me/consent").contentType(MediaType.APPLICATION_JSON)
                .content("{\"granted\":true}");
        for (String role : new String[]{"TENANT_ADMIN", "MANAGER", "ADMIN"}) {
            loginAs(role);
            assertDenied(request);
        }
        verify(memberService, never()).setContactConsent(1L, 9L, true);
        loginAs("CUSTOMER");
        mockMvc.perform(request).andExpect(status().isOk());
        verify(memberService).setContactConsent(1L, 9L, true);
    }

    private void assertDenied(RequestBuilder request) {
        assertInstanceOf(AccessDeniedException.class,
                assertThrows(Exception.class, () -> mockMvc.perform(request)).getCause());
    }
}
