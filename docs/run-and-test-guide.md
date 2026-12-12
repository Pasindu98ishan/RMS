# Run and test guide — M1.0 to M1.3

How to start the system on your machine and what to try. Written 2026-11-24, orders added 2026-11-30, kitchen screens and POS alerts added 2026-12-03.

## 1. Start

Three terminals (PowerShell), from `E:\RMS`:

```powershell
docker compose -f deploy/docker-compose.dev.yml up -d
```
Database on `localhost:15432` (database `rms`).

```powershell
cd backend
./mvnw spring-boot:run
```
Backend on http://localhost:8080 (profile `dev`). First start applies the migrations (V1–V7) and loads the sample data. Do not run `./mvnw verify` while this is running (Windows locks the jar).

```powershell
cd frontend
npm install
npm run dev
```
Frontend on http://localhost:3000. (Port 5173 does not work on this machine: Windows reserves 5141–5640.)

Restart the backend after pulling any change; it must be running before you open the frontend.

## 2. First use

Open http://localhost:3000. Every device starts at the **login page** (ADR-008).

**Owner, Manager, HR, Inventory, Rider:** just log in. No device setup needed (personal session). Owner and manager land on `/admin`, the rider on `/rider`.

**Cashier, Reception, Kitchen:** can only log in on a registered counter or kitchen device. To register one:
1. On the login page press **Set up this device**.
2. Sign in with the owner account, give the terminal a name, choose the type, press **Register this device**.
   - **Kitchen** needs a station (Kitchen 1 / 2 / 3).
   - **Cashier POS / Reception POS** can pick an ordering point.
3. Press **Go to login**. The login page now shows the terminal name; log in as the cashier/kitchen user. The terminal type decides where you land.

One browser profile = one device; use a private window or another browser to act as a second device.

**Shortcut in a dev build (`npm run dev` against a backend in the `dev` profile):** the login page has a small yellow row **"Dev: use this device as…"** with **Cashier POS, Reception POS, Kitchen 1, Kitchen 2, Kitchen 3, Admin** and **Personal (no device)**. A tap makes this browser that seeded dev terminal (as if registered; the terminal name on the login page changes), **Personal** forgets it. It never appears in a production build, and the dev terminals exist only in the backend's dev profile. Mock mode (`npm run dev:mock`) keeps its own picker on /setup/terminal.

## 3. Logins (dev only)

| User | Password | PIN | Role |
|---|---|---|---|
| `owner` | `owner-dev-pass` | 1234 | Owner |
| `manager1` | `dev-pass-1234` | 1234 | Manager |
| `cashier1` | `dev-pass-1234` | 1234 | Cashier |
| `reception1` | `dev-pass-1234` | 1234 | Reception |
| `kitchen1` | `dev-pass-1234` | 1234 | Kitchen |
| `rider1` | `dev-pass-1234` | 1234 | Rider |
| `inventory1` | `dev-pass-1234` | 1234 | Inventory |
| `hr1` | `dev-pass-1234` | 1234 | HR |

Five wrong passwords lock an account for 15 minutes. Who may log in without a registered device is the permission `LOGIN_ANY_DEVICE` (Admin → Roles); by default Owner, Manager, Rider, Inventory and HR have it.

## 4. Sample data (loaded automatically, never overwrites your edits)

- 3 kitchen stations: Rice & Curry (15 min), Grill (20 min), Juice & Dessert (8 min). Names and times are editable.
- 6 categories, 46 items (25 with a foreign price), 3 modifier groups (Spice level, Extras, Size).
- 12 tables: Indoor 1–8, Garden G1–G4.
- 3 delivery areas (Netolpitiya 150, Nearby 300, Far 500). Default reasons for every reason list.

## 5. What to try

**Admin (log in as `owner` or `manager1` on an Admin terminal)**
- **Menu → Items:** search and filter, create an item (code, one station, local price, optional foreign price, modifier groups), change a price (the audit log records it), deactivate an item.
- **Menu → Categories / Modifiers / Kitchens:** add and edit; change station target minutes.
- **Floor plan:** drag tables (mouse, touch or arrow keys), then **Save plan**. Add a table.
- **Delivery areas / Reasons:** add, edit, switch off.
- **Import:** download a template, edit it, press **Check file** (nothing is saved), then **Import**. Import categories and modifier groups before items. Try a file with a wrong price to see the row/column error report. A blank optional cell clears the value on re-import.
- **Settings:** the new Menu block (sold-out reset each day).
- **Terminals:** register a Kitchen terminal with a station.
- **Audit log:** see what you just did.

