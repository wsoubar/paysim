CREATE INDEX idx_payment_status_created_at_id
    ON payment (status, created_at, id);
