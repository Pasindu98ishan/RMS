package com.santhula.rms.orders.domain;

/**
 * Actions on an order (contract OrderAction). The API returns those allowed now as {@code allowedActions}, so the
 * POS shows only them (P1-ORD-09). Each action needs a permission on top of being legal in the state machine.
 */
public enum OrderAction {
    UPDATE_ORDER("ORDER_CREATE", "be changed"),
    ADD_LINE("ORDER_CREATE", "get new items"),
    EDIT_LINES("ORDER_CREATE", "have its items changed"),
    CHANGE_PRICE_LIST("ORDER_CREATE", "change its price list"),
    SEND_TO_KITCHEN("ORDER_CREATE", "be sent to the kitchen"),
    MARK_SERVED("ORDER_CREATE", "be marked served"),
    HOLD("ORDER_CREATE", "be held"),
    RECALL("ORDER_CREATE", "be recalled"),
    MOVE_TABLE("ORDER_TABLE_OPS", "move to another table"),
    MERGE("ORDER_TABLE_OPS", "be merged"),
    SPLIT("ORDER_TABLE_OPS", "be split"),
    ASSIGN_RIDER("DELIVERY_MANAGE", "get a rider"),
    MARK_PICKED_UP("DELIVERY_MANAGE", "be marked picked up"),
    MARK_DELIVERED("DELIVERY_MANAGE", "be marked delivered");

    private final String permission;
    private final String phrase;

    OrderAction(String permission, String phrase) {
        this.permission = permission;
        this.phrase = phrase;
    }

    /** Permission code the caller needs for this action. */
    public String permission() {
        return permission;
    }

    /** Ends "This order cannot …" in error messages. */
    public String phrase() {
        return phrase;
    }
}
