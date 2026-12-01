package com.smartomni.ai.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.ai.client.GeminiLlmClient;
import com.smartomni.ai.client.GeminiLlmClient.ChatTurn;
import com.smartomni.ai.dto.advisor.ChatMessageDto;
import com.smartomni.ai.dto.advisor.ConversationDetailResponse;
import com.smartomni.ai.dto.advisor.ConversationSummaryDto;
import com.smartomni.ai.dto.advisor.SendChatMessageRequest;
import com.smartomni.ai.dto.advisor.SendChatMessageResponse;
import com.smartomni.ai.service.AiContextBuilder.BuiltContext;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.exception.ResourceNotFoundException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Multi-tenant persistent AI Advisor chat service backed by {@code ai_conversations}, {@code ai_messages},
 * {@link AiContextBuilder}, and {@link GeminiLlmClient}.
 */
@Service
public class AiChatService {

    private static final int MAX_MESSAGE_LENGTH = 1500;
    private static final int MAX_HISTORY_TURNS = 10;
    private static final String DEFAULT_TITLE = "Cuộc trò chuyện mới";

    private final NamedParameterJdbcTemplate jdbc;
    private final AiContextBuilder contextBuilder;
    private final GeminiLlmClient geminiLlmClient;
    private final InventoryAdvisorService inventoryAdvisorService;
    private final AiChatGuard chatGuard;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public AiChatService(NamedParameterJdbcTemplate jdbc,
                         AiContextBuilder contextBuilder,
                         GeminiLlmClient geminiLlmClient,
                         InventoryAdvisorService inventoryAdvisorService,
                         AiChatGuard chatGuard,
                         ObjectMapper objectMapper) {
        this(jdbc, contextBuilder, geminiLlmClient, inventoryAdvisorService, chatGuard, objectMapper, Clock.systemUTC());
    }

    AiChatService(NamedParameterJdbcTemplate jdbc,
                  AiContextBuilder contextBuilder,
                  GeminiLlmClient geminiLlmClient,
                  InventoryAdvisorService inventoryAdvisorService,
                  ObjectMapper objectMapper,
                  Clock clock) {
        this(jdbc, contextBuilder, geminiLlmClient, inventoryAdvisorService, null, objectMapper, clock);
    }

