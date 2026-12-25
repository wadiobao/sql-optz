CREATE TABLE customers (
    id BIGSERIAL PRIMARY KEY,
    full_name TEXT NOT NULL,
    email TEXT NOT NULL,
    cccd TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_customers_email ON customers (email);

CREATE TABLE ledger_entries (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    amount_cents BIGINT NOT NULL,
    entry_type TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT NOW()
);

INSERT INTO customers (full_name, email, cccd) VALUES
    ('Nguyen Van A', 'a@example.com', '079099000111'),
    ('Tran Thi B', 'b@example.com', '079099000222');

INSERT INTO ledger_entries (account_id, amount_cents, entry_type) VALUES
    (1001, 500000, 'CREDIT'),
    (1001, -120000, 'DEBIT');
