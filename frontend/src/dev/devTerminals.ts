/**
 * DEV BUILD ONLY. The six fixed terminals the backend seeds in its `dev` profile (owner request
 * 2026-12-08; source of truth: backend/src/main/java/com/santhula/rms/devseed/DevTerminals.java).
 * The tokens are public dev values that work only against a dev-profile backend. This file is
 * imported only behind `import.meta.env.DEV`, so a production build contains neither these ids nor
 * the tokens (checked with `npm run build` + a grep of dist/).
 */
import type { TerminalType } from '@/api/types'

export interface DevTerminal {
  /** data-testid suffix: dev-terminal-<key>. */
  key: 'cashier' | 'reception' | 'kitchen-1' | 'kitchen-2' | 'kitchen-3' | 'admin'
  label: string
  id: string
  name: string
  type: TerminalType
  deviceToken: string
}

export const DEV_TERMINALS: readonly DevTerminal[] = [
  {
    key: 'cashier',
    label: 'Cashier POS',
    id: '00000000-0000-0000-0de0-000000000001',
    name: 'DEV Cashier POS',
    type: 'CASHIER_POS',
    deviceToken: 'dev-cashier-pos-token',
  },
  {
    key: 'reception',
    label: 'Reception POS',
    id: '00000000-0000-0000-0de0-000000000002',
    name: 'DEV Reception POS',
    type: 'RECEPTION_POS',
    deviceToken: 'dev-reception-pos-token',
  },
  {
    key: 'kitchen-1',
    label: 'Kitchen 1',
    id: '00000000-0000-0000-0de0-000000000003',
    name: 'DEV Kitchen 1',
    type: 'KITCHEN',
    deviceToken: 'dev-kitchen-1-token',
  },
  {
    key: 'kitchen-2',
    label: 'Kitchen 2',
    id: '00000000-0000-0000-0de0-000000000004',
    name: 'DEV Kitchen 2',
    type: 'KITCHEN',
    deviceToken: 'dev-kitchen-2-token',
  },
  {
    key: 'kitchen-3',
    label: 'Kitchen 3',
    id: '00000000-0000-0000-0de0-000000000005',
    name: 'DEV Kitchen 3',
    type: 'KITCHEN',
    deviceToken: 'dev-kitchen-3-token',
  },
  {
    key: 'admin',
    label: 'Admin',
    id: '00000000-0000-0000-0de0-000000000006',
    name: 'DEV Admin',
    type: 'ADMIN',
    deviceToken: 'dev-admin-token',
  },
]
