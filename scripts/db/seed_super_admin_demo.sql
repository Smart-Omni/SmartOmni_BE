-- =========================================================
-- SMARTOMNI - scripts/db/seed_super_admin_demo.sql
-- Script dữ liệu mẫu chạy thủ công cho buổi Demo Super Admin
-- (KHÔNG nằm trong Flyway migrations để giữ sạch DB mặc định của team).
--
-- Cách chạy:
--   psql -U smartomni_migrator -d smartomni -f scripts/db/seed_super_admin_demo.sql
--   (hoặc chạy qua docker exec -i smartomni-postgres psql -U postgres -d smartomni < scripts/db/seed_super_admin_demo.sql)
-- =========================================================

BEGIN;

SET LOCAL app.user_role = 'super_admin';

DO $$
DECLARE
  v_tenant_id     bigint;
  v_plan_id       bigint;
  v_creator_id    bigint;
  v_rls_log_id    bigint;
BEGIN
  -- 1. Lấy tenant đầu tiên hiện có; nếu DB chưa có tenant nào thì tạo mới tenant demo 'demo-shop'
  SELECT id INTO v_tenant_id
  FROM tenants
  ORDER BY id ASC
  LIMIT 1;

  IF v_tenant_id IS NULL THEN
    SELECT id INTO v_plan_id
    FROM subscription_plans
    WHERE UPPER(name) IN ('PRO', 'FREE')
    ORDER BY CASE WHEN UPPER(name) = 'PRO' THEN 0 ELSE 1 END
    LIMIT 1;

    INSERT INTO tenants (name, subdomain, status, plan_id)
    VALUES ('Demo Shop', 'demo-shop', 'active', v_plan_id)
    RETURNING id INTO v_tenant_id;

    INSERT INTO resource_usage (tenant_id, sku_count, marketplace_connections_count, storage_used_mb, last_calculated_at)
    VALUES (v_tenant_id, 42, 2, 128, now())
    ON CONFLICT (tenant_id) DO NOTHING;
  END IF;

  -- Lấy 1 user thuộc tenant (nếu có) để làm created_by cho ticket mẫu
  SELECT id INTO v_creator_id
  FROM users
  WHERE tenant_id = v_tenant_id
  ORDER BY id ASC
  LIMIT 1;

  -- 2. Seed 2 bản ghi mẫu trong security_audit_logs (UC-27 / Luồng 14) - Idempotent
  SELECT id INTO v_rls_log_id
  FROM security_audit_logs
  WHERE tenant_id = v_tenant_id
    AND event_type = 'rls_violation'
    AND details LIKE '[DEMO]%'
  ORDER BY id ASC
  LIMIT 1;

  IF v_rls_log_id IS NULL THEN
    INSERT INTO security_audit_logs (
      tenant_id,
      event_type,
      severity,
      details,
      session_tenant_id,
      review_status,
      detected_at
    )
    VALUES (
      v_tenant_id,
      'rls_violation',
      'HIGH',
      '[DEMO] Phát hiện truy vấn chéo bảng orders vượt phạm vi tenant_id trong phiên kiểm tra bảo mật.',
      v_tenant_id,
      'OPEN',
      now() - interval '2 hours'
    )
    RETURNING id INTO v_rls_log_id;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM security_audit_logs
    WHERE tenant_id = v_tenant_id
      AND event_type = 'cross_tenant_test'
      AND details LIKE '[DEMO]%'
  ) THEN
    INSERT INTO security_audit_logs (
      tenant_id,
      event_type,
      severity,
      details,
      session_tenant_id,
      review_status,
      detected_at
    )
    VALUES (
      v_tenant_id,
      'cross_tenant_test',
      'MEDIUM',
      '[DEMO] Kết quả kiểm thử cô lập dữ liệu chéo Tenant (UC-39): RLS đã chặn thành công truy vấn trái phép.',
      v_tenant_id,
      'OPEN',
      now() - interval '45 minutes'
    );
  END IF;

  -- 3. Seed 2 bản ghi mẫu trong support_tickets (UC-28 / Luồng 13) - Idempotent
  IF NOT EXISTS (
    SELECT 1 FROM support_tickets
    WHERE tenant_id = v_tenant_id
      AND subject = '[DEMO] Webhook Shopee đồng bộ đơn hàng bị chậm'
  ) THEN
    INSERT INTO support_tickets (
      tenant_id,
      created_by,
      subject,
      description,
      status,
      priority,
      is_security_related,
      security_audit_log_id,
      sla_due_at,
      created_at
    )
    VALUES (
      v_tenant_id,
      v_creator_id,
      '[DEMO] Webhook Shopee đồng bộ đơn hàng bị chậm',
      'Cửa hàng ghi nhận một số đơn hàng Shopee mất hơn 5 phút mới xuất hiện trên trang Quản lý đơn hàng. Nhờ đội kỹ thuật kiểm tra giúp hàng đợi webhook.',
      'open',
      'MEDIUM',
      false,
      NULL,
      now() + interval '48 hours',
      now() - interval '3 hours'
    );
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM support_tickets
    WHERE tenant_id = v_tenant_id
      AND subject = '[DEMO] Nghi vấn cảnh báo truy cập bất thường dữ liệu đơn hàng'
  ) THEN
    INSERT INTO support_tickets (
      tenant_id,
      created_by,
      subject,
      description,
      status,
      priority,
      is_security_related,
      security_audit_log_id,
      sla_due_at,
      created_at
    )
    VALUES (
      v_tenant_id,
      v_creator_id,
      '[DEMO] Nghi vấn cảnh báo truy cập bất thường dữ liệu đơn hàng',
      'Tenant Admin nhận thấy log truy cập bất thường trên báo cáo đơn hàng và đề nghị Super Admin rà soát cô lập RLS (liên kết Luồng 14).',
      'open',
      'HIGH',
      true,
      v_rls_log_id,
      now() + interval '24 hours',
      now() - interval '1 hour'
    );
  END IF;

  -- 4. Seed 3 bản ghi mẫu trong ai_model_versions (UC-31 / UC-37) - Idempotent
  IF NOT EXISTS (
    SELECT 1 FROM ai_model_versions
    WHERE tenant_id = v_tenant_id
      AND model_type = 'demand_forecasting'
      AND version_number = 'prophet-v1.0-demo'
  ) THEN
    INSERT INTO ai_model_versions (tenant_id, model_type, version_number, rmse, status, trained_at)
    VALUES (
      v_tenant_id,
      'demand_forecasting',
      'prophet-v1.0-demo',
      14.8500,
      'rolled_back',
      now() - interval '7 days'
    );
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM ai_model_versions
    WHERE tenant_id = v_tenant_id
      AND model_type = 'demand_forecasting'
      AND version_number = 'prophet-v2.0-demo'
  ) THEN
    INSERT INTO ai_model_versions (tenant_id, model_type, version_number, rmse, status, trained_at)
    VALUES (
      v_tenant_id,
      'demand_forecasting',
      'prophet-v2.0-demo',
      8.4200,
      'active',
      now() - interval '1 day'
    );
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM ai_model_versions
    WHERE tenant_id = v_tenant_id
      AND model_type = 'recommendation'
      AND version_number = 'cf-cosine-v1.0-demo'
  ) THEN
    INSERT INTO ai_model_versions (tenant_id, model_type, version_number, rmse, status, trained_at)
    VALUES (
      v_tenant_id,
      'recommendation',
      'cf-cosine-v1.0-demo',
      0.2150,
      'active',
      now() - interval '12 hours'
    );
  END IF;
END $$;

COMMIT;

-- Default SUPER_ADMIN demo account (Password: Admin@123)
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
