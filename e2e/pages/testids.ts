/**
 * data-testid values the page objects rely on. They match frontend/src (checked 2026-11-22); a missing hook
 * is filed as a Low bug for frontend-dev (test-plan Q28).
 */
export const TID = {
  login: {
    username: 'login-username',
    password: 'login-password',
    submit: 'login-submit',
    error: 'login-error',
  },
  terminalSetup: {
    ownerUsername: 'setup-username',
    ownerPassword: 'setup-password',
    name: 'terminal-name',
    type: 'terminal-type',
    station: 'terminal-station',
    submit: 'terminal-register',
    registered: 'terminal-registered',
    gotoLogin: 'terminal-goto-login',
    current: 'terminal-current',
    error: 'terminal-error',
    forget: 'terminal-forget',
  },
  shell: {
    nav: 'app-nav',
    navItem: (route: string) => `nav-${route.replace(/^\//, '').replace(/\//g, '-') || 'home'}`,
    userMenu: 'user-menu',
    logout: 'logout',
    terminalName: 'header-terminal',
    forbidden: 'forbidden-page',
  },
  idle: {
    overlay: 'idle-lock-overlay',
  },
  pinPrompt: {
    dialog: 'pin-prompt',
    approver: 'pin-approver',
    pin: 'pin-input',
    submit: 'pin-submit',
    error: 'pin-error',
  },
  users: {
    table: 'users-table',
    row: (username: string) => `user-row-${username}`,
    create: 'user-create',
    username: 'user-username',
    fullName: 'user-fullname',
    password: 'user-password',
    pin: 'user-pin',
    roles: 'user-roles',
    station: 'user-station',
    save: 'user-save',
    unlock: (username: string) => `user-unlock-${username}`,
    resetPin: (username: string) => `user-reset-pin-${username}`,
    lockedBadge: (username: string) => `user-locked-${username}`,
  },
  roles: {
    list: 'roles-list',
    row: (name: string) => `role-row-${name}`,
    create: 'role-create',
    name: 'role-name',
    permission: (code: string) => `perm-${code}`,
    save: 'role-save',
    delete: 'role-delete',
  },
  terminals: {
    table: 'terminals-table',
    row: (name: string) => `terminal-row-${name}`,
    deactivate: (name: string) => `terminal-deactivate-${name}`,
  },
  settings: {
    restaurantName: 'set-restaurant-name',
    restaurantAddress: 'set-restaurant-address',
    restaurantPhone: 'set-restaurant-phone',
    receiptFooter: 'set-receipt-footer',
    serviceCharge: (orderType: string) => `set-sc-${orderType}`,
    taxEnabled: 'set-tax-enabled',
    taxRate: 'set-tax-rate',
    businessDayStart: 'set-business-day-start',
    idleTimeout: (terminalType: string) => `set-idle-${terminalType}`,
    stationTarget: (station: string) => `set-station-target-${station}`,
    save: 'settings-save',
    fieldError: (field: string) => `field-error-${field}`,
  },
  audit: {
    from: 'audit-from',
    to: 'audit-to',
    user: 'audit-user',
    action: 'audit-action',
    entity: 'audit-entity',
    search: 'audit-search',
    table: 'audit-table',
    row: 'audit-row',
    time: 'audit-time',
    export: 'audit-export',
    nextPage: 'audit-next',
  },
  /**
   * M1.2 POS screens (screens.md "POS"). PROPOSED ids written from the contract before the frontend existed
   * (2026-11-29): the frontend reports its real ids and this block is adjusted then (test-plan Q44). `<n>` is the
   * table number, `<no>` the order number, `<code>` an item code, `<ACTION>` an OrderAction value.
   */
  pos: {
    floor: 'pos-floor',
    table: (n: string) => `pos-table-${n}`, // carries data-status="FREE|OCCUPIED|BILL_PRINTED"
    newTakeaway: 'pos-new-takeaway',
    newDelivery: 'pos-new-delivery',
    newCredit: 'pos-new-credit',
    heldOrder: (no: number) => `pos-held-${no}`,
    openOrder: (no: number) => `pos-order-row-${no}`,
    openOrderToken: (no: number) => `pos-order-row-token-${no}`, // CR-1
    readyToken: (no: number) => `pos-ready-token-${no}`,
    itemCounter: 'item-counter', // CR-3 admin item dialog switch
    customCounter: 'custom-counter', // CR-3 custom item dialog switch
    dineInGuests: 'new-dine-in-guests',
    dineInCreate: 'new-dine-in-create',
    takeawayName: 'takeaway-name',
    takeawayToken: 'takeaway-token',
    takeawayCreate: 'takeaway-create',
    order: {
      screen: 'order-screen',
      no: 'order-no',
      status: 'order-status',
      type: 'order-type',
      menuSearch: 'menu-search',
      category: (name: string) => `menu-cat-${name}`,
      item: (code: string) => `menu-item-${code}`,
      line: (lineNo: number) => `cart-line-${lineNo}`,
      lineStatus: (lineNo: number) => `cart-line-status-${lineNo}`,
      subtotal: 'cart-subtotal',
      serviceCharge: 'cart-service-charge',
      total: 'cart-total',
      action: (a: string) => `order-action-${a}`, // order-action-SEND_TO_KITCHEN, -HOLD, -RECALL, -MARK_SERVED, ...
      kotCount: 'order-kot-count',
      token: 'order-token', // CR-1
      lineCounter: (lineNo: number) => `cart-line-counter-${lineNo}`, // CR-3 "from counter"
    },
    modifier: {
      dialog: 'modifier-dialog',
      option: (name: string) => `modifier-option-${name}`,
      add: 'modifier-add',
      error: 'modifier-error',
    },
    delivery: {
      board: 'delivery-board',
      card: (no: number) => `delivery-card-${no}`,
      assign: (no: number) => `delivery-assign-${no}`,
      rider: (name: string) => `rider-option-${name}`,
      confirm: 'rider-confirm',
    },
  },
  /** M1.3 kitchen screen (frontend ids reported 2026-12-03). `<no>` = KOT number, `<n>` = line number from 1. */
  kds: {
    terminal: 'header-terminal',
    connection: 'connection-status', // data-state="ok|connecting|down"
    offlineBanner: 'offline-banner',
    navBoard: 'kds-nav-board',
    navDone: 'kds-nav-done',
    clock: 'kds-clock',
    soundToggle: 'kds-sound-toggle',
    soundEnable: 'kds-sound-enable',
    board: 'kds-board',
    grid: 'kds-grid',
    empty: 'kds-empty',
    loadError: 'kds-load-error',
    cancelAlerts: 'kds-cancel-alerts',
    cancelAlert: (no: number) => `kds-cancel-alert-${no}`,
    cancelAlertOk: 'kds-cancel-alert-ok',
    kot: (no: number) => `kds-kot-${no}`, // data-status="NEW|PREPARING|READY|HANDED_OVER"
    order: (no: number) => `kds-order-${no}`,
    point: (no: number) => `kds-point-${no}`,
    status: (no: number) => `kds-status-${no}`,
    late: (no: number) => `kds-late-${no}`,
    timer: (no: number) => `kds-timer-${no}`,
    more: (no: number) => `kds-more-${no}`, // CR-2: "N more items" when the list scrolls inside the card
    old: (no: number) => `kds-old-${no}`,
    moreTickets: 'kds-more-tickets', // "N more tickets →" when the row scrolls sideways (header bar) // CR-4: "Yesterday" / date tag on a ticket from an earlier business day
    resent: (no: number) => `kds-resent-${no}`,
    others: (no: number) => `kds-others-${no}`,
    action: (no: number) => `kds-action-${no}`, // one button: Start / Ready / Handed over
    undo: (no: number) => `kds-undo-${no}`,
    clear: (no: number) => `kds-clear-${no}`,
    handed: (no: number) => `kds-handed-${no}`,
    handedAt: (no: number) => `kds-handed-at-${no}`,
    line: (no: number, n: number) => `kds-line-${no}-${n}`,
    lineCancelled: (no: number, n: number) => `kds-line-cancelled-${no}-${n}`,
    done: 'kds-done',
    doneGrid: 'kds-done-grid',
    doneEmpty: 'kds-done-empty',
    doneError: 'kds-done-error',
    doneReload: 'kds-done-reload',
  },
  /** M1.3 POS header alerts, ready list, order-screen KOTs and admin test print (frontend ids reported 2026-12-03). */
  posAlerts: {
    kitchenStatus: (n: number) => `kitchen-status-k${n}`, // data-state="ONLINE|OFFLINE|UNKNOWN"
    kitchenOffline: 'kitchen-offline-banner',
    printFailed: 'print-failed-banner',
    printRetry: 'print-failed-retry',
    printLater: 'print-failed-later',
    soundToggle: 'pos-sound-toggle',
    soundEnable: 'pos-sound-enable',
    readyButton: 'pos-ready-orders', // "Ready (n)"
    readyDialog: 'ready-orders-dialog',
    readyEmpty: 'ready-empty',
    readyOrder: (orderNo: number) => `pos-ready-${orderNo}`,
    orderRowReady: (orderNo: number) => `pos-order-row-ready-${orderNo}`,
    orderKots: 'order-kots',
    orderKot: (kotNo: number) => `order-kot-${kotNo}`, // data-status
    orderKotStatus: (kotNo: number) => `order-kot-status-${kotNo}`,
    orderKotResent: (kotNo: number) => `order-kot-resent-${kotNo}`,
    kotResend: (kotNo: number) => `order-kot-resend-${kotNo}`, // opens the shared ConfirmDialog (confirm-accept)
    orderKitchenReady: 'order-kitchen-ready',
    confirmAccept: 'confirm-accept',
    terminalTestPrint: (name: string) => `terminal-test-print-${name}`,
    terminalPrintStatus: (name: string) => `terminal-print-status-${name}`,
  },
  toast: 'toast',
} as const;
