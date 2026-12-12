-- M1.2 seed (Q-M12-1, docs/requirements/m1.2-scope.md §10). Re-run by the test profile's database reset after V2,
-- so INSERT / UPDATE only.
-- ORDER_CREATE alone allows DINE_IN orders; TAKEAWAY, DELIVERY and CREDIT also need ORDER_CREATE_NON_DINE_IN.
-- Reception keeps ORDER_CREATE only, so it can create dine-in orders only (roles-permissions.md ¹).
UPDATE permission SET description = 'Create dine-in orders and edit orders' WHERE code = 'ORDER_CREATE';

INSERT INTO permission (code, description, module, sort_order) VALUES
  ('ORDER_CREATE_NON_DINE_IN', 'Create takeaway, delivery and credit orders', 'ORDERS', 105);

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id FROM role r, permission p
 WHERE p.code = 'ORDER_CREATE_NON_DINE_IN'
   AND r.system_code IN ('OWNER', 'MANAGER', 'CASHIER');
