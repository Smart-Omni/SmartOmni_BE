-- =========================================================
-- SMARTOMNI - V38__rename_staff_invitations_to_manager_invitations.sql
-- The tenant operator role is MANAGER (V29); rename the invitation table and its
-- dependent objects so no "staff" name is left. Data, grants, RLS and FKs are kept:
-- ALTER ... RENAME only changes names.
-- order_change_source keeps its 'staff' label (see V29): it is a change origin, not a role.
-- DEPLOY: ship together with the auth-service build that maps ManagerInvitation to
-- manager_invitations; the previous image still queries staff_invitations.
-- =========================================================

ALTER TABLE staff_invitations RENAME TO manager_invitations;
ALTER SEQUENCE staff_invitations_id_seq RENAME TO manager_invitations_id_seq;

-- Constraints (the PK and FK names are the PostgreSQL defaults from V19).
ALTER TABLE manager_invitations RENAME CONSTRAINT chk_staff_invitations_role TO chk_manager_invitations_role;
ALTER TABLE manager_invitations RENAME CONSTRAINT chk_staff_invitations_status TO chk_manager_invitations_status;
ALTER INDEX staff_invitations_pkey RENAME TO manager_invitations_pkey;
ALTER TABLE manager_invitations RENAME CONSTRAINT staff_invitations_tenant_id_fkey TO manager_invitations_tenant_id_fkey;
ALTER TABLE manager_invitations RENAME CONSTRAINT staff_invitations_invited_user_id_fkey TO manager_invitations_invited_user_id_fkey;
ALTER TABLE manager_invitations RENAME CONSTRAINT staff_invitations_invited_by_fkey TO manager_invitations_invited_by_fkey;

-- Indexes.
ALTER INDEX idx_staff_invitations_tenant_status RENAME TO idx_manager_invitations_tenant_status;
ALTER INDEX idx_staff_invitations_email_status RENAME TO idx_manager_invitations_email_status;
ALTER INDEX idx_staff_invitations_user_status RENAME TO idx_manager_invitations_user_status;

-- RLS policies.
ALTER POLICY staff_invitations_tenant_isolation ON manager_invitations RENAME TO manager_invitations_tenant_isolation;
ALTER POLICY staff_invitations_invitee_select ON manager_invitations RENAME TO manager_invitations_invitee_select;
ALTER POLICY staff_invitations_invitee_update ON manager_invitations RENAME TO manager_invitations_invitee_update;