    AiChatService(NamedParameterJdbcTemplate jdbc,
                  AiContextBuilder contextBuilder,
                  GeminiLlmClient geminiLlmClient,
                  InventoryAdvisorService inventoryAdvisorService,
                  AiChatGuard chatGuard,
                  ObjectMapper objectMapper,
                  Clock clock) {
        this.jdbc = jdbc;
        this.contextBuilder = contextBuilder;
        this.geminiLlmClient = geminiLlmClient;
        this.inventoryAdvisorService = inventoryAdvisorService;
        this.chatGuard = chatGuard;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ConversationSummaryDto> listConversations(Long tenantId, Long userId) {
        requireIdentity(tenantId, userId);
        String sql = """
                SELECT c.id, c.title, c.active_snapshot_id, c.created_at, c.updated_at,
                       (SELECT COUNT(*) FROM ai_messages m WHERE m.conversation_id = c.id) AS msg_cnt
                FROM ai_conversations c
                WHERE c.tenant_id = :tenantId AND c.user_id = :userId
                ORDER BY c.updated_at DESC, c.id DESC
                LIMIT 50
                """;
        return jdbc.query(sql,
                new MapSqlParameterSource().addValue("tenantId", tenantId).addValue("userId", userId),
                (rs, rowNum) -> {
                    long rawSnap = rs.getLong("active_snapshot_id");
                    Long snapId = rs.wasNull() ? null : rawSnap;
                    return new ConversationSummaryDto(
                            rs.getLong("id"),
                            rs.getString("title"),
                            snapId,
                            rs.getInt("msg_cnt"),
                            toInstant(rs.getTimestamp("created_at")),
                            toInstant(rs.getTimestamp("updated_at"))
                    );
                });
    }

    @Transactional
    public ConversationSummaryDto createConversation(Long tenantId, Long userId) {
        requireIdentity(tenantId, userId);
        var latest = inventoryAdvisorService.getLatestSnapshot(tenantId);
        Long activeSnapshotId = latest != null ? latest.id() : null;
        Instant now = clock.instant();

        String sql = """
                INSERT INTO ai_conversations (tenant_id, user_id, title, active_snapshot_id, created_at, updated_at)
                VALUES (:tenantId, :userId, :title, :activeSnapshotId, :now, :now)
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("userId", userId)
                .addValue("title", DEFAULT_TITLE)
                .addValue("activeSnapshotId", activeSnapshotId)
                .addValue("now", Timestamp.from(now));

        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(sql, params, kh, new String[]{"id"});
        Number key = kh.getKey();
        Long id = key != null ? key.longValue() : null;
        return new ConversationSummaryDto(id, DEFAULT_TITLE, activeSnapshotId, 0, now, now);
    }

    @Transactional(readOnly = true)
    public ConversationDetailResponse getConversation(Long tenantId, Long userId, Long conversationId) {
        requireIdentity(tenantId, userId);
        ConversationRow conv = loadOwnedConversation(tenantId, userId, conversationId);
        List<ChatMessageDto> messages = loadMessages(tenantId, conversationId);
        return new ConversationDetailResponse(
                conv.id(), conv.title(), conv.activeSnapshotId(), conv.createdAt(), conv.updatedAt(), messages);
    }

    @Transactional
    public SendChatMessageResponse sendMessage(Long tenantId, Long userId, Long conversationId, SendChatMessageRequest req) {
        requireIdentity(tenantId, userId);
        if (req == null || req.message() == null || req.message().isBlank()) {
            throw new BusinessException("Nội dung câu hỏi không được để trống", HttpStatus.BAD_REQUEST, "EMPTY_MESSAGE");
        }
        String userText = req.message().trim();
        if (userText.length() > MAX_MESSAGE_LENGTH) {
            throw new BusinessException("Câu hỏi tối đa " + MAX_MESSAGE_LENGTH + " ký tự", HttpStatus.BAD_REQUEST, "MESSAGE_TOO_LONG");
        }

        ConversationRow conv = loadOwnedConversation(tenantId, userId, conversationId);
        List<ChatMessageDto> existing = loadMessages(tenantId, conversationId);

        List<ChatTurn> recentHistory = new ArrayList<>();
        int startIdx = Math.max(0, existing.size() - MAX_HISTORY_TURNS);
        for (int i = startIdx; i < existing.size(); i++) {
            ChatMessageDto m = existing.get(i);
            recentHistory.add(new ChatTurn(m.role(), m.content()));
        }

        BuiltContext built = contextBuilder.build(tenantId, userText, geminiLlmClient.getModelName());
        String assistantText;
        var blockedRefusal = chatGuard != null ? chatGuard.checkUserInput(userText) : java.util.Optional.<String>empty();
        if (blockedRefusal.isPresent()) {
            assistantText = blockedRefusal.get();
        } else {
            String rawReply = geminiLlmClient.generateReply(built.systemInstruction(), recentHistory, userText);
            assistantText = chatGuard != null ? chatGuard.sanitizeOutput(rawReply) : rawReply;
        }

        Instant userTime = clock.instant();
        Instant assistantTime = userTime.plusMillis(1);

        Long userMsgId = insertMessage(tenantId, conversationId, "user", userText, Map.of(), userTime);
        Long assistantMsgId = insertMessage(tenantId, conversationId, "assistant", assistantText, built.contextMeta(), assistantTime);

        String nextTitle = existing.isEmpty() ? truncateTitle(userText) : conv.title();
        Long nextSnapshotId = built.activeSnapshotId() != null ? built.activeSnapshotId() : conv.activeSnapshotId();

        jdbc.update("""
                UPDATE ai_conversations
                SET title = :title, active_snapshot_id = :activeSnapshotId, updated_at = :updatedAt
                WHERE id = :id AND tenant_id = :tenantId AND user_id = :userId
                """, new MapSqlParameterSource()
                .addValue("id", conversationId)
                .addValue("tenantId", tenantId)
                .addValue("userId", userId)
                .addValue("title", nextTitle)
                .addValue("activeSnapshotId", nextSnapshotId)
                .addValue("updatedAt", Timestamp.from(assistantTime)));

        ConversationSummaryDto summary = new ConversationSummaryDto(
                conversationId, nextTitle, nextSnapshotId, existing.size() + 2, conv.createdAt(), assistantTime);
        ChatMessageDto userDto = new ChatMessageDto(userMsgId, "user", userText, Map.of(), userTime);
        ChatMessageDto assistantDto = new ChatMessageDto(assistantMsgId, "assistant", assistantText, built.contextMeta(), assistantTime);

        return new SendChatMessageResponse(summary, userDto, assistantDto);
    }

    @Transactional
    public void deleteConversation(Long tenantId, Long userId, Long conversationId) {
        requireIdentity(tenantId, userId);
        int affected = jdbc.update(
                "DELETE FROM ai_conversations WHERE id = :id AND tenant_id = :tenantId AND user_id = :userId",
                new MapSqlParameterSource()
                        .addValue("id", conversationId)
                        .addValue("tenantId", tenantId)
                        .addValue("userId", userId));
        if (affected == 0) {
            throw new ResourceNotFoundException("Không tìm thấy cuộc trò chuyện #" + conversationId);
        }
    }

    private ConversationRow loadOwnedConversation(Long tenantId, Long userId, Long conversationId) {
        String sql = """
                SELECT id, title, active_snapshot_id, created_at, updated_at
                FROM ai_conversations
                WHERE id = :id AND tenant_id = :tenantId AND user_id = :userId
                """;
        List<ConversationRow> rows = jdbc.query(sql,
                new MapSqlParameterSource()
                        .addValue("id", conversationId)
                        .addValue("tenantId", tenantId)
                        .addValue("userId", userId),
                (rs, rowNum) -> {
                    long rawSnap = rs.getLong("active_snapshot_id");
                    Long snapId = rs.wasNull() ? null : rawSnap;
                    return new ConversationRow(
                            rs.getLong("id"),
                            rs.getString("title"),
                            snapId,
                            toInstant(rs.getTimestamp("created_at")),
                            toInstant(rs.getTimestamp("updated_at"))
                    );
                });
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Không tìm thấy cuộc trò chuyện #" + conversationId);
        }
        return rows.get(0);
    }

    private List<ChatMessageDto> loadMessages(Long tenantId, Long conversationId) {
        String sql = """
                SELECT id, role, content, context_meta_json::text AS context_meta_json, created_at
                FROM ai_messages
                WHERE tenant_id = :tenantId AND conversation_id = :conversationId
                ORDER BY created_at ASC, id ASC
                """;
        return jdbc.query(sql,
                new MapSqlParameterSource().addValue("tenantId", tenantId).addValue("conversationId", conversationId),
                (rs, rowNum) -> new ChatMessageDto(
                        rs.getLong("id"),
                        rs.getString("role"),
                        rs.getString("content"),
                        parseMeta(rs.getString("context_meta_json")),
                        toInstant(rs.getTimestamp("created_at"))
                ));
    }

    private Long insertMessage(Long tenantId, Long conversationId, String role, String content,
                               Map<String, Object> meta, Instant createdAt) {
        String metaJson;
        try {
            metaJson = objectMapper.writeValueAsString(meta != null ? meta : Map.of());
        } catch (Exception ex) {
            metaJson = "{}";
        }
        String sql = """
                INSERT INTO ai_messages (tenant_id, conversation_id, role, content, context_meta_json, created_at, updated_at)
                VALUES (:tenantId, :conversationId, :role, :content, CAST(:metaJson AS jsonb), :createdAt, :createdAt)
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("conversationId", conversationId)
                .addValue("role", role)
                .addValue("content", content)
                .addValue("metaJson", metaJson)
                .addValue("createdAt", Timestamp.from(createdAt));
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(sql, params, kh, new String[]{"id"});
        Number key = kh.getKey();
        return key != null ? key.longValue() : null;
    }

    private Map<String, Object> parseMeta(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return Collections.emptyMap();
        }
    }

    private static String truncateTitle(String text) {
        String clean = text.replaceAll("\\s+", " ").trim();
        return clean.length() <= 48 ? clean : clean.substring(0, 48).trim() + "…";
    }

    private Instant toInstant(Timestamp ts) {
        return ts != null ? ts.toInstant() : clock.instant();
    }

    private static void requireIdentity(Long tenantId, Long userId) {
        if (tenantId == null || userId == null) {
            throw new BusinessException("Thiếu ngữ cảnh người dùng hoặc gian hàng", HttpStatus.UNAUTHORIZED, "AUTH_CONTEXT_REQUIRED");
        }
    }

    private record ConversationRow(Long id, String title, Long activeSnapshotId, Instant createdAt, Instant updatedAt) {}
}
