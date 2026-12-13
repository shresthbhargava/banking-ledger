-- Runs once when the postgres container is first created.
-- The tests use their own database so they never wipe your dev data.
CREATE DATABASE ledger_test_db OWNER ledger_user;
