import { auditHandlers } from './audit'
import { authHandlers } from './auth'
import { catalogSettingsHandlers } from './catalogSettings'
import { floorHandlers } from './floor'
import { importHandlers } from './importer'
import { kitchenHandlers } from './kitchen'
import { menuHandlers } from './menu'
import { orderHandlers } from './orders'
import { peopleHandlers } from './people'
import { printingHandlers } from './printing'
import { gatekeeper } from './gatekeeper'
import { roleHandlers } from './roles'
import { settingsHandlers } from './settings'
import { terminalHandlers } from './terminals'
import { userHandlers } from './users'

/** All 120 operations (M1.0 - M1.3). The gatekeeper runs first (token, terminal, x-permission). */
export const handlers = [
  gatekeeper,
  ...authHandlers,
  ...userHandlers,
  ...roleHandlers,
  ...terminalHandlers,
  ...auditHandlers,
  ...settingsHandlers,
  ...menuHandlers,
  // Literal paths first: GET /tables/status must win over GET /tables/{tableId}.
  ...orderHandlers,
  // Literal /kots/done before /kots/{kotId}.
  ...kitchenHandlers,
  ...printingHandlers,
  ...floorHandlers,
  ...catalogSettingsHandlers,
  ...importHandlers,
  ...peopleHandlers,
]
