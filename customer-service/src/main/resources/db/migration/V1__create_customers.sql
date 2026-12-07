CREATE TABLE customers (
    id          UUID PRIMARY KEY,
    first_name  VARCHAR(100) NOT NULL,
    last_name   VARCHAR(100) NOT NULL,
    email       VARCHAR(255) NOT NULL UNIQUE,
    phone       VARCHAR(30),
    kyc_status  VARCHAR(20)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL
);
