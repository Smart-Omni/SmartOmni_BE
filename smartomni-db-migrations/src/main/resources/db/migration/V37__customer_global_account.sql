-- =========================================================
-- SMARTOMNI - V37__customer_global_account.sql
-- Customer (role = customer) accounts become global: one account per email, no owning shop.
-- Only loyalty data stays per shop, keyed by (tenant_id, customer_id) in customer_shop_memberships.
-- Staff (tenant_admin / admin / manager) keep users.tenant_id unchanged.
-- One-way change: see specs/customer-global-account.md section 5.1.
-- =========================================================

SET LOCAL app.user_role = 'super_admin';

-- 1. Membership table: "this customer has visited this shop". Created on login / switch-shop.
CREATE TABLE customer_shop_memberships (
  tenant_id   bigint NOT NULL REFERENCES tenants(id),
  customer_id bigint NOT NULL REFERENCES users(id),
  joined_at   timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, customer_id)
);
CREATE INDEX idx_csm_customer ON customer_shop_memberships (customer_id);

COMMENT ON TABLE customer_shop_memberships IS
  'Shops a global CUSTOMER account has joined. Loyalty rows reference (tenant_id, customer_id) here.';

ALTER TABLE customer_shop_memberships ENABLE ROW LEVEL SECURITY;
ALTER TABLE customer_shop_memberships FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON customer_shop_memberships
  USING (tenant_id = app_current_tenant_id() OR app_is_super_admin())
  WITH CHECK (tenant_id = app_current_tenant_id() OR app_is_super_admin());
-- A customer lists their own shops across tenants (GET /api/v1/loyalty/me/shops).
CREATE POLICY customer_self_read ON customer_shop_memberships
  FOR SELECT USING (
    customer_id = NULLIF(current_setting('app.auth_user_id', true), '')::bigint
  );

GRANT SELECT, INSERT ON TABLE customer_shop_memberships TO smartomni_app;

-- 2. Backfill memberships from current customer ownership and from existing loyalty rows.
INSERT INTO customer_shop_memberships (tenant_id, customer_id)
SELECT tenant_id, id FROM users WHERE role = 'customer' AND tenant_id IS NOT NULL
UNION SELECT tenant_id, customer_id FROM loyalty_claims
UNION SELECT tenant_id, customer_id FROM loyalty_point_accounts
UNION SELECT tenant_id, customer_id FROM loyalty_voucher_issuances
UNION SELECT tenant_id, customer_id FROM loyalty_point_ledger
UNION SELECT tenant_id, customer_id FROM loyalty_reward_requests
UNION SELECT tenant_id, customer_id FROM loyalty_notification_events
ON CONFLICT DO NOTHING;

-- 3. Re-point loyalty customer FKs from users(tenant_id, id) to memberships.
--    Must run before step 6: users(tenant_id, id) is still referenced until then.
ALTER TABLE loyalty_claims
  DROP CONSTRAINT IF EXISTS fk_loyalty_claims_customer,
  ADD CONSTRAINT fk_loyalty_claims_customer FOREIGN KEY (tenant_id, customer_id)
    REFERENCES customer_shop_memberships (tenant_id, customer_id);

ALTER TABLE loyalty_point_accounts
  DROP CONSTRAINT IF EXISTS fk_loyalty_point_accounts_customer,
  ADD CONSTRAINT fk_loyalty_point_accounts_customer FOREIGN KEY (tenant_id, customer_id)
    REFERENCES customer_shop_memberships (tenant_id, customer_id);

ALTER TABLE loyalty_voucher_issuances
  DROP CONSTRAINT IF EXISTS fk_loyalty_voucher_issuances_customer,
  ADD CONSTRAINT fk_loyalty_voucher_issuances_customer FOREIGN KEY (tenant_id, customer_id)
    REFERENCES customer_shop_memberships (tenant_id, customer_id);

