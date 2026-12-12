package com.smartomni.order.service.loyalty;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.order.dto.loyalty.LoyaltyMemberDto;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The shop's customer list and detail. Every query filters by tenant on top of RLS. Contact details of customers who
 * did not consent are masked here and are not searchable, so a shop cannot probe for them.
 */
@Service
@RequiredArgsConstructor
public class LoyaltyMemberService {

    private static final int MAX_PAGE_SIZE = 100;

    private static final String FROM_MEMBERS =
            " FROM customer_shop_memberships m "
                    + "JOIN users u ON u.id = m.customer_id AND u.role = 'customer' "
                    + "LEFT JOIN loyalty_point_accounts a ON a.tenant_id = m.tenant_id AND a.customer_id = m.customer_id "
                    + "LEFT JOIN LATERAL (SELECT count(*) AS orders, COALESCE(sum(lc.eligible_amount_vnd), 0) AS spent, "
                    + "max(lc.claimed_at) AS last_at FROM loyalty_claims lc "
                    + "WHERE lc.tenant_id = m.tenant_id AND lc.customer_id = m.customer_id) c ON true "
                    + "WHERE m.tenant_id = ? ";

    private static final String SELECT_MEMBER =
            "SELECT m.customer_id, m.member_code, m.joined_at, m.contact_consent_at, u.full_name, u.email, u.phone, "
                    + "u.email_verified_at, COALESCE(a.total_points, 0) AS points, c.orders, c.spent, c.last_at"
                    + FROM_MEMBERS;

    private final JdbcTemplate jdbcTemplate;
    private final LoyaltyRewardService rewardService;

