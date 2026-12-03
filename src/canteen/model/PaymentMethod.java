package canteen.model;

/**
 * How the customer intends to pay at the pickup counter (simulated, no real payment is taken).
 */
public enum PaymentMethod {
    CASH("Cash at counter"),
    CARD("Card"),
    WALLET("Campus wallet");

    private final String label;

    PaymentMethod(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /**
     * Parses a form value, falling back to CASH for anything unknown.
     */
    public static PaymentMethod fromString(String value) {
        if (value != null) {
            for (PaymentMethod m : values()) {
                if (m.name().equalsIgnoreCase(value.trim())) {
                    return m;
                }
            }
        }
        return CASH;
    }
}
