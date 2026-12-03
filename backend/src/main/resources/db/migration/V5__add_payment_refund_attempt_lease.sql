ALTER TABLE payments ADD COLUMN refund_attempt_lease_until DATETIME NULL;

-- Give pre-existing in-progress requests a lease based on their last update time,
-- so rolling deployment does not let a new instance reclaim an active old request.
UPDATE payments
SET refund_attempt_lease_until = DATE_ADD(updated_at, INTERVAL 2 MINUTE)
WHERE refund_method = 'VNPAY_REFUND_IN_PROGRESS'
  AND updated_at IS NOT NULL;
