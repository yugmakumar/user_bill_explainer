BEGIN;

CREATE TABLE IF NOT EXISTS payments (
    payment_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    bill_id TEXT NOT NULL,
    amount NUMERIC(12,2) NOT NULL CHECK (amount > 0),
    currency CHAR(3) NOT NULL,
    payment_method TEXT,
    status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','succeeded','failed')),
    transaction_ref TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    paid_at TIMESTAMPTZ,
    CHECK ((status = 'succeeded') = (paid_at IS NOT NULL))
);

ALTER TABLE payments ADD COLUMN IF NOT EXISTS razorpay_order_id TEXT;
ALTER TABLE payments ALTER COLUMN payment_method DROP NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS payments_razorpay_order ON payments (razorpay_order_id);
CREATE UNIQUE INDEX IF NOT EXISTS payments_provider_payment ON payments (transaction_ref)
    WHERE razorpay_order_id IS NOT NULL;
-- Each issued bill revision is paid in full through one active order.
CREATE UNIQUE INDEX IF NOT EXISTS payments_active_bill ON payments (bill_id)
    WHERE status IN ('pending','succeeded');
ALTER TABLE payments DROP COLUMN IF EXISTS idempotency_key;
COMMIT;
