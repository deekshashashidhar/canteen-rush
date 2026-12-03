package canteen.model;

/**
 * Concrete MenuItem representing hot main food items.
 */
public class FoodItem extends MenuItem {
    private final boolean vegetarian;

    public FoodItem(String id, String name, double basePrice, int prepSeconds, int initialStock, boolean vegetarian) {
        super(id, name, basePrice, prepSeconds, initialStock);
        this.vegetarian = vegetarian;
    }

    public boolean isVegetarian() {
        return vegetarian;
    }

    @Override
    public boolean allowsExtraCheese() {
        return true;
    }

    @Override
    public boolean isVegetarianFriendly() {
        return vegetarian;
    }

    @Override
    public String getCategory() {
        return "Food";
    }

    @Override
    public String getPrepNote() {
        return vegetarian ? "Veg grill station" : "Main grill station";
    }
}
