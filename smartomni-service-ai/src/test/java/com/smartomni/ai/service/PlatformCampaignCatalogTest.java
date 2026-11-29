package com.smartomni.ai.service;

import com.smartomni.ai.service.PlatformCampaignCatalog.TemplateEvent;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlatformCampaignCatalogTest {

    private final PlatformCampaignCatalog catalog = new PlatformCampaignCatalog();

    @Test
    void generatesDoubleDaysBlackFridayAnd2026TiktokCampaign() {
        List<TemplateEvent> events = catalog.platformEvents(2026);

        TemplateEvent double12 = catalog.findByTemplateKey("2026-double-12").orElseThrow();
        assertEquals(LocalDate.of(2026, 12, 12), double12.startDate());
        assertEquals("BOTH", double12.platform());

        TemplateEvent bf = catalog.findByTemplateKey("2026-black-friday").orElseThrow();
        assertEquals(DayOfWeek.FRIDAY, bf.startDate().getDayOfWeek());
        assertEquals(LocalDate.of(2026, 11, 27), bf.startDate());

        assertTrue(events.stream().anyMatch(e -> "2026-tiktok-1212-campaign".equals(e.templateKey())));
        assertTrue(catalog.findByTemplateKey("2025-tiktok-1212-campaign").isEmpty());
        assertEquals(1, catalog.seasonNotes(2026, 11).size());
    }
}