    @Transactional(readOnly = true)
    public LoyaltyMemberDto.Page list(Long tenantId, String query, boolean earnedOnly, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size));

        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (earnedOnly) {
            where.append("AND c.orders > 0 ");
        }
        if (query != null && !query.isBlank()) {
            String q = query.trim();
            String like = like(q);
            // Phones are stored as +84...; let the shop type the local 0... form.
            String phoneLike = q.matches("0([\\s.-]*\\d){3,}") ? like(q.replaceAll("\\D", "").substring(1)) : like;
            where.append("AND (u.full_name ILIKE ? OR m.member_code ILIKE ? "
                    + "OR (m.contact_consent_at IS NOT NULL AND (u.email ILIKE ? OR u.phone ILIKE ?))) ");
            args.addAll(List.of(like, like, like, phoneLike));
        }

        Long total = jdbcTemplate.queryForObject("SELECT count(*)" + FROM_MEMBERS + where, Long.class, args.toArray());
        long totalElements = total == null ? 0 : total;

        List<Tier> tiers = loadTiers(tenantId);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((long) safePage * safeSize);
        List<LoyaltyMemberDto> content = jdbcTemplate.query(
                SELECT_MEMBER + where + "ORDER BY c.last_at DESC NULLS LAST, m.customer_id DESC LIMIT ? OFFSET ?",
                (rs, i) -> mapMember(rs, tiers), pageArgs.toArray());

        LoyaltyMemberDto.Summary summary = jdbcTemplate.queryForObject(
                "SELECT count(*) AS members, count(*) FILTER (WHERE c.orders > 0) AS earned, "
                        + "count(*) FILTER (WHERE m.contact_consent_at IS NOT NULL) AS consented" + FROM_MEMBERS,
                (rs, i) -> new LoyaltyMemberDto.Summary(rs.getLong("members"), rs.getLong("earned"),
                        rs.getLong("consented")),
                tenantId);

        return new LoyaltyMemberDto.Page(content, safePage, safeSize, totalElements,
                (int) ((totalElements + safeSize - 1) / safeSize), summary);
    }

    @Transactional(readOnly = true)
    public LoyaltyMemberDto.Detail detail(Long tenantId, Long customerId) {
        List<Tier> tiers = loadTiers(tenantId);
        LoyaltyMemberDto customer = jdbcTemplate.query(SELECT_MEMBER + "AND m.customer_id = ?",
                        (rs, i) -> mapMember(rs, tiers), tenantId, customerId).stream().findFirst()
                .orElseThrow(() -> new BusinessException("Customer not found in this shop",
                        HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND"));

        List<LoyaltyMemberDto.ClaimedOrder> orders = jdbcTemplate.query(
                "SELECT o.id, o.platform::text AS platform, o.platform_order_id, lc.eligible_amount_vnd, "
                        + "lc.points_awarded, lc.claimed_at FROM loyalty_claims lc "
                        + "JOIN orders o ON o.tenant_id = lc.tenant_id AND o.id = lc.order_id "
                        + "WHERE lc.tenant_id = ? AND lc.customer_id = ? ORDER BY lc.claimed_at DESC, lc.id DESC",
                (rs, i) -> new LoyaltyMemberDto.ClaimedOrder(rs.getLong("id"), rs.getString("platform"),
                        rs.getString("platform_order_id"), rs.getBigDecimal("eligible_amount_vnd"),
                        rs.getLong("points_awarded"), instant(rs, "claimed_at")),
                tenantId, customerId);

        List<LoyaltyMemberDto.PlatformSpend> spend = jdbcTemplate.query(
                "SELECT o.platform::text AS platform, count(*) AS orders, "
                        + "COALESCE(sum(lc.eligible_amount_vnd), 0) AS spent "
                        + "FROM loyalty_claims lc JOIN orders o ON o.tenant_id = lc.tenant_id AND o.id = lc.order_id "
                        + "WHERE lc.tenant_id = ? AND lc.customer_id = ? GROUP BY o.platform ORDER BY spent DESC",
                (rs, i) -> new LoyaltyMemberDto.PlatformSpend(rs.getString("platform"), rs.getLong("orders"),
                        rs.getBigDecimal("spent")),
                tenantId, customerId);

        return new LoyaltyMemberDto.Detail(customer, orders, spend, rewardService.listMyVouchers(customerId, tenantId));
    }

    /** Only the customer themself calls this (ROLE_CUSTOMER, id from the JWT); managers have no path to change consent. */
    @Transactional
    public void setContactConsent(Long tenantId, Long customerId, boolean granted) {
        int updated = jdbcTemplate.update(
                "UPDATE customer_shop_memberships SET contact_consent_at = "
                        + (granted ? "COALESCE(contact_consent_at, now())" : "NULL")
                        + " WHERE tenant_id = ? AND customer_id = ?",
                tenantId, customerId);
        if (updated == 0) {
            throw new BusinessException("Customer has not joined this shop",
                    HttpStatus.FORBIDDEN, "FORBIDDEN_CUSTOMER_ROLE");
        }
    }

    /** Same milestones as the customer's own progress bar (LoyaltyCustomerService), highest first. */
    private List<Tier> loadTiers(Long tenantId) {
        return jdbcTemplate.query(
                "SELECT c.name, c.required_points FROM loyalty_reward_campaigns c "
                        + "JOIN marketplace_connections mc ON mc.tenant_id = c.tenant_id AND mc.id = c.connection_id "
                        + "WHERE c.tenant_id = ? AND c.status = 'active' AND mc.status = 'connected' "
                        + "AND mc.platform::text IN ('shopee', 'tiktok_shop') "
                        + "AND c.starts_at <= now() AND c.ends_at > now() ORDER BY c.required_points DESC",
                (rs, i) -> new Tier(rs.getString("name"), rs.getLong("required_points")), tenantId);
    }

    private static LoyaltyMemberDto mapMember(ResultSet rs, List<Tier> tiers) throws SQLException {
        long points = rs.getLong("points");
        boolean consent = rs.getTimestamp("contact_consent_at") != null;
        String email = rs.getString("email");
        String phone = rs.getString("phone");
        return new LoyaltyMemberDto(rs.getLong("customer_id"), rs.getString("member_code"), rs.getString("full_name"),
                consent ? email : maskEmail(email), consent ? phone : maskPhone(phone),
                rs.getTimestamp("email_verified_at") != null, consent, instant(rs, "joined_at"), points,
                tierOf(points, tiers), rs.getLong("orders"), rs.getBigDecimal("spent"), instant(rs, "last_at"));
    }

    private static String tierOf(long points, List<Tier> tiers) {
        if (tiers.isEmpty()) {
            return LoyaltyTierCalculator.buildProfile(null, null, points).getTier();
        }
        return tiers.stream().filter(t -> points >= t.requiredPoints()).findFirst().map(Tier::name).orElse("Standard");
    }

    static String maskEmail(String email) {
        int at = email == null ? -1 : email.indexOf('@');
        return at < 1 ? null : email.charAt(0) + "***" + email.substring(at);
    }

    static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        return phone.length() < 9 ? "****" : phone.substring(0, 3) + "****" + phone.substring(phone.length() - 3);
    }

    private static String like(String value) {
        return "%" + value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private record Tier(String name, long requiredPoints) {
    }
}
