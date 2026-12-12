-- Owner change requests (docs/requirements/m1.3-scope.md section 9, client decisions 10 and 11).
--
-- CR-3 Counter items: an item can be a "counter item (no kitchen)": it has no kitchen station, makes no KOT and the
-- cashier hands it over. Every other item keeps exactly one station (P1-MENU-07 now reads "every kitchen item").
-- Order lines snapshot the flag when they are added, like the name and price, so a later menu change does not move
-- lines that were already ordered. Existing rows are kitchen items (counter_item = false, station set).
ALTER TABLE menu_item ADD COLUMN counter_item boolean NOT NULL DEFAULT false;
ALTER TABLE menu_item ALTER COLUMN kitchen_station_id DROP NOT NULL;
ALTER TABLE menu_item ADD CONSTRAINT ck_menu_item_station_or_counter CHECK (counter_item = (kitchen_station_id IS NULL));

ALTER TABLE order_line ADD COLUMN counter_item boolean NOT NULL DEFAULT false;
ALTER TABLE order_line ALTER COLUMN kitchen_station_id DROP NOT NULL;
ALTER TABLE order_line ADD CONSTRAINT ck_order_line_station_or_counter CHECK (counter_item = (kitchen_station_id IS NULL));

-- CR-1 Takeaway token: the server now assigns token_no on create (number_counter 'TOKEN:<business date>', gap-free).
-- The V10 check on order_takeaway (takeaway_name IS NOT NULL OR token_no IS NOT NULL) already allows a row with a
-- token and no name, so no constraint changes. Existing orders keep the token typed at the time.
COMMENT ON COLUMN order_takeaway.token_no IS 'Assigned by the server per business day since 0.6.0 (CR-1); older rows keep the typed token';
