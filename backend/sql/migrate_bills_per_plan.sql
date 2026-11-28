-- One-time migration for existing databases: usage and bills are kept per plan,
-- so a user can have usage and bills for several plans (for example postpaid and WiFi).
BEGIN;

ALTER TABLE daily_usage DROP CONSTRAINT daily_usage_pkey;
ALTER TABLE daily_usage ADD PRIMARY KEY (user_id, plan_id, usage_date);

ALTER TABLE bills ADD COLUMN plan_id text
    GENERATED ALWAYS AS (bill_snapshot ->> 'planId') STORED NOT NULL;
-- Default name of the old UNIQUE (user_id, billing_month, revision); check with \d bills.
ALTER TABLE bills DROP CONSTRAINT bills_user_id_billing_month_revision_key;
ALTER TABLE bills ADD UNIQUE (user_id, plan_id, billing_month, revision);

COMMIT;
