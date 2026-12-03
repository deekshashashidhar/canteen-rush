package canteen.model;

/**
 * Concrete MenuItem representing drinks and beverages.
 */
public class BeverageItem extends MenuItem {
    private final boolean iced;

    public BeverageItem(String id, String name, double basePrice, int prepSeconds, int initialStock, boolean iced) {
        super(id, name, basePrice, prepSeconds, initialStock);
        this.iced = iced;
    }

    public boolean isIced() {
        return iced;
    }

    @Override
    public boolean allowsLargeSize() {
        return true;
    }

    @Override
    public String getCategory() {
        return "Beverage";
    }

    @Override
    public String getPrepNote() {
        return iced ? "Served chilled over ice" : "Brewed hot";
    }
}