ALTER TABLE loyalty_point_ledger
  DROP CONSTRAINT IF EXISTS fk_loyalty_point_ledger_customer,
  ADD CONSTRAINT fk_loyalty_point_ledger_customer FOREIGN KEY (tenant_id, customer_id)
    REFERENCES customer_shop_memberships (tenant_id, customer_id);

ALTER TABLE loyalty_reward_requests
  DROP CONSTRAINT IF EXISTS fk_reward_request_customer,
  ADD CONSTRAINT fk_reward_request_customer FOREIGN KEY (tenant_id, customer_id)
    REFERENCES customer_shop_memberships (tenant_id, customer_id);

ALTER TABLE loyalty_notification_events
  DROP CONSTRAINT IF EXISTS fk_loyalty_notification_customer,
  ADD CONSTRAINT fk_loyalty_notification_customer FOREIGN KEY (tenant_id, customer_id)
    REFERENCES customer_shop_memberships (tenant_id, customer_id);

-- 4. A shop sees the global customer rows of its own members (read only, no UPDATE).
--    References memberships only, never users, so the policy is not recursive.
CREATE POLICY customer_member_read ON users
  FOR SELECT USING (
    role = 'customer' AND tenant_id IS NULL AND EXISTS (
      SELECT 1 FROM customer_shop_memberships m
       WHERE m.customer_id = users.id AND m.tenant_id = app_current_tenant_id())
  );

-- A customer reads the shops they joined (name/subdomain) and their own point accounts in each.
CREATE POLICY customer_member_read ON tenants
  FOR SELECT USING (
    EXISTS (
      SELECT 1 FROM customer_shop_memberships m
       WHERE m.tenant_id = tenants.id
         AND m.customer_id = NULLIF(current_setting('app.auth_user_id', true), '')::bigint)
  );

CREATE POLICY customer_self_read ON loyalty_point_accounts
  FOR SELECT USING (
    customer_id = NULLIF(current_setting('app.auth_user_id', true), '')::bigint
  );

-- 5. Claim eligibility: the customer is no longer required to belong to the claim's tenant.
--    The users row is visible through customer_member_read only when the membership exists,
--    so a missing membership still rejects the claim (fail-closed).
CREATE OR REPLACE FUNCTION loyalty_check_claim_eligibility() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  order_row orders%ROWTYPE;
BEGIN
  SELECT * INTO order_row FROM orders
   WHERE tenant_id = NEW.tenant_id AND id = NEW.order_id FOR SHARE;
  IF NOT FOUND OR order_row.status IS DISTINCT FROM 'completed'
      OR order_row.eligible_for_points_at IS NULL
      OR order_row.eligible_for_points_at > now()
      OR order_row.total_amount IS NULL OR order_row.total_amount < 1000 THEN
    RAISE EXCEPTION 'Order is not eligible for loyalty points'
      USING ERRCODE = '23514';
  END IF;

  IF EXISTS (
    SELECT 1 FROM returns_refunds r
     WHERE r.tenant_id = NEW.tenant_id
       AND r.order_id = NEW.order_id
       AND r.status IN ('approved', 'completed')
  ) THEN
    RAISE EXCEPTION 'Order with approved return/refund is not eligible for loyalty points'
      USING ERRCODE = '23514';
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM users u
     WHERE u.id = NEW.customer_id
       AND u.role = 'customer'
       AND u.status = 'active'
  ) THEN
    RAISE EXCEPTION 'Loyalty claim customer must be an active CUSTOMER member of this shop'
      USING ERRCODE = '23514';
  END IF;

  NEW.eligible_amount_vnd := order_row.total_amount;
  NEW.points_awarded := floor(order_row.total_amount / 1000)::bigint;
  RETURN NEW;
END $$;

-- 6. Existing customers become global accounts. Email is already globally UNIQUE: no merge needed.
UPDATE users SET tenant_id = NULL WHERE role = 'customer' AND tenant_id IS NOT NULL;

COMMENT ON COLUMN users.tenant_id IS
  'NULL for super_admin, global customer accounts, and managers not yet assigned to a shop';
