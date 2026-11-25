-- Seed data from the shared specification fixtures.
-- Idempotent by NOT EXISTS guard: portable across PostgreSQL and H2 (PostgreSQL mode),
-- unlike ON CONFLICT which H2 rejects for multi-row VALUES inserts.
-- The owner password is a PBKDF2-SHA256 verifier for the DEMO password only,
-- committed solely so local startup never fails for lack of configuration.
-- Local demo credentials: owner / demo-pass-2026 (see README; never use in production).

INSERT INTO category (id, name)
SELECT 'beverages', 'Beverages' WHERE NOT EXISTS (SELECT 1 FROM category WHERE id = 'beverages');
INSERT INTO category (id, name)
SELECT 'bakery', 'Bakery' WHERE NOT EXISTS (SELECT 1 FROM category WHERE id = 'bakery');

INSERT INTO menu_item (id, category_id, name, price_minor, currency, available_stock, available, version)
SELECT 'cappuccino', 'beverages', 'Cappuccino', 450, 'USD', 10, TRUE, 0
WHERE NOT EXISTS (SELECT 1 FROM menu_item WHERE id = 'cappuccino');
INSERT INTO menu_item (id, category_id, name, price_minor, currency, available_stock, available, version)
SELECT 'croissant', 'bakery', 'Croissant', 350, 'USD', 8, TRUE, 0
WHERE NOT EXISTS (SELECT 1 FROM menu_item WHERE id = 'croissant');
INSERT INTO menu_item (id, category_id, name, price_minor, currency, available_stock, available, version)
SELECT 'cookie', 'bakery', 'Cookie', 250, 'USD', 12, TRUE, 0
WHERE NOT EXISTS (SELECT 1 FROM menu_item WHERE id = 'cookie');

INSERT INTO combo_offer (id, name, first_item_id, second_item_id, bundle_price_minor, active)
SELECT 'coffee-pastry', 'Coffee and pastry', 'cappuccino', 'croissant', 700, TRUE
WHERE NOT EXISTS (SELECT 1 FROM combo_offer WHERE id = 'coffee-pastry');

INSERT INTO owner_account (id, username, password_hash, created_at)
SELECT '7f6b9c2e-1111-4111-8111-000000000001', 'owner',
       'pbkdf2_sha256$120000$jDPCSasu5EhKmufv+M82xg==$Z6PJ76s9UoBnMz4kdvsPiIoD1kOuMdSMKXDRw2dQrgU=',
       TIMESTAMP '2026-01-01 00:00:00+00'
WHERE NOT EXISTS (SELECT 1 FROM owner_account WHERE username = 'owner');
