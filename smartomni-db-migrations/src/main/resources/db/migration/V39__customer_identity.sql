-- =========================================================
-- SMARTOMNI - V39__customer_identity.sql
-- Customer identity: verified email, a member code per shop, and per-shop consent to share contact details.
-- See specs/customer-list-and-identity.md.
-- =========================================================

SET LOCAL app.user_role = 'super_admin';

-- NULL = not verified. Existing customers must verify before their next loyalty claim.
ALTER TABLE users ADD COLUMN email_verified_at timestamptz;

-- The volatile default gives every existing row its own code.
ALTER TABLE customer_shop_memberships
  ADD COLUMN member_code varchar(10) NOT NULL
    DEFAULT upper(substr(replace(gen_random_uuid()::text, '-', ''), 1, 10)),
  ADD COLUMN contact_consent_at timestamptz,
  ADD CONSTRAINT uq_customer_shop_memberships_code UNIQUE (tenant_id, member_code);

COMMENT ON COLUMN users.email_verified_at IS 'When the email owner confirmed an OTP; NULL = not verified';
COMMENT ON COLUMN customer_shop_memberships.member_code IS 'Text code identifying the customer at this shop';
COMMENT ON COLUMN customer_shop_memberships.contact_consent_at IS
  'When the customer agreed to show email/phone to this shop; NULL = contact details are masked';

-- Only the consent is mutable; the member code is fixed.
GRANT UPDATE (contact_consent_at) ON TABLE customer_shop_memberships TO smartomni_app;