**Sold-out toggle (log in as `cashier1` on a Cashier terminal)**
- POS home links to the sold-out screen; tap items to mark them sold out. The cashier cannot open the item admin.

**Roles:** log in as `kitchen1`, `rider1`, `inventory1`, `hr1` and check they see none of the menu admin screens.

**Login rules:** on an unregistered browser, `cashier1` is refused with "only on a registered counter or kitchen device"; `owner` gets in. The audit log shows the browser/IP for every action, and the terminal when there is one.

### What to try for orders (M1.2)

**Set up (once).** Orders need a registered counter device, so log in as the owner on a fresh browser profile (or a private window), open **Set up this device** and register a **Cashier POS** terminal (for example "Cashier 1"), then press **Go to login** and log in as `cashier1`. Register a second terminal of type **Reception POS** in another profile to see the reception view. You land on **/pos**: the floor plan with table colours (grey free, amber occupied, blue bill printed) and the order buttons.

**Dine-in.** Tap a free table, enter the guests, **Start order**. Tap items (or search by name or code, F2 jumps to the search box). An item with a modifier group opens the picker: a required group (Spice level, Size) must be chosen before **Add to order**. Tap the same plain item twice for quantity 2; use + and - on a line, the pencil to edit modifiers or a note. Press **Send to kitchen** (F9); the lines become Sent. Add more and send again. **Mark served**. All amounts shown are the server's.

**Takeaway.** **New takeaway**: nothing is required, just **Start order**; the server gives the next **token** of the day (shown large: "Token 12" on the order, the order lists and the kitchen ticket). A customer name is optional. Add items. There is no Send button on purpose: takeaway orders reach the kitchen only after payment (M1.4). **Hold** puts the order away; **Held orders (n)** on /pos shows them above the open-orders list (scrolls when there are many); open one and press **Recall**. The **Open orders** button on /pos opens a full screen with every open order, a search box (order no, table or customer), type and status chips and a newest/oldest switch.

**Delivery.** **New delivery**: look the customer up by phone (try 0771000001) or create one on the spot, pick the area (the fee appears), **Start order**. Add items and send. **Assign rider** picks one of the active riders. **Delivery board** (button on /pos) shows the orders by stage.

**Credit.** **New credit**: pick the service mode (dine-in, takeaway or delivery) and an active customer. The blocked customer (Sunil Jayasinghe) cannot be picked.

**Move, merge, split.** On a dine-in order: **Move** to a free table, **Merge** into another open dine-in order (both need the same price list; the screen then shows the target order), **Split** moves chosen lines to a new order on a free table. **Details** changes guests, waiter, name/token, address and area.

**Price list with PIN.** Switch **Local prices / Foreign prices** on an order. Before anything is sent it just changes. After a send it asks for a manager or owner approval: enter `manager1` and the PIN from the table above; a wrong PIN shows the server's message. An item with no foreign price (21 of the 46 have none) blocks the change with its name.

**Reception.** On the Reception terminal only **New dine-in** is offered; takeaway, delivery and credit buttons are hidden because that role lacks the permission.

**Live updates.** Open /pos on two browsers or tabs of the same device and create or send an order in one: table colours and the open-orders list change in the other without a reload. A small "Live updates offline" chip appears in the header if the connection drops.

**Admin (owner or manager).** **Riders**: add a rider, edit the phone, deactivate (only active riders appear in Assign rider). **Customers**: search by name, phone or company, filter by credit status, edit, **Block** or **Unblock** credit (new customers are created at the POS).

### What to try for the kitchen (M1.3)

**Set up.** Register a **Kitchen** terminal for Kitchen 1 in one browser profile and log in as `kitchen1`: you land on **/kitchen**, the kitchen screen. Keep a Cashier POS open in a second profile. On the kitchen screen tap **Tap to enable sound** once (browsers block sound until a tap); the speaker button in the header mutes it for the session. On a tablet the first tap also goes full screen; Chrome's menu offers **Install** (the kitchen installs full screen, landscape, and keeps the screen on).

**Tickets.** On the POS send a dine-in order with items for two kitchens (for example Vegetable rice with Egg and a note, plus a Grill item). Within a few seconds a ticket appears on Kitchen 1 with a ding: KOT and order numbers, table, ordering point, items with modifiers and the note, the waiting timer, and "Other kitchens have the rest of this order: Kitchen 2 Grill". Tickets are oldest first; a ticket waiting longer than the station's target minutes turns red with **LATE**.

