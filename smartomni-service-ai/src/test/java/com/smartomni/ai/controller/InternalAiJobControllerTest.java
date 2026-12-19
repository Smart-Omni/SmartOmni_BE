package com.smartomni.ai.controller;

import com.smartomni.ai.service.DemandForecastService;
import com.smartomni.common.security.InternalJobTokenFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("InternalAiJobController & Token Filter Tests")
class InternalAiJobControllerTest {

    @Test
    void rejectsMissingOrInvalidInternalJobToken() throws Exception {
        InternalJobTokenFilter filter = new InternalJobTokenFilter("0123456789abcdef0123456789abcdef");

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/internal/jobs/retrain-forecasts");
        req.setServletPath("/internal/jobs/retrain-forecasts");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(req, res, chain);
        assertEquals(401, res.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void acceptsValidTokenAndInvokesRetrainAllActiveTenants() throws Exception {
        String secret = "0123456789abcdef0123456789abcdef";
        InternalJobTokenFilter filter = new InternalJobTokenFilter(secret);
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/internal/jobs/retrain-forecasts");
        req.setServletPath("/internal/jobs/retrain-forecasts");
        req.addHeader("X-Internal-Job-Token", secret);
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(req, res, chain);
        assertEquals(200, res.getStatus());
        assertNotNull(chain.getRequest());

        DemandForecastService service = mock(DemandForecastService.class);
        when(service.retrainAllActiveTenants()).thenReturn(3);
        InternalAiJobController controller = new InternalAiJobController(service);

        var entity = controller.retrainForecasts();
        assertEquals(200, entity.getStatusCode().value());
        assertEquals(Map.of("retrainedTenants", 3), entity.getBody());
        verify(service).retrainAllActiveTenants();
    }
}
