package com.smartomni.auth.entity;

import jakarta.persistence.AttributeOverride;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UserMappingTest {

    @Test
    @DisplayName("users.tenant_id phải updatable để Accept lời mời Manager lưu được cửa hàng")
    void tenantIdColumnIsUpdatable() {
        AttributeOverride override = User.class.getAnnotation(AttributeOverride.class);

        assertNotNull(override, "User must override the inherited tenantId column mapping");
        assertEquals("tenantId", override.name());
        assertEquals("tenant_id", override.column().name());
        assertTrue(override.column().nullable(), "tenant_id must allow NULL for users without a store");
        assertTrue(override.column().updatable(),
                "tenant_id must be updatable, otherwise acceptInvitation never persists the Manager's tenant");
    }
}
