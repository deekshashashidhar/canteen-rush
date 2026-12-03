package canteen;

import canteen.exception.InvalidOrderException;
import canteen.exception.OutOfStockException;
import canteen.model.BaseOrderLine;
import canteen.model.BeverageItem;
import canteen.model.ComboDeal;
import canteen.model.DessertItem;
import canteen.model.ExtraCheeseDecorator;
import canteen.model.FoodItem;
import canteen.model.LargeSizeDecorator;
import canteen.model.MenuItem;
import canteen.model.Order;
import canteen.model.OrderStatus;
import canteen.model.Orderable;
import canteen.model.PaymentMethod;
import canteen.service.FileStorageManager;
import canteen.service.KitchenManager;
import canteen.web.CanteenWebServer;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automated tests for Canteen Rush, written in plain Java so the project keeps zero external JARs.
 *
 * Compile and run (from the project folder):
 *   javac -d out $(find src test -name "*.java")
 *   java -cp out canteen.CanteenRushTests
 *
 * Exits with status 1 if any test fails.
 */
public final class CanteenRushTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<KitchenManager> kitchens = new ArrayList<>();
    private static final List<HttpServer> servers = new ArrayList<>();

    private CanteenRushTests() {
    }

    // ---------- Tiny test framework ----------

    private interface Check {
        void run() throws Exception;
    }

    private static void test(String name, Check check) {
        long start = System.currentTimeMillis();
        try {
            check.run();
            passed++;
            System.out.printf("  PASS  %s (%d ms)%n", name, System.currentTimeMillis() - start);
        } catch (Throwable t) {
            failures.add(name + ": " + t);
            System.out.printf("  FAIL  %s%n        %s%n", name, t);
        }
    }

    private static void ok(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void eq(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + " (expected " + expected + ", got " + actual + ")");
        }
    }

    private static void near(double expected, double actual, double tolerance, String message) {
        if (Math.abs(expected - actual) > tolerance) {
            throw new AssertionError(message + " (expected about " + expected + ", got " + actual + ")");
        }
    }

    private static <T extends Throwable> T expectThrows(Class<T> type, Check check) throws Exception {
        try {
            check.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
            throw new AssertionError("expected " + type.getSimpleName() + " but got " + t, t);
        }
        throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
    }

    private static void waitFor(BooleanSupplier condition, long timeoutMs, String message) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("timed out after " + timeoutMs + " ms: " + message);
    }

    // ---------- Fixtures ----------

    private static File tempDir() throws Exception {
        File dir = Files.createTempDirectory("canteen-test").toFile();
        dir.deleteOnExit();
        return dir;
    }

    private static KitchenManager kitchen(File dir, MenuItem... items) {
        KitchenManager k = new KitchenManager(new FileStorageManager(dir.getPath()), Arrays.asList(items));
        kitchens.add(k);
        return k;
    }

    private static KitchenManager kitchen(MenuItem... items) throws Exception {
        return kitchen(tempDir(), items);
    }

    private static Order place(KitchenManager k, String name, String... itemIds) throws Exception {
        List<Orderable> lines = new ArrayList<>();
        for (String id : itemIds) {
            lines.add(k.buildOrderLine(k.findMenuItem(id), false, false));
        }
        return k.placeOrder(name, lines).getOrder();
    }

    private static FoodItem slowFood(String id, int stock) {
        return new FoodItem(id, "Slow Roast " + id, 20.00, 480, stock, false);
    }

    // ---------- Model tests ----------

    private static void modelTests() {
        System.out.println("Model");

        test("add-on decorators add their surcharge and description", () -> {
            FoodItem burger = new FoodItem("F", "Veg Burger", 15.00, 420, 5, true);
            BeverageItem tea = new BeverageItem("B", "Iced Tea", 8.00, 120, 5, true);
            Orderable cheesy = new ExtraCheeseDecorator(new BaseOrderLine(burger));
            Orderable large = new LargeSizeDecorator(new BaseOrderLine(tea));
            near(18.00, cheesy.getPrice(), 0.001, "burger + cheese");
            near(12.00, large.getPrice(), 0.001, "large tea");
            eq("Veg Burger, extra cheese", cheesy.getDescription(), "cheese description");
            eq("Iced Tea, large", large.getDescription(), "large description");
            eq(burger, cheesy.getBaseItem(), "decorator keeps its base item");
        });

        test("combo deal pairs food with drinks, desserts don't count", () -> {
            FoodItem f = new FoodItem("F", "Wrap", 16, 360, 9, true);
            BeverageItem b = new BeverageItem("B", "Tea", 8, 120, 9, true);
            DessertItem d = new DessertItem("D", "Brownie", 10, 180, 9, true);
            List<Orderable> oneCombo = List.of(new BaseOrderLine(f), new BaseOrderLine(b), new BaseOrderLine(b), new BaseOrderLine(d));
            List<Orderable> twoCombos = List.of(new BaseOrderLine(f), new BaseOrderLine(f), new BaseOrderLine(b), new BaseOrderLine(b));
            List<Orderable> none = List.of(new BaseOrderLine(d), new BaseOrderLine(b));
            eq(1, ComboDeal.countCombos(oneCombo), "one food + two drinks");
            eq(2, ComboDeal.countCombos(twoCombos), "two pairs");
            eq(0, ComboDeal.countCombos(none), "dessert + drink is not a combo");
            near(6.00, ComboDeal.discountFor(twoCombos), 0.001, "two combos discount");
        });

        test("order total, receipt and payment line", () -> {
            FoodItem f = new FoodItem("F", "Wrap", 16, 360, 9, true);
            BeverageItem b = new BeverageItem("B", "Tea", 8, 120, 9, true);
            Order o = new Order(5000, "Ana Maria", List.of(new BaseOrderLine(f), new BaseOrderLine(b)), PaymentMethod.CARD);
            near(24.00, o.getSubtotal(), 0.001, "subtotal");
            near(21.00, o.getTotal(), 0.001, "total after combo");
            eq(360, o.getPrepSeconds(), "order takes as long as its slowest dish");
            eq("Ana", o.getDisplayName(), "public boards show the first name only");
            String receipt = o.formatReceipt();
            ok(receipt.contains("Combo discount (x1)"), "receipt shows the combo discount");
            ok(receipt.contains("Payment: Card"), "receipt shows the payment method");
        });

        test("orders keep their own copy of the cart", () -> {
            FoodItem f = new FoodItem("F", "Wrap", 16, 360, 9, true);
            List<Orderable> cart = new ArrayList<>(List.of(new BaseOrderLine(f)));
            Order o = new Order(1, "Ana", cart);
            cart.clear();
            eq(1, o.getItems().size(), "clearing the cart must not change a placed order");
            expectThrows(UnsupportedOperationException.class, () -> o.getItems().clear());
        });

        test("stock can't go below zero and released stock comes back", () -> {
            FoodItem f = new FoodItem("F", "Wrap", 16, 360, 3, true);
            f.reserve(2);
            eq(1, f.getStock(), "after reserving 2 of 3");
            ok(f.isLowStock(), "1 left counts as low stock");
            expectThrows(OutOfStockException.class, () -> f.reserve(2));
            eq(1, f.getStock(), "failed reserve leaves stock untouched");
            f.release(2);
            eq(3, f.getStock(), "released stock returns");
            f.setStock(-4);
            eq(0, f.getStock(), "setStock clamps at zero");
        });

        test("prep time is shown in whole minutes, rounded up", () -> {
            eq(8, new FoodItem("F", "A", 1, 480, 1, true).getPrepMinutes(), "480 s");
            eq(3, new FoodItem("F", "A", 1, 121, 1, true).getPrepMinutes(), "121 s rounds up");
            eq(0, KitchenManager.toMinutes(0), "0 s");
            eq(1, KitchenManager.toMinutes(1), "1 s");
            eq(1, KitchenManager.toMinutes(60), "60 s");
            eq(2, KitchenManager.toMinutes(61), "61 s");
        });

        test("payment method parsing falls back to cash", () -> {
            eq(PaymentMethod.CARD, PaymentMethod.fromString(" card "), "case-insensitive");
            eq(PaymentMethod.WALLET, PaymentMethod.fromString("WALLET"), "wallet");
            eq(PaymentMethod.CASH, PaymentMethod.fromString("bitcoin"), "unknown value");
            eq(PaymentMethod.CASH, PaymentMethod.fromString(null), "missing value");
        });

        test("customer names are cleaned up and checked", () -> {
            eq("Ana Maria", KitchenManager.validateCustomerName("  Ana    Maria "), "spaces collapsed");
            eq("O'Brien-Smith Jr.", KitchenManager.validateCustomerName("O'Brien-Smith Jr."), "punctuation allowed");
            eq("Zoë", KitchenManager.validateCustomerName("Zoë"), "accented letters allowed");
            expectThrows(InvalidOrderException.class, () -> KitchenManager.validateCustomerName("A"));
            expectThrows(InvalidOrderException.class, () -> KitchenManager.validateCustomerName("   "));
            expectThrows(InvalidOrderException.class, () -> KitchenManager.validateCustomerName("x".repeat(31)));
            expectThrows(InvalidOrderException.class, () -> KitchenManager.validateCustomerName("<script>"));
            expectThrows(InvalidOrderException.class, () -> KitchenManager.validateCustomerName("Robert1"));
        });
    }

    // ---------- Kitchen tests ----------

    private static void kitchenTests() {
        System.out.println("Kitchen");

        test("default menu uses realistic prep times in minutes", () -> {
            KitchenManager k = new KitchenManager(new FileStorageManager(tempDir().getPath()));
            kitchens.add(k);
            eq(8, k.findMenuItem("F1").getPrepMinutes(), "Chicken Burger");
            eq(2, k.findMenuItem("B1").getPrepMinutes(), "Iced Tea");
            for (MenuItem m : k.getMenu()) {
                ok(m.getPrepSeconds() >= 60, m.getName() + " takes at least a minute");
            }
        });

        test("add-ons that don't fit the item are rejected", () -> {
            KitchenManager k = kitchen(slowFood("F", 5), new BeverageItem("B", "Tea", 8, 120, 5, true));
            expectThrows(InvalidOrderException.class, () -> k.buildOrderLine(k.findMenuItem("B"), true, false));
            expectThrows(InvalidOrderException.class, () -> k.buildOrderLine(k.findMenuItem("F"), false, true));
            expectThrows(InvalidOrderException.class, () -> k.buildOrderLine(null, false, false));
            near(23.00, k.buildOrderLine(k.findMenuItem("F"), true, false).getPrice(), 0.001, "cheese on food is fine");
        });

        test("empty cart and bad names are refused before stock is touched", () -> {
            KitchenManager k = kitchen(slowFood("F", 5));
            expectThrows(InvalidOrderException.class, () -> k.placeOrder("Ana", List.of()));
            expectThrows(InvalidOrderException.class, () -> place(k, "1", "F"));
            eq(5, k.findMenuItem("F").getStock(), "stock unchanged");
        });

        test("an order that can't be filled leaves all stock untouched", () -> {
            KitchenManager k = kitchen(slowFood("F", 5), new BeverageItem("B", "Tea", 8, 120, 1, true));
            expectThrows(OutOfStockException.class, () -> place(k, "Ana", "F", "B", "B"));
            eq(5, k.findMenuItem("F").getStock(), "food stock unchanged");
            eq(1, k.findMenuItem("B").getStock(), "drink stock unchanged");
        });

        test("cooked orders wait for staff: never READY on their own", () -> {
            KitchenManager k = kitchen(new DessertItem("Q", "Quick Cake", 5, 1, 20, false));
            Order o = place(k, "Ana", "Q");
            waitFor(o::isAwaitingStaff, 4000, "cook timer should run out");
            Thread.sleep(1200);
            eq(OrderStatus.PREPARING, o.getStatus(), "still not ready without staff");
            eq(0, o.getRemainingPrepSeconds(), "no cooking time left");
            eq(0, k.estimateSecondsUntilReady(o), "estimate is 'any moment now'");
            eq(0, k.getHistoryLines().size(), "not counted as completed yet");
        });

        test("a cook moves on once the cooking time is up", () -> {
            KitchenManager k = kitchen(new DessertItem("Q", "Quick Cake", 5, 1, 20, false));
            List<Order> first = new ArrayList<>();
            for (String n : List.of("Ana", "Ben", "Cy")) {
                first.add(place(k, n, "Q"));
            }
            waitFor(() -> first.stream().allMatch(Order::isAwaitingStaff), 4000, "first three cooked");
            Order fourth = place(k, "Dee", "Q");
            waitFor(() -> fourth.getStatus() == OrderStatus.PREPARING, 2000, "fourth order picked up by a free cook");
        });

        test("staff 'Ready' makes it collectable and records the sale", () -> {
            File dir = tempDir();
            KitchenManager k = kitchen(dir, new DessertItem("Q", "Quick Cake", 5, 1, 20, false));
            Order o = place(k, "Ana", "Q");
            waitFor(() -> o.getStatus() == OrderStatus.PREPARING, 2000, "cook picks it up");
            k.markReady(o.getId());
            eq(OrderStatus.READY, o.getStatus(), "ready after staff confirms");
            ok(o.getReadyAtMillis() > 0, "ready time recorded");
            near(5.00, k.getTotalSales(), 0.001, "sale recorded");
            eq(1, k.getHistoryLines().size(), "history line added");
            String csv = Files.readString(k.getStorage().getHistoryFile().toPath());
            ok(csv.contains(o.getId() + ",Ana,5.00"), "history CSV has the order: " + csv);
            expectThrows(InvalidOrderException.class, () -> k.markReady(o.getId()));
            near(5.00, k.getTotalSales(), 0.001, "double click doesn't count twice");
        });

        test("staff can mark ready early, freeing the cook straight away", () -> {
            KitchenManager k = kitchen(slowFood("F", 20));
            List<Order> cooking = new ArrayList<>();
            for (String n : List.of("Ana", "Ben", "Cy")) {
                cooking.add(place(k, n, "F"));
            }
            waitFor(() -> cooking.stream().allMatch(o -> o.getStatus() == OrderStatus.PREPARING), 2000, "three cooks busy");
            Order queued = place(k, "Dee", "F");
            Thread.sleep(200);
            eq(OrderStatus.PLACED, queued.getStatus(), "fourth order waits");
            k.markReady(cooking.get(0).getId());
            waitFor(() -> queued.getStatus() == OrderStatus.PREPARING, 2000, "freed cook takes the next order");
            ok(cooking.get(0).getWaitSeconds() < 5, "wait time measured to the staff click");
        });

        test("can't mark ready an order that isn't being cooked", () -> {
            KitchenManager k = kitchen(slowFood("F", 20));
            for (String n : List.of("Ana", "Ben", "Cy")) {
                place(k, n, "F");
            }
            waitFor(() -> k.getQueueLength() == 0, 2000, "cooks busy");
            Order queued = place(k, "Dee", "F");
            InvalidOrderException e = expectThrows(InvalidOrderException.class, () -> k.markReady(queued.getId()));
            ok(e.getMessage().contains("waiting for a cook"), e.getMessage());
            expectThrows(InvalidOrderException.class, () -> k.markReady(999999));
            expectThrows(InvalidOrderException.class, () -> k.markCollected(queued.getId()));
        });

        test("collected only after ready", () -> {
            KitchenManager k = kitchen(new DessertItem("Q", "Quick Cake", 5, 1, 20, false));
            Order o = place(k, "Ana", "Q");
            waitFor(() -> o.getStatus() == OrderStatus.PREPARING, 2000, "cooking");
            expectThrows(InvalidOrderException.class, () -> k.markCollected(o.getId()));
            k.markReady(o.getId());
            k.markCollected(o.getId());
            eq(OrderStatus.COLLECTED, o.getStatus(), "collected");
        });

        test("cancelling a queued order returns its stock; cooking orders can't be cancelled", () -> {
            KitchenManager k = kitchen(slowFood("F", 10));
            List<Order> cooking = new ArrayList<>();
            for (String n : List.of("Ana", "Ben", "Cy")) {
                cooking.add(place(k, n, "F"));
            }
            waitFor(() -> k.getQueueLength() == 0, 2000, "cooks busy");
            Order queued = place(k, "Dee", "F", "F");
            eq(5, k.findMenuItem("F").getStock(), "stock reserved");
            k.cancelOrder(queued.getId());
            eq(OrderStatus.CANCELLED, queued.getStatus(), "cancelled");
            eq(7, k.findMenuItem("F").getStock(), "stock returned");
            expectThrows(InvalidOrderException.class, () -> k.cancelOrder(cooking.get(0).getId()));
            expectThrows(InvalidOrderException.class, () -> k.cancelOrder(queued.getId()));
        });

        test("wait estimate follows the queue and each dish's prep time", () -> {
            KitchenManager k = kitchen(slowFood("F", 20), new BeverageItem("B", "Tea", 8, 120, 20, true));
            List<Order> cooking = new ArrayList<>();
            for (String n : List.of("Ana", "Ben", "Cy")) {
                cooking.add(place(k, n, "F"));
            }
            waitFor(() -> k.getQueueLength() == 0 && cooking.stream().allMatch(o -> o.getStatus() == OrderStatus.PREPARING),
                    2000, "three cooks on 8-minute orders");
            Order a = place(k, "Dee", "B");
            Order b = place(k, "Eve", "B");
            Order c = place(k, "Fay", "B");
            Order d = place(k, "Gus", "B");
            // Cooks free at ~480 s; a, b, c start then (+120 s); d waits for the first of those to finish.
            near(600, k.estimateSecondsUntilReady(a), 3, "first in queue");
            near(600, k.estimateSecondsUntilReady(c), 3, "third in queue");
            near(720, k.estimateSecondsUntilReady(d), 3, "fourth in queue waits a second round");
            eq(0, k.getOrdersAhead(a), "nobody ahead of a");
            eq(3, k.getOrdersAhead(d), "three ahead of d");
            // After a-d two cooks are free at 600 s, so a new 2-minute tea is done at 720 s.
            near(720, k.estimateSecondsForNewOrder(120), 3, "a new tea order goes to the next free cook");
            near(10, KitchenManager.toMinutes(k.estimateSecondsUntilReady(a)), 1, "shown as about 10 min");
            ok(k.estimateSecondsUntilReady(a) <= k.estimateSecondsUntilReady(b), "earlier orders never wait longer");

            // Staff finishes one burger early: that cook takes a straight away, the rest move up.
            k.markReady(cooking.get(0).getId());
            waitFor(() -> a.getStatus() == OrderStatus.PREPARING, 2000, "a starts cooking");
            near(120, k.estimateSecondsUntilReady(a), 3, "a is being made");
            near(240, k.estimateSecondsUntilReady(b), 3, "b goes to the same cook next");
            near(480, k.estimateSecondsUntilReady(d), 3, "d waits for one of the burgers");
        });

        test("concurrent customers can never oversell stock", () -> {
            KitchenManager k = kitchen(slowFood("F", 10));
            int customers = 30;
            ExecutorService pool = Executors.newFixedThreadPool(customers);
            CountDownLatch go = new CountDownLatch(1);
            AtomicInteger placedOk = new AtomicInteger();
            AtomicInteger soldOut = new AtomicInteger();
            for (int i = 0; i < customers; i++) {
                pool.submit(() -> {
                    try {
                        go.await();
                        place(k, "Ana", "F");
                        placedOk.incrementAndGet();
                    } catch (OutOfStockException e) {
                        soldOut.incrementAndGet();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    return null;
                });
            }
            go.countDown();
            pool.shutdown();
            ok(pool.awaitTermination(10, TimeUnit.SECONDS), "all customers finished");
            eq(10, placedOk.get(), "exactly the stock was sold");
            eq(20, soldOut.get(), "everyone else was told it's sold out");
            eq(0, k.findMenuItem("F").getStock(), "stock ends at zero");
        });

        test("rush hour only adds add-ons that fit", () -> {
            KitchenManager k = new KitchenManager(new FileStorageManager(tempDir().getPath()));
            kitchens.add(k);
            int made = k.simulateRushHour();
            eq(10, made, "ten rush-hour orders");
            for (Order o : k.getSessionOrders()) {
                for (Orderable line : o.getItems()) {
                    MenuItem base = line.getBaseItem();
                    if (!base.allowsExtraCheese()) {
                        ok(!line.getDescription().contains("cheese"), "no cheese on " + base.getName());
                    }
                    if (!base.allowsLargeSize()) {
                        ok(!line.getDescription().contains("large"), "no large " + base.getName());
                    }
                }
            }
        });

        test("history, sales, order numbers and stock survive a restart", () -> {
            File dir = tempDir();
            KitchenManager first = kitchen(dir, new DessertItem("Q", "Quick Cake", 5, 1, 20, false));
            Order o = place(first, "Ana", "Q");
            waitFor(() -> o.getStatus() == OrderStatus.PREPARING, 2000, "cooking");
            first.markReady(o.getId());
            first.shutdown();

            KitchenManager second = kitchen(dir, new DessertItem("Q", "Quick Cake", 5, 1, 20, false));
            eq(19, second.findMenuItem("Q").getStock(), "stock reloaded");
            near(5.00, second.getTotalSales(), 0.001, "sales reloaded");
            eq(1, second.getHistoryLines().size(), "history reloaded");
            Order next = place(second, "Ben", "Q");
            eq(o.getId() + 1, next.getId(), "order numbers continue");
        });
    }

    // ---------- Web tests ----------

    private static final class Browser {
        final HttpClient client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        final String base;

        Browser(HttpServer server) {
            this.base = "http://localhost:" + server.getAddress().getPort();
        }

        HttpResponse<String> get(String path) throws Exception {
            return client.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        String page(String path) throws Exception {
            HttpResponse<String> r = get(path);
            eq(200, r.statusCode(), "GET " + path);
            return r.body();
        }

        HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
            StringBuilder body = new StringBuilder();
            for (Map.Entry<String, String> e : form.entrySet()) {
                if (body.length() > 0) {
                    body.append('&');
                }
                body.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
            }
            return client.send(HttpRequest.newBuilder(URI.create(base + path))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    private static Map<String, String> form(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    private static int lastOrderId(String myOrdersHtml) {
        Matcher m = Pattern.compile("<b>#(\\d+)</b>").matcher(myOrdersHtml);
        ok(m.find(), "an order is listed: " + myOrdersHtml);
        return Integer.parseInt(m.group(1));
    }

    private static void webTests() throws Exception {
        System.out.println("Web app");
        KitchenManager k = kitchen(
                new FoodItem("F1", "Test Wrap", 16.00, 2, 50, true),
                new BeverageItem("B1", "Test Tea", 8.00, 1, 50, true),
                slowFood("S1", 50));
        HttpServer server = CanteenWebServer.startServer(0, k, "2468");
        servers.add(server);

        Browser customer = new Browser(server);
        Browser staff = new Browser(server);
        Browser stranger = new Browser(server);
        int[] orderId = new int[1];

        test("health check and unknown pages", () -> {
            eq("OK", customer.page("/health"), "health body");
            eq(404, customer.get("/nope").statusCode(), "unknown page");
            eq(404, customer.post("/nope", form()).statusCode(), "unknown action");
        });

        test("menu shows prep time in minutes and the queue size", () -> {
            String home = customer.page("/");
            ok(home.contains("takes about 8 min"), "slow dish shows 8 min");
            ok(home.contains("Kitchen right now: <b>0 orders</b> in the queue"), "queue size shown");
        });

        test("cart shows combo discount and an estimate before ordering", () -> {
            HttpResponse<String> r = customer.post("/cart/add",
                    form("qty_F1", "1", "cheese_F1", "on", "qty_B1", "1", "large_B1", "on"));
            eq(303, r.statusCode(), "add redirects");
            String home = customer.page("/");
            ok(home.contains("Combo discount"), "combo applied");
            ok(home.contains("AED 28.00"), "16 + 3 cheese + 8 + 4 large - 3 combo = 28");
            ok(home.contains("If you order now: ready in <b>about 1 min</b>"), "estimate before ordering");
        });

        test("placing an order shows the receipt with payment", () -> {
            eq(303, customer.post("/order/place", form("customerName", "Ana Maria", "payment", "CARD")).statusCode(), "placed");
            String home = customer.page("/");
            ok(home.contains("Payment: Card"), "receipt shows payment");
            ok(home.contains("Your cart is empty"), "cart cleared");
            orderId[0] = lastOrderId(customer.page("/my-orders"));
        });

        test("customer does NOT see 'Collect' when cooking time runs out", () -> {
            Order o = k.findOrder(orderId[0]);
            waitFor(o::isAwaitingStaff, 5000, "cook timer runs out");
            String mine = customer.page("/my-orders");
            ok(mine.contains("Almost ready"), "shows almost ready");
            ok(!mine.contains("Collect your order"), "no collect message before staff confirms");
            ok(customer.page("/board").contains("Ready for pickup (0)"), "public board has nothing ready");
        });

        test("customers can't press the staff Ready button", () -> {
            customer.post("/order/ready", form("orderId", String.valueOf(orderId[0])));
            eq(OrderStatus.PREPARING, k.findOrder(orderId[0]).getStatus(), "still waiting for staff");
            eq(403, customer.get("/staff/board").statusCode(), "staff board is staff only");
        });

        test("staff sign-in: wrong PIN refused, right PIN accepted", () -> {
            ok(staff.page("/staff").contains("Staff sign-in"), "login form");
            staff.post("/staff/login", form("pin", "0000"));
            ok(staff.page("/staff").contains("Wrong staff PIN"), "wrong PIN message");
            staff.post("/staff/login", form("pin", "2468"));
            ok(staff.page("/staff").contains("Kitchen board"), "staff page after PIN");
        });

        test("staff board shows the Ready button and the 'time is up' flag", () -> {
            String board = staff.page("/staff/board");
            ok(board.contains("action='/order/ready'"), "ready button present");
            ok(board.contains("Cooking time is up"), "cooked order flagged");
        });

        test("staff presses Ready: customer sees 'Collect your order!'", () -> {
            HttpResponse<String> r = staff.post("/order/ready", form("orderId", String.valueOf(orderId[0]), "back", "/staff/board"));
            eq(303, r.statusCode(), "redirect");
            eq("/staff/board", r.headers().firstValue("Location").orElse(""), "back to the board");
            eq(OrderStatus.READY, k.findOrder(orderId[0]).getStatus(), "order ready");
            ok(customer.page("/my-orders").contains("Collect your order!"), "customer told to collect");
            String board = customer.page("/board");
            ok(board.contains("Ready for pickup (1)") && board.contains("#" + orderId[0] + " Ana<"), "public board, first name only");
            ok(!board.contains("Maria"), "surname not shown publicly");
        });

        test("receipts: owner and signed-in staff only", () -> {
            HttpResponse<String> mine = customer.get("/receipt?id=" + orderId[0]);
            eq(200, mine.statusCode(), "owner");
            ok(mine.headers().firstValue("Content-Disposition").orElse("").contains("attachment"), "download");
            ok(mine.body().contains("CANTEEN RUSH RECEIPT"), "receipt text");
            eq(404, stranger.get("/receipt?id=" + orderId[0]).statusCode(), "stranger");
            eq(200, staff.get("/receipt?id=" + orderId[0]).statusCode(), "staff");
        });

        test("customer marks it collected", () -> {
            customer.post("/order/collect", form("orderId", String.valueOf(orderId[0]), "back", "/my-orders"));
            eq(OrderStatus.COLLECTED, k.findOrder(orderId[0]).getStatus(), "collected");
            ok(customer.page("/my-orders").contains("Collected"), "shown as collected");
        });

        test("queued order shows orders ahead and minutes, and can be cancelled", () -> {
            for (String n : List.of("Ben", "Cy", "Dee")) {
                place(k, n, "S1");
            }
            waitFor(() -> k.getQueueLength() == 0, 2000, "three cooks on slow dishes");
            place(k, "Eve", "S1"); // one order ahead of the customer
            customer.post("/cart/add", form("qty_F1", "2"));
            customer.post("/order/place", form("customerName", "Ana", "payment", "CASH"));
            String mine = customer.page("/my-orders");
            int id = lastOrderId(mine);
            ok(mine.contains("In queue"), "in queue");
            ok(mine.contains("1 order ahead of you"), "one order ahead: " + mine);
            Matcher m = Pattern.compile("ready in about (\\d+) min").matcher(mine);
            ok(m.find(), "minutes shown");
            int shown = Integer.parseInt(m.group(1));
            int expected = KitchenManager.toMinutes(k.estimateSecondsUntilReady(k.findOrder(id)));
            near(expected, shown, 1, "page matches the kitchen's estimate");
            ok(shown >= 8, "waits for a slow dish to finish first");
            eq(47, k.findMenuItem("F1").getStock(), "two wraps reserved");
            customer.post("/order/cancel", form("orderId", String.valueOf(id), "back", "/my-orders"));
            eq(OrderStatus.CANCELLED, k.findOrder(id).getStatus(), "cancelled");
            eq(49, k.findMenuItem("F1").getStock(), "stock returned");
        });

        test("another customer can't cancel or collect your order", () -> {
            Order o = place(k, "Fay", "S1");
            stranger.post("/order/cancel", form("orderId", String.valueOf(o.getId())));
            ok(o.getStatus() != OrderStatus.CANCELLED, "not cancelled by a stranger");
        });

        test("redirects only go to this site's own pages", () -> {
            HttpResponse<String> r = customer.post("/order/collect", form("orderId", "1", "back", "https://evil.example"));
            eq("/", r.headers().firstValue("Location").orElse(""), "external redirect blocked");
        });

        test("bad names are refused and never echoed as HTML", () -> {
            customer.post("/cart/add", form("qty_B1", "1"));
            customer.post("/order/place", form("customerName", "<img src=x onerror=alert(1)>", "payment", "CASH"));
            String home = customer.page("/");
            ok(home.contains("can only contain letters"), "validation message");
            ok(!home.contains("<img src=x"), "no raw HTML from the user");
        });

        test("staff sign-out locks the staff page again", () -> {
            staff.post("/staff/logout", form());
            ok(staff.page("/staff").contains("Staff sign-in"), "signed out");
            eq(403, staff.get("/staff/board").statusCode(), "board locked");
        });

        HttpServer demo = CanteenWebServer.startServer(0, kitchen(slowFood("S1", 5)), null);
        servers.add(demo);
        test("without STAFF_PIN the staff page runs in open demo mode", () -> {
            ok(new Browser(demo).page("/staff").contains("Demo mode"), "demo banner");
        });
    }

    public static void main(String[] args) throws Exception {
        long start = System.currentTimeMillis();
        try {
            modelTests();
            kitchenTests();
            webTests();
        } finally {
            for (HttpServer s : servers) {
                s.stop(0);
            }
            for (KitchenManager k : kitchens) {
                k.shutdown();
            }
        }
        System.out.printf("%n%d passed, %d failed (%.1f s)%n", passed, failures.size(),
                (System.currentTimeMillis() - start) / 1000.0);
        for (String f : failures) {
            System.out.println("  - " + f);
        }
        System.exit(failures.isEmpty() ? 0 : 1);
    }
}
