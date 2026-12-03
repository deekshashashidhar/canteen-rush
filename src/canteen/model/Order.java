package canteen.model;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Represents a customer order moving through the canteen kitchen pipeline.
 */
public class Order {
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final int id;
    private final String customerName;
    private final List<Orderable> items;
    private final String timestamp;
    private final PaymentMethod paymentMethod;
    private final long placedAtMillis;
    private volatile OrderStatus status;
    private volatile String assignedCook;
    private volatile long prepStartedAtMillis;
    private volatile long readyAtMillis;
    /** When the cook's estimated cooking time ran out; the order then waits for staff to mark it ready. */
    private volatile long cookedAtMillis;

    public Order(int id, String customerName, List<Orderable> items) {
        this(id, customerName, items, PaymentMethod.CASH);
    }

    public Order(int id, String customerName, List<Orderable> items, PaymentMethod paymentMethod) {
        this.id = id;
        this.customerName = customerName;
        // Defensive copy so clearing the caller's cart does not mutate this Order.
        this.items = Collections.unmodifiableList(new ArrayList<>(items));
        this.timestamp = LocalTime.now().format(TIME_FMT);
        this.status = OrderStatus.PLACED;
        this.paymentMethod = paymentMethod != null ? paymentMethod : PaymentMethod.CASH;
        this.placedAtMillis = System.currentTimeMillis();
    }

    public int getId() {
        return id;
    }

    public String getCustomerName() {
        return customerName;
    }

    public List<Orderable> getItems() {
        return items;
    }

    public String getTimestamp() {
        return timestamp;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
        long now = System.currentTimeMillis();
        if (status == OrderStatus.PREPARING) {
            prepStartedAtMillis = now;
        } else if (status == OrderStatus.READY) {
            readyAtMillis = now;
        }
    }

    public PaymentMethod getPaymentMethod() {
        return paymentMethod;
    }

    public long getPlacedAtMillis() {
        return placedAtMillis;
    }

    public long getReadyAtMillis() {
        return readyAtMillis;
    }

    /** Called by the cook when the dish's prep time has run out; staff still has to confirm it is ready. */
    public void markCooked() {
        if (status == OrderStatus.PREPARING && cookedAtMillis == 0) {
            cookedAtMillis = System.currentTimeMillis();
        }
    }

    /** True once the cooking time is over but staff has not yet marked the order ready for pickup. */
    public boolean isAwaitingStaff() {
        return status == OrderStatus.PREPARING && cookedAtMillis > 0;
    }

    /** First word of the customer's name, used on public boards to avoid showing full names. */
    public String getDisplayName() {
        String trimmed = customerName.trim();
        int space = trimmed.indexOf(' ');
        return space > 0 ? trimmed.substring(0, space) : trimmed;
    }

    /** Whole seconds of cooking left for an order that is being prepared (0 otherwise). */
    public int getRemainingPrepSeconds() {
        if (status != OrderStatus.PREPARING || prepStartedAtMillis == 0 || cookedAtMillis > 0) {
            return 0;
        }
        long elapsed = System.currentTimeMillis() - prepStartedAtMillis;
        long remaining = getPrepSeconds() * 1000L - elapsed;
        return (int) Math.max(0, Math.ceil(remaining / 1000.0));
    }

    /** 0-100 cooking progress for an order that is being prepared. */
    public int getProgressPercent() {
        if (status == OrderStatus.READY || status == OrderStatus.COLLECTED) {
            return 100;
        }
        if (status != OrderStatus.PREPARING || prepStartedAtMillis == 0 || getPrepSeconds() == 0) {
            return 0;
        }
        long elapsed = System.currentTimeMillis() - prepStartedAtMillis;
        return (int) Math.min(100, elapsed * 100 / (getPrepSeconds() * 1000L));
    }

    /** Seconds between placing the order and it becoming ready (only for finished orders). */
    public long getWaitSeconds() {
        if (readyAtMillis == 0) {
            return 0;
        }
        return Math.max(0, (readyAtMillis - placedAtMillis) / 1000);
    }

    /** Number of identical base menu items in this order, keyed by menu item. */
    public java.util.Map<MenuItem, Integer> getItemCounts() {
        java.util.Map<MenuItem, Integer> counts = new java.util.LinkedHashMap<>();
        for (Orderable item : items) {
            counts.merge(item.getBaseItem(), 1, Integer::sum);
        }
        return counts;
    }

    public String getAssignedCook() {
        return assignedCook;
    }

    public void setAssignedCook(String assignedCook) {
        this.assignedCook = assignedCook;
    }

    public double getSubtotal() {
        double sum = 0.0;
        for (Orderable item : items) {
            sum += item.getPrice();
        }
        return sum;
    }

    public double getDiscount() {
        return ComboDeal.discountFor(items);
    }

    public double getTotal() {
        return Math.max(0.0, getSubtotal() - getDiscount());
    }

    /**
     * Preparation time is determined by the slowest item in the order (parallel prep).
     */
    public int getPrepSeconds() {
        int maxPrep = 0;
        for (Orderable item : items) {
            if (item.getPrepSeconds() > maxPrep) {
                maxPrep = item.getPrepSeconds();
            }
        }
        return maxPrep;
    }

    public String formatReceipt() {
        StringBuilder sb = new StringBuilder();
        sb.append("========================================\n");
        sb.append("          CANTEEN RUSH RECEIPT          \n");
        sb.append("========================================\n");
        sb.append("Order #: ").append(id).append('\n');
        sb.append("Name:    ").append(customerName).append('\n');
        sb.append("Time:    ").append(timestamp).append('\n');
        sb.append("----------------------------------------\n");
        for (Orderable item : items) {
            sb.append(String.format("%-28s AED %6.2f%n", item.getDescription(), item.getPrice()));
        }
        sb.append("----------------------------------------\n");
        double discount = getDiscount();
        if (discount > 0) {
            sb.append(String.format("%-28s AED %6.2f%n", "Subtotal", getSubtotal()));
            sb.append(String.format("%-28s AED %6.2f%n",
                    "Combo discount (x" + ComboDeal.countCombos(items) + ")", -discount));
        }
        sb.append(String.format("%-28s AED %6.2f%n", "TOTAL", getTotal()));
        sb.append("Payment: ").append(paymentMethod.getLabel()).append('\n');
        sb.append("========================================\n");
        return sb.toString();
    }

    public String formatHistoryLine() {
        return String.format("#%d %-10s AED %6.2f  %s  (%s)",
                id, customerName, getTotal(), timestamp,
                assignedCook != null ? assignedCook : "Kitchen");
    }

    public String toCsvRow() {
        StringBuilder itemSummary = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) itemSummary.append(" | ");
            itemSummary.append(items.get(i).getDescription().replace(",", ";"));
        }
        String safeName = customerName.replace(",", " ");
        String cook = assignedCook != null ? assignedCook : "Kitchen";
        return String.format("%d,%s,%.2f,%s,%s,%s",
                id, safeName, getTotal(), timestamp, cook, itemSummary);
    }
}
