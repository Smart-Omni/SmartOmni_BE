package com.smartomni.ai.service;

import com.smartomni.ai.dto.calendar.CalendarMonthResponse.SeasonNote;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Deterministic Vietnam e-commerce reference campaign catalog for Shopee & TikTok Shop.
 * Used as SmartOmni's planning baseline since neither marketplace exposes a campaign calendar API.
 */
@Component
public class PlatformCampaignCatalog {

    public record TemplateEvent(
            String templateKey,
            String name,
            String platform,
            LocalDate startDate,
            LocalDate endDate,
            String kind,
            BigDecimal defaultUpliftPct
    ) {}

    public List<TemplateEvent> platformEvents(int year) {
        List<TemplateEvent> events = new ArrayList<>();
        for (int month = 1; month <= 12; month++) {
            events.add(new TemplateEvent(
                    year + "-double-" + month,
                    "Ngày đôi " + month + "." + month,
                    "BOTH",
                    LocalDate.of(year, month, month),
                    LocalDate.of(year, month, month),
                    "Lịch sàn",
                    new BigDecimal("80")
            ));
            for (int day : new int[]{1, 15, 25}) {
                events.add(new TemplateEvent(
                        year + "-shopee-monthly-" + (month - 1) + "-" + day,
                        "Sale ngày " + day,
                        "SHOPEE",
                        LocalDate.of(year, month, day),
                        LocalDate.of(year, month, day),
                        "Lịch sàn",
                        new BigDecimal("35")
                ));
            }
            events.add(new TemplateEvent(
                    year + "-tiktok-mid-" + (month - 1),
                    "Sale giữa tháng",
                    "TIKTOK_SHOP",
                    LocalDate.of(year, month, 13),
                    LocalDate.of(year, month, 15),
                    "Lịch sàn",
                    new BigDecimal("35")
            ));
            events.add(new TemplateEvent(
                    year + "-tiktok-payday-" + (month - 1),
                    "Sale lương về",
                    "TIKTOK_SHOP",
                    LocalDate.of(year, month, 24),
                    LocalDate.of(year, month, 25),
                    "Lịch sàn",
                    new BigDecimal("45")
            ));
        }

        events.add(new TemplateEvent(year + "-tet", "Tết & mùa mua sắm xuân", "BOTH",
                LocalDate.of(year, 1, 1), LocalDate.of(year, 1, 1), "Theo mùa", new BigDecimal("50")));
        events.add(new TemplateEvent(year + "-tet-feb", "Tết & mùa mua sắm xuân", "BOTH",
                LocalDate.of(year, 2, 1), LocalDate.of(year, 2, 1), "Theo mùa", new BigDecimal("50")));
        events.add(new TemplateEvent(year + "-women-day", "Ngày Quốc tế Phụ nữ 8.3", "SHOPEE",
                LocalDate.of(year, 3, 8), LocalDate.of(year, 3, 8), "Theo mùa", new BigDecimal("40")));
        events.add(new TemplateEvent(year + "-mid-year", "Cao điểm giữa năm · 6.6", "BOTH",
                LocalDate.of(year, 6, 6), LocalDate.of(year, 6, 6), "Chiến dịch lớn", new BigDecimal("80")));
        events.add(new TemplateEvent(year + "-women-vn", "Ngày Phụ nữ Việt Nam 20.10", "SHOPEE",
                LocalDate.of(year, 10, 20), LocalDate.of(year, 10, 20), "Theo mùa", new BigDecimal("40")));

        LocalDate blackFriday = LocalDate.of(year, 11, 30).with(TemporalAdjusters.previousOrSame(DayOfWeek.FRIDAY));
        events.add(new TemplateEvent(year + "-black-friday", "Black Friday", "BOTH",
                blackFriday, blackFriday, "Theo mùa", new BigDecimal("60")));

        if (year == 2026) {
            events.add(new TemplateEvent("2026-tiktok-1212-campaign", "Chiến dịch 12.12 · 5–15.12", "TIKTOK_SHOP",
                    LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 15), "Cần xác nhận", new BigDecimal("60")));
        }

        events.add(new TemplateEvent(year + "-christmas", "Giáng sinh & năm mới", "SHOPEE",
                LocalDate.of(year, 12, 24), LocalDate.of(year, 12, 25), "Theo mùa", new BigDecimal("40")));
        return events;
    }

    public List<SeasonNote> seasonNotes(int year, int month) {
        LocalDate start = LocalDate.of(year, month, 1);
        LocalDate end = start.withDayOfMonth(start.lengthOfMonth());
        List<SeasonNote> notes = new ArrayList<>();
        if (month <= 2) {
            String key = year + "-tet-note-" + month;
            notes.add(new SeasonNote("platform:" + key, key, "Mùa Tết & mua sắm đầu xuân", "BOTH", start, end, "Theo mùa"));
        }
        if (month >= 4 && month <= 8) {
            String key = year + "-midyear-note-" + month;
            notes.add(new SeasonNote("platform:" + key, key, "Giai đoạn sale giữa năm · 4.4–8.8", "TIKTOK_SHOP", start, end, "Theo mùa"));
        }
        if (month >= 9) {
            String key = year + "-peak-note-" + month;
            notes.add(new SeasonNote("platform:" + key, key, "Mùa mua sắm cao điểm cuối năm · 9.9–12.12", "BOTH", start, end, "Theo mùa"));
        }
        return notes;
    }

    public Optional<TemplateEvent> findByTemplateKey(String templateKey) {
        if (templateKey == null || templateKey.length() < 5 || templateKey.charAt(4) != '-') {
            return Optional.empty();
        }
        int year;
        try {
            year = Integer.parseInt(templateKey.substring(0, 4));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
        if (year < 2000 || year > 2100) {
            return Optional.empty();
        }
        Optional<TemplateEvent> direct = platformEvents(year).stream()
                .filter(e -> e.templateKey().equals(templateKey))
                .findFirst();
        if (direct.isPresent()) {
            return direct;
        }
        for (int month = 1; month <= 12; month++) {
            for (SeasonNote note : seasonNotes(year, month)) {
                if (note.templateKey().equals(templateKey)) {
                    return Optional.of(new TemplateEvent(
                            note.templateKey(), note.name(), note.platform(),
                            note.startDate(), note.endDate(), note.kind(), new BigDecimal("25")
                    ));
                }
            }
        }
        return Optional.empty();
    }
}
