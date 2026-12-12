# RMS print agent

A small Java 21 service that runs on each POS PC (Cashier and Reception) and prints receipts on the 80 mm receipt printer, including the cash drawer kick (ADR-003). Kitchens use screens, so the agent never prints KOTs.

## What it does
- Connects to the backend as **its terminal**, not as a user (ADR-009): the terminal id and the device token from terminal registration, sent as `X-Terminal-Id` and `X-Device-Token`. No user password is stored. Deactivating the terminal in Admin cuts the agent off.
- Subscribes to `/topic/print.{terminalId}` over STOMP / WebSocket (`{server.url}/ws`) and prints every `PRINT_JOB`. After every (re)connect it also loads the waiting jobs over REST (`GET /api/v1/print-agent/jobs`), so jobs queued while it was away are not lost.
- Renders the server's receipt document (48 columns, text mode, English only) to ESC/POS: initialise, alignment, bold, double size, two-column rows, rules, feed, partial cut, drawer kick (`ESC p 0 25 250`).
- Prints a job id **once**: the ids of the last 500 printed jobs are kept in `state.file`, so a re-sent job, a reconnect or a restart never prints the same receipt twice. A duplicate is acknowledged again without printing.
- Tries the printer 3 times (2 s apart), then reports `FAILED` with the printer's error; the POS shows "Receipt not printed - retry". A printed job is reported `PRINTED` (`POST /api/v1/print-jobs/{id}/ack`).
- Reconnects after a network drop with a growing delay (1, 2, 4 ... 60 s).

## Build and test
```bash
../backend/mvnw -f pom.xml verify      # unit tests + target/print-agent.jar (one runnable jar)
```
The tests check the rendered bytes, the once-only rule across a restart, the retry and failure report, the reconnect loop and the dry-run file.

## Run
1. Register the POS terminal (Admin > Terminals, or `POST /api/v1/terminals`) and note its id and device token.
2. Copy `print-agent.example.properties` to `print-agent.properties`, fill in `server.url`, `terminal.id`, `device.token` and the printer.
3. `java -jar target/print-agent.jar print-agent.properties`

### Dry run (no printer)
Set `printer.type=FILE`: the ESC/POS bytes are appended to `printer.file`. Then queue a test receipt from Admin > Terminals > Print test receipt (or `POST /api/v1/terminals/{id}/test-print` as the owner) and check that the file grows and the job turns PRINTED. Inspect the bytes with a hex viewer, or copy the file to a real printer later (`copy /b receipts.bin \\\\PC\\PrinterShare` on Windows).

### Printers
| `printer.type` | Use | Settings |
|---|---|---|
| `LAN` | Network receipt printer | `printer.host`, `printer.port` (9100) |
| `SYSTEM` | USB printer installed in Windows (raw, the driver does not reformat) | `printer.name` exactly as in Windows |
| `FILE` | Dry run | `printer.file` |

### As a Windows service
Run it with a service wrapper (for example WinSW or NSSM) as a dedicated account that alone can read `print-agent.properties`. Start: automatic. The agent logs to standard output (java.util.logging); point the wrapper's log at a file.

The real printer and cash drawer are checked on site in M1.6.
