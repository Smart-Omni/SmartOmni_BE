package com.smartomni.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smartomni.ai.client.GeminiLlmClient;
import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse;
import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse.AdvisorSummary;
import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse.SkuAdvisorRecommendation;
import com.smartomni.ai.dto.advisor.SendChatMessageRequest;
import com.smartomni.ai.dto.advisor.SendChatMessageResponse;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse.CalendarEventItem;
import com.smartomni.ai.dto.forecast.ForecastSummaryResponse;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.FeatureImportanceItem;
import com.smartomni.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.support.KeyHolder;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiChatServiceTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-30T03:00:00Z"), ZoneOffset.UTC);

    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendMessageBuildsGroundedContextPersistsBothTurnsAndAutoTitlesConversation() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        InventoryAdvisorService advisor = mock(InventoryAdvisorService.class);
        SalesInsightsService sales = mock(SalesInsightsService.class);
        ShopHealthInsightsService health = mock(ShopHealthInsightsService.class);
        SalesCalendarService calendar = mock(SalesCalendarService.class);
        GeminiLlmClient gemini = mock(GeminiLlmClient.class);

        when(gemini.getModelName()).thenReturn("gemini-3.5-flash-lite");
        when(gemini.generateReply(anyString(), anyList(), anyString()))
                .thenReturn("SKU ET-NT-01 còn 50 sp, cần nhập 24 sp trước Ngày đôi 12.12.");

        SkuAdvisorRecommendation sku = new SkuAdvisorRecommendation(
                101L, "ET-NT-01", "Túi tote", new BigDecimal("199000"),
                50, 60, 10, 70, 50, 42, 28,
                10.0, 1.23, 12.3, 4.07, 5, 3, 20, 20, 12,
                new BigDecimal("100000"), "SKU", 82, 32, 36, -0.93, 40.0, List.of("Ngày đôi 12.12")
        );
        AdvisorSnapshotResponse snap = new AdvisorSnapshotResponse(
                77L, 7, 7, Instant.parse("2026-11-30T02:00:00Z"), 45, false, false, null, true,
                new AdvisorSummary(1, 1, 1, 36, new BigDecimal("3600000"), 1, 3, 1),
                List.of(), List.of(sku)
        );
        when(advisor.getLatestSnapshot(1L)).thenReturn(snap);
        when(calendar.loadActiveEventsInRange(eq(1L), any(), any())).thenReturn(List.of(
                new CalendarEventItem("platform:2026-double-12", null, "2026-double-12", "platform",
                        "Ngày đôi 12.12", "BOTH", "Lịch sàn", null,
                        LocalDate.of(2026, 12, 12), LocalDate.of(2026, 12, 12),
                        null, new BigDecimal("80"), "ALL", List.of(), null, "JOIN", false, false)
        ));

        // Owned conversation lookup
        when(jdbc.query(contains("FROM ai_conversations"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<Object> mapper = inv.getArgument(2);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("id")).thenReturn(500L);
                    when(rs.getString("title")).thenReturn("Cuộc trò chuyện mới");
                    when(rs.getLong("active_snapshot_id")).thenReturn(77L);
                    when(rs.wasNull()).thenReturn(false);
                    when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(Instant.parse("2026-11-30T01:00:00Z")));
                    when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(Instant.parse("2026-11-30T01:00:00Z")));
                    return List.of(mapper.mapRow(rs, 0));
                });
        // Existing messages empty (first turn)
        when(jdbc.query(contains("FROM ai_messages"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of());

        AtomicLong msgSeq = new AtomicLong(1000L);
        when(jdbc.update(contains("INSERT INTO ai_messages"), any(SqlParameterSource.class), any(KeyHolder.class), any()))
                .thenAnswer(inv -> {
                    KeyHolder kh = inv.getArgument(2);
                    kh.getKeyList().add(Map.of("id", msgSeq.incrementAndGet()));
                    return 1;
                });

        AiContextBuilder contextBuilder = new AiContextBuilder(advisor, sales, health, calendar, objectMapper, FIXED_CLOCK);
        AiChatService chatService = new AiChatService(jdbc, contextBuilder, gemini, advisor, objectMapper, FIXED_CLOCK);

        SendChatMessageResponse res = chatService.sendMessage(1L, 9L, 500L,
                new SendChatMessageRequest("SKU ET-NT-01 cần nhập bao nhiêu trước 12.12?"));

        assertEquals("SKU ET-NT-01 cần nhập bao nhiêu trước 12.12?", res.conversation().title());
        assertEquals(2, res.conversation().messageCount());
        assertEquals("user", res.userMessage().role());
        assertEquals("assistant", res.assistantMessage().role());
        assertEquals(77L, res.assistantMessage().contextMeta().get("snapshotId"));
        assertEquals(1, res.assistantMessage().contextMeta().get("upcomingEventCount"));

        ArgumentCaptor<String> systemPromptCaptor = ArgumentCaptor.forClass(String.class);
        verify(gemini).generateReply(systemPromptCaptor.capture(), eq(List.of()), eq("SKU ET-NT-01 cần nhập bao nhiêu trước 12.12?"));
        String sysPrompt = systemPromptCaptor.getValue();
        assertTrue(sysPrompt.contains("ET-NT-01"));
        assertTrue(sysPrompt.contains("Ngày đôi 12.12"));
        assertTrue(sysPrompt.contains("MERCHANT_CONTEXT_PACK"));

        verify(jdbc, times(2)).update(contains("INSERT INTO ai_messages"), any(SqlParameterSource.class), any(KeyHolder.class), any());
        verify(jdbc).update(contains("UPDATE ai_conversations"), any(SqlParameterSource.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void enforcesOwnershipWhenConversationDoesNotExistForUserOrTenant() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(contains("FROM ai_conversations"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of());

        AiContextBuilder contextBuilder = mock(AiContextBuilder.class);
        GeminiLlmClient gemini = mock(GeminiLlmClient.class);
        InventoryAdvisorService advisor = mock(InventoryAdvisorService.class);

        AiChatService chatService = new AiChatService(jdbc, contextBuilder, gemini, advisor, objectMapper, FIXED_CLOCK);
        assertThrows(ResourceNotFoundException.class, () -> chatService.getConversation(2L, 9L, 500L));
    }

    @Test
    void contextBuilderIncludesForecastSourceAndBusinessModelSummaryWithoutRawTechnicalNoise() {
        InventoryAdvisorService advisor = mock(InventoryAdvisorService.class);
        SalesInsightsService sales = mock(SalesInsightsService.class);
        ShopHealthInsightsService health = mock(ShopHealthInsightsService.class);
        SalesCalendarService calendar = mock(SalesCalendarService.class);
        DemandForecastService forecastService = mock(DemandForecastService.class);

        SkuAdvisorRecommendation mlSku = new SkuAdvisorRecommendation(
                101L, "TND-001-L", "Áo thun Denim", new BigDecimal("250000"),
                20, 25, 5, 42, 35, 28, 14,
                6.0, 1.0, 5.0, 4.0, 7, 3, null, 15, 10,
                new BigDecimal("120000"), "SYSTEM_DEFAULT", 50, 30, 30, -3.0, 20.0,
                List.of(), "ML_ACTIVE", "hgb-20261215", 35
        );
        AdvisorSnapshotResponse snap = new AdvisorSnapshotResponse(
                88L, 7, 7, Instant.parse("2026-11-30T02:00:00Z"), 90, false, false, null, true,
                new AdvisorSummary(1, 1, 1, 30, new BigDecimal("3600000"), 0, 0, 0, 1, "hgb-20261215"),
                List.of(), List.of(mlSku)
        );
        when(advisor.getLatestSnapshot(1L)).thenReturn(snap);
        when(forecastService.getSummary(1L)).thenReturn(new ForecastSummaryResponse(
                true, false, 14, 11L, "hgb-20261215", "HIST_GBDT_GLOBAL", "ACTIVE", Instant.parse("2026-11-30T01:00:00Z"),
                new BigDecimal("1.4200"), new BigDecimal("0.9500"), new BigDecimal("18.5000"), new BigDecimal("81.5"),
                new BigDecimal("2.1500"), new BigDecimal("1.5800"), new BigDecimal("28.9000"), new BigDecimal("34.0"),
                5400, 62, 90,
                List.of(
                        new FeatureImportanceItem("rolling_mean_7", new BigDecimal("0.38")),
                        new FeatureImportanceItem("is_double_day", new BigDecimal("0.22"))
                ),
                List.of(), null
        ));

        AiContextBuilder builder = new AiContextBuilder(advisor, sales, health, calendar, forecastService, objectMapper, FIXED_CLOCK);
        AiContextBuilder.BuiltContext built = builder.build(1L, "Dự báo mã TND-001-L có đáng tin không?", "gemini-3.5-flash-lite");

        String prompt = built.systemInstruction();
        assertTrue(prompt.contains("demandForecastModel"));
        assertTrue(prompt.contains("\"accuracyPct\":81.5"));
        assertTrue(prompt.contains("\"errorReductionVsAvgPct\":34.0"));
        assertTrue(prompt.contains("tốc độ bán gần đây"));
        assertTrue(prompt.contains("các đợt sale đôi và chiến dịch sàn"));
        assertTrue(prompt.contains("\"forecastSource\":\"ML_ACTIVE\""));
        assertTrue(prompt.contains("\"forecastLeadTimeDemand\":35"));
        assertTrue(prompt.contains("KHÔNG tự ý nêu các thông số kỹ thuật"));
    }
}
