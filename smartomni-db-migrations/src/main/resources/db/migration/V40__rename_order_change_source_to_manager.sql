-- =========================================================
-- SMARTOMNI - V40__rename_order_change_source_to_manager.sql
-- The tenant operator role is MANAGER (V29). Rename the matching status-change
-- origin label in order_change_source so the order history uses the same word.
-- RENAME VALUE keeps every existing order_status_history row: rows labelled
-- with the old value read back as 'manager'.
-- DEPLOY: ship together with the order-service build whose
-- OrderStatusHistory.OrderChangeSource has MANAGER; the previous image still
-- writes the old label and its inserts fail after this migration.
-- =========================================================

ALTER TYPE order_change_source RENAME VALUE 'staff' TO 'manager';
