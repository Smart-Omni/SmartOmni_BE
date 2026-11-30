-- =========================================================
-- SMARTOMNI - V32__super_admin_schema_and_seed.sql
-- Đợt 1: Bổ sung schema cho luồng Super Admin (UC-25..UC-31)
-- và seed dữ liệu chuẩn (feature flags + tài khoản SUPER_ADMIN).
-- Lưu ý: Khóa chính users.id & security_audit_logs.id dùng kiểu bigint (theo V2).
-- =========================================================

SET LOCAL app.user_role = 'super_admin';

-- 1. security_audit_logs (UC-27 / Luồng 14)
ALTER TABLE security_audit_logs
  ADD COLUMN severity      varchar(20) NOT NULL DEFAULT 'MEDIUM',
  ADD COLUMN review_status varchar(20) NOT NULL DEFAULT 'OPEN',
  ADD COLUMN reviewed_by   bigint NULL REFERENCES users(id),
  ADD COLUMN reviewed_at   timestamptz NULL,
  ADD COLUMN review_note   text NULL;

CREATE INDEX idx_security_audit_logs_event_detected
  ON security_audit_logs (event_type, detected_at DESC);

CREATE INDEX idx_security_audit_logs_tenant_detected
  ON security_audit_logs (tenant_id, detected_at DESC);

-- 2. support_tickets (UC-28 / Luồng 13)
ALTER TABLE support_tickets
  ADD COLUMN resolution_note       text NULL,
  ADD COLUMN is_security_related   boolean NOT NULL DEFAULT false,
  ADD COLUMN security_audit_log_id bigint NULL REFERENCES security_audit_logs(id),
  ADD COLUMN priority              varchar(20) NOT NULL DEFAULT 'MEDIUM',
  ADD COLUMN sla_due_at            timestamptz NULL;

-- 3. subscription_plans (UC-29 / Luồng 7)
ALTER TABLE subscription_plans
  ADD COLUMN description text NULL,
  ADD COLUMN is_active   boolean NOT NULL DEFAULT true;

-- 4. ai_model_versions (UC-31)
CREATE INDEX idx_ai_model_versions_tenant_trained
  ON ai_model_versions (tenant_id, model_type, trained_at DESC);

-- 5. Seed feature flags chi tiết cho FREE (false) & PRO (true)
--    Giữ nguyên key 'ai_features' đã seed tại V18.
INSERT INTO plan_feature_flags (plan_id, feature_key, enabled)
SELECT sp.id, ff.feature_key, CASE WHEN sp.name = 'PRO' THEN true ELSE false END
FROM subscription_plans sp
CROSS JOIN (
  VALUES
    ('demand_forecasting'),
    ('recommendation_engine'),
    ('priority_support')
) AS ff(feature_key)
WHERE sp.name IN ('FREE', 'PRO')
ON CONFLICT (plan_id, feature_key) DO NOTHING;

-- 6. Seed tài khoản SUPER_ADMIN mặc định (mật khẩu: Admin@123, BCrypt strength 10)
INSERT INTO users (
  tenant_id,
  email,
  password_hash,
  full_name,
  role,
  status,
  failed_login_attempts,
  token_version
)
VALUES (
  NULL,
  'superadmin@smartomni.vn',
  '$2a$10$AofOSRLlrzlbuRSnuGoTs.7oup0SfQ1Hfd8xYNuPndl1brE3vICuu',
  'SmartOmni Super Admin',
  'super_admin',
  'active',
  0,
  0
)
ON CONFLICT (email) DO NOTHING;
