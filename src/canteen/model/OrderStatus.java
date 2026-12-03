package canteen.model;

/**
 * Lifecycle states of a canteen order.
 * State Machine: PLACED -> PREPARING -> READY -> COLLECTED, or PLACED -> CANCELLED.
 */
public enum OrderStatus {
    PLACED,
    PREPARING,
    READY,
    COLLECTED,
    CANCELLED
}
