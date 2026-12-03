package canteen.model;

import canteen.exception.OutOfStockException;

/**
 * Abstract base class representing a menu item sold at the campus canteen.
 * Implements Preparable and Comparable for polymorphic kitchen handling and sorted display.
 */
public abstract class MenuItem implements Preparable, Comparable<MenuItem> {
    /** Items at or below this stock level are flagged as "low stock" on the menu. */
    public static final int LOW_STOCK_THRESHOLD = 5;

    private final String id;
    private final String name;
    private final double basePrice;
    private final int prepSeconds;
    private final int defaultStock;
    private int stock;

    protected MenuItem(String id, String name, double basePrice, int prepSeconds, int initialStock) {
        this.id = id;
        this.name = name;
        this.basePrice = basePrice;
        this.prepSeconds = prepSeconds;
        this.defaultStock = initialStock;
        this.stock = initialStock;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    @Override
    public double getBasePrice() {
        return basePrice;
    }

    @Override
    public int getPrepSeconds() {
        return prepSeconds;
    }

    /** Prep time rounded up to whole minutes, for display. */
    public int getPrepMinutes() {
        return (prepSeconds + 59) / 60;
    }

    public int getDefaultStock() {
        return defaultStock;
    }

    public synchronized int getStock() {
        return stock;
    }

    public synchronized void setStock(int stock) {
        this.stock = Math.max(0, stock);
    }

    /**
     * Reserves a requested quantity while preserving the class invariant (stock >= 0).
     */
    public synchronized void reserve(int quantity) throws OutOfStockException {
        if (quantity <= 0) {
            return;
        }
        if (stock < quantity) {
            throw new OutOfStockException(name, stock);
        }
        stock -= quantity;
    }

    /**
     * Returns previously reserved stock (e.g. when a queued order is cancelled).
     */
    public synchronized void release(int quantity) {
        if (quantity > 0) {
            stock += quantity;
        }
    }

    public synchronized boolean isLowStock() {
        return stock > 0 && stock <= LOW_STOCK_THRESHOLD;
    }

    /** Whether the Extra Cheese add-on makes sense for this item. Subclasses opt in. */
    public boolean allowsExtraCheese() {
        return false;
    }

    /** Whether the Large Size add-on makes sense for this item. Subclasses opt in. */
    public boolean allowsLargeSize() {
        return false;
    }

    /** Non-vegetarian items return false so the menu can label and filter them. */
    public boolean isVegetarianFriendly() {
        return true;
    }

    public synchronized void restockDefault() {
        this.stock = this.defaultStock;
    }

    @Override
    public int compareTo(MenuItem other) {
        int catCmp = this.getCategory().compareToIgnoreCase(other.getCategory());
        if (catCmp != 0) {
            return catCmp;
        }
        return this.name.compareToIgnoreCase(other.name);
    }

    @Override
    public String toString() {
        return name + " (" + getCategory() + ") - AED " + String.format("%.2f", basePrice);
    }
}