**Fixed-size tickets.** One row of equal, full-height tickets (4 across at 1280×800), oldest on the left; more tickets scroll sideways (swipe, they snap to a ticket) and "N more tickets →" shows at the right edge. A long ticket scrolls inside its card: swipe the item list; "▼ N more items" shows how many are still below. The waiting time reads `07:32`, then `1 h 05 m`, then `3 d`; a ticket from an earlier day has a grey "Yesterday" (or date) tag.

**One big button.** **Start** (Preparing, amber) then **Ready** (green) then **Handed over**. After each tap **Undo (10)** counts down for 10 seconds; after that the step is final. A handed-over ticket stays greyed for those 10 seconds, then moves to **Done** (last 2 hours, read only, with the handover time and the preparation time).

**Order ready.** When every kitchen of an order has pressed Ready, the POS plays a sound and shows "Order ready #5 - Table 1"; **Ready (n)** on /pos lists the orders to hand over, and the order cards show **Food ready**. Takeaway and delivery orders change to Preparing / Ready; dine-in orders keep "Sent to kitchen" and become **Served** when every ticket is handed over.

**Kitchen status.** The K1 / K2 / K3 dots in the POS header are green while that kitchen screen is open, grey if it was never opened since the server started, red when it stopped for 30 seconds. Close the kitchen tab (or unplug the tablet): within about 30 seconds the POS shows a red "Kitchen offline" bar and repeats an alert sound every 30 seconds. Reopen it: the bar goes and the kitchen reloads its tickets, including the ones sent meanwhile. The kitchen screen itself shows a red "Offline - reconnecting" bar while it cannot reach the server.

**Counter items.** In Admin → Menu items switch on **Counter item (no kitchen)** for things like bottled water (the station disappears); custom items have the same switch. Counter lines show "From counter" on the order, make no kitchen ticket, and an order of only counter items is Served on send.

**Resend.** On the order screen each ticket shows its kitchen, number and status. **Resend** (with a confirmation) sends a copy marked **RESENT** to the same kitchen, for a lost or missed ticket.

**Test receipt.** Admin → **Terminals**: **Print test receipt** on a Cashier or Reception POS queues a receipt for that PC's print agent and shows its status (Queued, Sent, Printed or Failed with the reason). With no print agent running the job turns **Failed** ("No print agent connected") after about a minute; that is expected until the agent is installed. A failed receipt also shows on that POS as "Receipt not printed" with **Retry** (cashier and above) and **Later**.

**Without the backend (`npm run dev:mock`).** Each browser tab can be its own device: on /setup/terminal press a seeded terminal (Kitchen 1 screen, Cashier counter, ...) and log in in that tab (seed users, password in `frontend/src/mocks/seed.ts`). Tabs see each other's events. Console helpers: `rmsMock.markReady(orderNo)` (every kitchen presses Ready), `rmsMock.cancelLine(orderNo, lineNo)` (a sent line becomes CANCELLED: struck through on the kitchen screen with an alert), `rmsMock.pauseHeartbeat(1)` / `rmsMock.pauseHeartbeat(1, false)` (Kitchen 1 goes offline / back), `rmsMock.printerFails(true|false)` (test receipts fail or print).

## 6. Not built yet (don't be surprised)
- **Cancelling a sent line** (manager PIN) comes in M1.4; until then a CANCELLED line on the kitchen screen can only be seen in mock mode.
- **Payment and bills:** no bill, payment, discount or receipt, so orders stay open and tables stay occupied; takeaway orders cannot reach the kitchen (M1.4).
- **Real receipts:** only the test receipt prints; bill receipts and the cash drawer on payment come with billing (M1.4).
- **Shifts, shift status and the alerts bell** in the POS header are placeholders (M1.5 and later).
- **Reports, inventory, booking, HR and the rider app** come in later phases.

## 7. If something goes wrong
- **"Invalid CORS request" or a 403 on setup:** the backend only allows http://localhost:3000 and http://localhost:5173; restart the backend after changes.
- **Frontend won't start (EACCES):** the port is reserved or taken; use `RMS_FRONTEND_PORT=3000` and free that port.
- **Backend can't reach the database:** run the docker command above and check `docker ps`.
- **Need a clean database:** `docker compose -f deploy/docker-compose.dev.yml down -v`, then start again (this deletes all dev data and re-seeds).
- **Try the screens without the backend:** `npm run dev:mock` in `frontend` (in-browser mock data).

## 8. Feedback
Write what you find (screen, what you did, what you expected) in any form; I'll turn it into bug or change items. Note anything the client should decide.
