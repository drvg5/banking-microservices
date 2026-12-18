-- One Postgres instance, one database per service. Services never share tables.
-- (In production each would usually be its own instance/cluster; see docs/stages/00-foundation.md.)
CREATE DATABASE customer_db;
CREATE DATABASE account_db;
CREATE DATABASE transaction_db;
CREATE DATABASE notification_db;
