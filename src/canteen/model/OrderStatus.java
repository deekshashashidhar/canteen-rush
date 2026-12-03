package canteen.model;

/**
 * Lifecycle states of a canteen order.
 * State Machine: PLACED -> PREPARING -> READY -> COLLECTED, or PLACED -> CANCELLED.
 * PREPARING -> READY only happens when staff presses "Ready for pickup"; until then a cooked
 * order stays PREPARING (see Order#isAwaitingStaff()).
 */
public enum OrderStatus {
    PLACED,
    PREPARING,
    READY,
    COLLECTED,
    CANCELLED
}
