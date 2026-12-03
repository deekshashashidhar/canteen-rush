package canteen.model;

import java.util.List;

/**
 * Pricing rule: every Food item paired with a Beverage in the same order earns a fixed discount.
 * Example: 2 burgers + 1 iced tea = 1 combo = AED 3.00 off.
 */
public final class ComboDeal {
    public static final double DISCOUNT_PER_COMBO = 3.00;
    public static final String DESCRIPTION = "Combo deal: any Food + any Beverage = AED 3.00 off";

    private ComboDeal() {
    }

    public static int countCombos(List<? extends Orderable> lines) {
        int food = 0;
        int drinks = 0;
        for (Orderable line : lines) {
            MenuItem base = line.getBaseItem();
            if (base instanceof FoodItem) {
                food++;
            } else if (base instanceof BeverageItem) {
                drinks++;
            }
        }
        return Math.min(food, drinks);
    }

    public static double discountFor(List<? extends Orderable> lines) {
        return countCombos(lines) * DISCOUNT_PER_COMBO;
    }
}
