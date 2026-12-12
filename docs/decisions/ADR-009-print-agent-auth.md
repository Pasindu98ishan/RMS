# ADR-009: How the print agent authenticates

**Status:** Accepted · 2026-11-30 · Builds on [ADR-003](ADR-003-kitchen-screens-and-printing.md) and [ADR-006](ADR-006-auth-and-terminals.md) · M1.3

## Context
The print agent is a small Java service on each POS PC. It receives receipt jobs and reports whether they printed. It runs unattended (no cashier logged in, no password to type), starts with the PC, and must never be able to do more than print for its own terminal. ADR-003 says the agent is the terminal, not a user.

## Decision
1. **Identity = the terminal's device token.** The token and terminal id come from terminal registration (ADR-006). The agent stores them in its config file (file permissions: the service account only). It has **no user, no password and no access token**.
2. **Every agent call proves the same two values:** header `X-Terminal-Id` (the terminal id) and header `X-Device-Token` (the token). The server compares the SHA-256 of the token with `terminal.device_token_hash`, exactly as terminal login does. Unknown terminal, wrong token, or a deactivated terminal: **401 `AGENT_UNAUTHORIZED`** (the same answer for all three, so nothing leaks).
3. **REST (agent operations are `x-permission: PUBLIC`, marked `x-device-auth: true` in the contract):**
   - `GET /print-agent/jobs` returns the jobs of **its own** terminal that are QUEUED or SENT (catch-up after a reconnect or restart).
   - `POST /print-jobs/{jobId}/ack` reports PRINTED or FAILED. The job must belong to the caller's terminal; any other job id is **403** and nothing changes. `ack` is idempotent (a repeated PRINTED is 200 and changes nothing; a PRINTED job never goes back to FAILED).
4. **STOMP:** the CONNECT frame carries the same two headers instead of `Authorization`. The session may subscribe **only** to `/topic/print.{its own terminal id}`; any other destination, and any send, is refused with an ERROR frame. A bearer token cannot subscribe to a print topic (the POS sees print results through `/topic/pos.alerts` and REST).
5. **Revocation:** deactivating the terminal (ADR-006) makes the next REST call 401 and the next CONNECT fail; an already open WebSocket gets no further jobs (the server pushes only to active terminals, and the 60 s stuck-job rule fails anything unacknowledged) and cannot reconnect. Re-registering the terminal issues a new token, which invalidates the old one.
6. **Presence:** the server counts an agent as connected while its session holds the print subscription. A job queued while no agent is connected is pushed when it subscribes; a job still unacknowledged after 60 s becomes FAILED (`PRINT_FAILED` alert) so the POS can offer a retry.
7. **Transport:** the agent must use `https`/`wss` in production (the token is a bearer secret). Tokens are never logged by agent or server.

## Consequences
- A stolen agent config lets someone read that terminal's receipt jobs and ack them, nothing else (no orders, no users, no other terminal). The owner can cut it off at once by deactivating the terminal.
- No new credential store: the agent reuses the device token that terminal registration already creates.
- The contract gets a second kind of caller. Permission-matrix tests treat these operations as PUBLIC and test the device-token rules separately.
