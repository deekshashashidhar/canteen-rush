package canteen.service;

import canteen.exception.InvalidOrderException;
import canteen.exception.OutOfStockException;
import canteen.model.BaseOrderLine;
import canteen.model.BeverageItem;
import canteen.model.DessertItem;
import canteen.model.ExtraCheeseDecorator;
import canteen.model.FoodItem;
import canteen.model.LargeSizeDecorator;
import canteen.model.MenuItem;
import canteen.model.Order;
import canteen.model.OrderStatus;
import canteen.model.Orderable;
import canteen.model.PaymentMethod;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Coordinates menu inventory, order validation, multithreaded kitchen cooks,
 * file persistence, and Observer notifications.
 */
public class KitchenManager {
    private static final int COOK_COUNT = 3;
    /** Ready orders nobody marks as collected are cleared from the pickup list after this long. */
    public static final int AUTO_COLLECT_SECONDS = 15 * 60;
    public static final int MAX_NAME_LENGTH = 30;
    private static final Pattern NAME_PATTERN = Pattern.compile("[\\p{L} .'-]+");

    private final List<MenuItem> menu = new ArrayList<>();
    private final Object inventoryLock = new Object();
    private final List<Order> sessionOrders = new CopyOnWriteArrayList<>();
    private final List<String> historyLines = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Order> placedQueue = new LinkedBlockingQueue<>();
    private final List<OrderListener> listeners = new CopyOnWriteArrayList<>();
    private final List<Thread> cookThreads = new ArrayList<>();
    private final AtomicInteger nextOrderId = new AtomicInteger(1001);
    private final FileStorageManager storage;
    private final Random random = new Random();
    private final ScheduledExecutorService housekeeper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Pickup housekeeper");
        t.setDaemon(true);
        return t;
    });
    private double totalSales = 0.0;

    public KitchenManager(FileStorageManager storage) {
        this(storage, null);
    }

    /**
     * Creates a kitchen with a custom menu (for example short prep times in automated tests).
     * Passing null uses the default canteen menu.
     */
    public KitchenManager(FileStorageManager storage, List<MenuItem> customMenu) {
        this.storage = storage;
        if (customMenu == null) {
            initDefaultMenu();
        } else {
            menu.addAll(customMenu);
            Collections.sort(menu);
        }
        loadPersistedState();
        startCooks();
        housekeeper.scheduleAtFixedRate(this::autoCollectStaleOrders, 5, 5, TimeUnit.SECONDS);
    }

    private void initDefaultMenu() {
        // Prep times are in seconds: realistic kitchen times used for the wait estimates.
        menu.add(new FoodItem("F1", "Chicken Burger", 18.00, 8 * 60, 20, false));
        menu.add(new FoodItem("F2", "Veg Burger", 15.00, 7 * 60, 20, true));
        menu.add(new FoodItem("F3", "Paneer Wrap", 16.00, 6 * 60, 18, true));
        menu.add(new BeverageItem("B1", "Iced Tea", 8.00, 2 * 60, 50, true));
        menu.add(new BeverageItem("B2", "Mango Smoothie", 12.00, 3 * 60, 25, true));
        menu.add(new DessertItem("D1", "Chocolate Brownie", 10.00, 3 * 60, 15, true));
        // Uses MenuItem.compareTo(MenuItem) via Comparable interface
        Collections.sort(menu);
    }

    private void loadPersistedState() {
        try {
            storage.loadInventory(menu);
            FileStorageManager.HistoryLoadResult loaded = storage.loadOrderHistory();
            historyLines.addAll(loaded.getFormattedLines());
            nextOrderId.set(loaded.getMaxOrderId() + 1);
            synchronized (inventoryLock) {
                totalSales = loaded.getTotalSales();
            }
        } catch (IOException ex) {
            System.err.println("Warning: could not load saved canteen data: " + ex.getMessage());
        }
    }

    private void startCooks() {
        for (int i = 1; i <= COOK_COUNT; i++) {
            String cookName = "Cook " + i;
            Thread worker = new Thread(new CookWorker(cookName), cookName);
            worker.setDaemon(true);
            cookThreads.add(worker);
            worker.start();
        }
    }

    public void addOrderListener(OrderListener listener) {
        listeners.add(listener);
    }

    private void notifyListeners() {
        for (OrderListener listener : listeners) {
            listener.onKitchenStateChanged();
        }
    }

    public List<MenuItem> getMenu() {
        return Collections.unmodifiableList(menu);
    }

    public List<Order> getSessionOrders() {
        return Collections.unmodifiableList(sessionOrders);
    }

    public List<String> getHistoryLines() {
        return Collections.unmodifiableList(historyLines);
    }

    public int getCookCount() {
        return COOK_COUNT;
    }

    public double getTotalSales() {
        synchronized (inventoryLock) {
            return totalSales;
        }
    }

    public FileStorageManager getStorage() {
        return storage;
    }

    public MenuItem findMenuItem(String id) {
        if (id == null) {
            return null;
        }
        for (MenuItem m : menu) {
            if (m.getId().equals(id)) {
                return m;
            }
        }
        return null;
    }

    public Order findOrder(int orderId) {
        for (Order o : sessionOrders) {
            if (o.getId() == orderId) {
                return o;
            }
        }
        return null;
    }

    /**
     * Trims and validates a customer name: 2-30 characters, letters, spaces, dots, apostrophes and hyphens.
     */
    public static String validateCustomerName(String customerName) throws InvalidOrderException {
        if (customerName == null || customerName.trim().isEmpty()) {
            throw new InvalidOrderException("Please enter a customer name.");
        }
        String cleaned = customerName.trim().replaceAll("\\s+", " ");
        if (cleaned.length() < 2) {
            throw new InvalidOrderException("Customer name must be at least 2 characters.");
        }
        if (cleaned.length() > MAX_NAME_LENGTH) {
            throw new InvalidOrderException("Customer name must be at most " + MAX_NAME_LENGTH + " characters.");
        }
        if (!NAME_PATTERN.matcher(cleaned).matches()) {
            throw new InvalidOrderException("Customer name can only contain letters, spaces, dots, apostrophes and hyphens.");
        }
        return cleaned;
    }

    /**
     * Builds a decorated Orderable line item using the Decorator Pattern.
     */
    public Orderable createOrderLine(MenuItem item, boolean extraCheese, boolean largeSize, int alreadyInCart)
            throws InvalidOrderException, OutOfStockException {
        if (item == null) {
            throw new InvalidOrderException("Please select a menu item first.");
        }
        synchronized (inventoryLock) {
            if (item.getStock() - alreadyInCart <= 0) {
                throw new OutOfStockException(item.getName(), item.getStock());
            }
        }
        return buildOrderLine(item, extraCheese, largeSize);
    }

    /**
     * Builds a decorated line without a stock check (stock is reserved atomically in placeOrder).
     * Rejects add-ons that do not apply to the item, e.g. extra cheese on a drink.
     */
    public Orderable buildOrderLine(MenuItem item, boolean extraCheese, boolean largeSize)
            throws InvalidOrderException {
        if (item == null) {
            throw new InvalidOrderException("Please select a menu item first.");
        }
        if (extraCheese && !item.allowsExtraCheese()) {
            throw new InvalidOrderException("Extra cheese is not available for " + item.getName() + ".");
        }
        if (largeSize && !item.allowsLargeSize()) {
            throw new InvalidOrderException("Large size is not available for " + item.getName() + ".");
        }
        Orderable line = new BaseOrderLine(item);
        if (extraCheese) {
            line = new ExtraCheeseDecorator(line);
        }
        if (largeSize) {
            line = new LargeSizeDecorator(line);
        }
        return line;
    }

    /**
     * Validates order preconditions, atomically reserves inventory, queues the order,
     * and exports a receipt text file.
     */
    public PlacedOrderResult placeOrder(String customerName, List<Orderable> items)
            throws InvalidOrderException, OutOfStockException {
        return placeOrder(customerName, items, PaymentMethod.CASH);
    }

    public PlacedOrderResult placeOrder(String customerName, List<Orderable> items, PaymentMethod payment)
            throws InvalidOrderException, OutOfStockException {
        if (items == null || items.isEmpty()) {
            throw new InvalidOrderException("Cart is empty. Add at least one item before placing an order.");
        }
        String trimmedName = validateCustomerName(customerName);
        synchronized (inventoryLock) {
            Map<MenuItem, Integer> needed = new HashMap<>();
            for (Orderable line : items) {
                MenuItem base = line.getBaseItem();
                needed.put(base, needed.getOrDefault(base, 0) + 1);
            }
            // Validate all items first so failure leaves stock untouched (atomic check)
            for (Map.Entry<MenuItem, Integer> entry : needed.entrySet()) {
                if (entry.getKey().getStock() < entry.getValue()) {
                    throw new OutOfStockException(entry.getKey().getName(), entry.getKey().getStock());
                }
            }
            for (Map.Entry<MenuItem, Integer> entry : needed.entrySet()) {
                entry.getKey().reserve(entry.getValue());
            }
            try {
                storage.saveInventory(menu);
            } catch (IOException ex) {
                System.err.println("Warning: could not persist inventory: " + ex.getMessage());
            }
        }

        Order order = new Order(nextOrderId.getAndIncrement(), trimmedName, items, payment);
        sessionOrders.add(order);
        placedQueue.add(order);

        File receiptFile = null;
        try {
            receiptFile = storage.exportReceipt(order);
        } catch (IOException ex) {
            System.err.println("Warning: could not export receipt: " + ex.getMessage());
        }

        notifyListeners();
        return new PlacedOrderResult(order, receiptFile);
    }

    /**
     * Generates a burst of up to 10 random customer orders to simulate campus rush hour.
     */
    public int simulateRushHour() throws OutOfStockException {
        String[] names = {"Aisha", "Omar", "Priya", "Liam", "Sara", "Yusuf", "Mei", "Noah", "Fatima", "Ravi"};
        int placedCount = 0;

        for (String name : names) {
            MenuItem pick;
            synchronized (inventoryLock) {
                List<MenuItem> available = new ArrayList<>();
                for (MenuItem m : menu) {
                    if (m.getStock() > 0) {
                        available.add(m);
                    }
                }
                if (available.isEmpty()) {
                    break;
                }
                pick = available.get(random.nextInt(available.size()));
            }
            Orderable line = new BaseOrderLine(pick);
            if (pick.allowsExtraCheese() && random.nextInt(10) < 3) {
                line = new ExtraCheeseDecorator(line);
            }
            if (pick.allowsLargeSize() && random.nextInt(10) < 3) {
                line = new LargeSizeDecorator(line);
            }
            try {
                placeOrder(name, Collections.singletonList(line));
                placedCount++;
            } catch (InvalidOrderException | OutOfStockException ignored) {
                // Continue with remaining names if an item sold out mid-burst
            }
        }

        if (placedCount == 0) {
            throw new OutOfStockException("All menu items", 0);
        }
        return placedCount;
    }

    /**
     * Restores all menu items to their default initial stock and persists to disk.
     */
    public void restockAll() {
        synchronized (inventoryLock) {
            for (MenuItem item : menu) {
                item.restockDefault();
            }
            try {
                storage.saveInventory(menu);
            } catch (IOException ex) {
                System.err.println("Warning: could not persist restocked inventory: " + ex.getMessage());
            }
        }
        notifyListeners();
    }

    /**
     * Cancels an order that is still waiting in the queue and returns its items to stock.
     * Orders a cook has already picked up can no longer be cancelled.
     */
    public void cancelOrder(int orderId) throws InvalidOrderException {
        Order order = findOrder(orderId);
        if (order == null) {
            throw new InvalidOrderException("Order #" + orderId + " was not found.");
        }
        // remove() and the cooks' take() are atomic on the queue, so only one of them can win.
        if (order.getStatus() != OrderStatus.PLACED || !placedQueue.remove(order)) {
            throw new InvalidOrderException("Order #" + orderId + " is already being prepared and can't be cancelled.");
        }
        order.setStatus(OrderStatus.CANCELLED);
        synchronized (inventoryLock) {
            for (Map.Entry<MenuItem, Integer> entry : order.getItemCounts().entrySet()) {
                entry.getKey().release(entry.getValue());
            }
            try {
                storage.saveInventory(menu);
            } catch (IOException ex) {
                System.err.println("Warning: could not persist inventory: " + ex.getMessage());
            }
        }
        notifyListeners();
    }

    /**
     * Staff confirms an order that is being cooked is ready. Only now does the customer see
     * "Collect your order". If the cook's timer is still running the cook is freed straight away.
     */
    public void markReady(int orderId) throws InvalidOrderException {
        Order order = findOrder(orderId);
        if (order == null) {
            throw new InvalidOrderException("Order #" + orderId + " was not found.");
        }
        synchronized (order) {
            OrderStatus st = order.getStatus();
            if (st == OrderStatus.PLACED) {
                throw new InvalidOrderException("Order #" + orderId + " is still waiting for a cook.");
            }
            if (st != OrderStatus.PREPARING) {
                throw new InvalidOrderException("Order #" + orderId + " is not being cooked.");
            }
            order.setStatus(OrderStatus.READY);
            order.notifyAll(); // wakes the cook if it is still waiting out the prep time
        }
        synchronized (inventoryLock) {
            totalSales += order.getTotal();
        }
        historyLines.add(0, order.formatHistoryLine());
        try {
            storage.appendOrderHistory(order);
        } catch (IOException ex) {
            System.err.println("Warning: could not append order history: " + ex.getMessage());
        }
        notifyListeners();
    }

    /**
     * Marks a ready order as handed over, removing it from the pickup list.
     */
    public void markCollected(int orderId) throws InvalidOrderException {
        Order order = findOrder(orderId);
        if (order == null) {
            throw new InvalidOrderException("Order #" + orderId + " was not found.");
        }
        if (order.getStatus() != OrderStatus.READY) {
            throw new InvalidOrderException("Order #" + orderId + " is not ready for pickup.");
        }
        order.setStatus(OrderStatus.COLLECTED);
        notifyListeners();
    }

    private void autoCollectStaleOrders() {
        long cutoff = System.currentTimeMillis() - AUTO_COLLECT_SECONDS * 1000L;
        boolean changed = false;
        for (Order o : sessionOrders) {
            if (o.getStatus() == OrderStatus.READY && o.getReadyAtMillis() > 0 && o.getReadyAtMillis() < cutoff) {
                o.setStatus(OrderStatus.COLLECTED);
                changed = true;
            }
        }
        if (changed) {
            notifyListeners();
        }
    }

    /**
     * 1-based position of a waiting order in the FIFO queue, or 0 if it is not waiting.
     */
    public int getQueuePosition(Order order) {
        int pos = 0;
        for (Order queued : placedQueue) {
            pos++;
            if (queued == order) {
                return pos;
            }
        }
        return 0;
    }

    public int getQueueLength() {
        return placedQueue.size();
    }

    /** Number of orders in the queue ahead of a waiting order (0 if it is not waiting). */
    public int getOrdersAhead(Order order) {
        return Math.max(0, getQueuePosition(order) - 1);
    }

    /**
     * Seconds until each cook is free: cooks still within an order's prep time are busy for the rest of it.
     * A cook whose timer ran out has moved on, even if staff has not yet marked that order ready.
     */
    private int[] cookWorkloads() {
        int[] cookFreeIn = new int[COOK_COUNT];
        int busy = 0;
        for (Order o : sessionOrders) {
            if (o.getStatus() == OrderStatus.PREPARING && !o.isAwaitingStaff() && busy < COOK_COUNT) {
                cookFreeIn[busy++] = o.getRemainingPrepSeconds();
            }
        }
        return cookFreeIn;
    }

    /** Gives an order to the cook who is free soonest and returns when that cook will finish it. */
    private static int assignToSoonestCook(int[] cookFreeIn, int prepSeconds) {
        int cook = 0;
        for (int i = 1; i < cookFreeIn.length; i++) {
            if (cookFreeIn[i] < cookFreeIn[cook]) {
                cook = i;
            }
        }
        cookFreeIn[cook] += prepSeconds;
        return cookFreeIn[cook];
    }

    /**
     * Estimates how many seconds until an order is ready by replaying the FIFO queue
     * against the cooks' current workload: each order goes to the cook who is free first and
     * takes as long as its slowest dish. Orders whose cooking time is over return 0.
     */
    public int estimateSecondsUntilReady(Order target) {
        OrderStatus status = target.getStatus();
        if (status == OrderStatus.PREPARING) {
            return target.getRemainingPrepSeconds();
        }
        if (status != OrderStatus.PLACED) {
            return 0;
        }
        int[] cookFreeIn = cookWorkloads();
        for (Order queued : placedQueue) {
            int done = assignToSoonestCook(cookFreeIn, queued.getPrepSeconds());
            if (queued == target) {
                return done;
            }
        }
        // A cook took the order between the status check and the queue scan.
        return target.getPrepSeconds();
    }

    /**
     * Estimates how long a new order with the given prep time would take if it were placed now,
     * behind everything already queued.
     */
    public int estimateSecondsForNewOrder(int prepSeconds) {
        int[] cookFreeIn = cookWorkloads();
        for (Order queued : placedQueue) {
            assignToSoonestCook(cookFreeIn, queued.getPrepSeconds());
        }
        return assignToSoonestCook(cookFreeIn, prepSeconds);
    }

    /** Rounds a number of seconds up to whole minutes (0 stays 0). */
    public static int toMinutes(int seconds) {
        return seconds <= 0 ? 0 : (seconds + 59) / 60;
    }

    /**
     * Units sold per menu item for orders finished since the server started, best sellers first.
     */
    public Map<String, Integer> getItemSalesSinceStart() {
        Map<String, Integer> counts = new HashMap<>();
        for (Order o : sessionOrders) {
            if (o.getStatus() == OrderStatus.READY || o.getStatus() == OrderStatus.COLLECTED) {
                for (Map.Entry<MenuItem, Integer> e : o.getItemCounts().entrySet()) {
                    counts.merge(e.getKey().getName(), e.getValue(), Integer::sum);
                }
            }
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort((a, b) -> b.getValue() - a.getValue());
        Map<String, Integer> result = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : sorted) {
            result.put(e.getKey(), e.getValue());
        }
        return result;
    }

    /**
     * Average seconds from placing to ready for orders finished since the server started (0 if none).
     */
    public double getAverageWaitSeconds() {
        long total = 0;
        int n = 0;
        for (Order o : sessionOrders) {
            if (o.getStatus() == OrderStatus.READY || o.getStatus() == OrderStatus.COLLECTED) {
                total += o.getWaitSeconds();
                n++;
            }
        }
        return n == 0 ? 0.0 : (double) total / n;
    }

    public void shutdown() {
        housekeeper.shutdownNow();
        for (Thread t : cookThreads) {
            t.interrupt();
        }
    }

    /**
     * Inner class implementing Runnable for each concurrent kitchen cook thread.
     * A cook takes the next order, cooks it for its prep time, then moves on to the next order.
     * Staff decides when an order is actually ready for pickup (see markReady).
     */
    private class CookWorker implements Runnable {
        private final String cookName;

        CookWorker(String cookName) {
            this.cookName = cookName;
        }

        @Override
        public void run() {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    Order order = placedQueue.take(); // FIFO blocking retrieval
                    order.setAssignedCook(cookName);
                    order.setStatus(OrderStatus.PREPARING);
                    notifyListeners();

                    // Cook for the dish's prep time, or less if staff marks the order ready early.
                    long deadline = System.currentTimeMillis() + order.getPrepSeconds() * 1000L;
                    boolean cookedOnTimer;
                    synchronized (order) {
                        long left;
                        while (order.getStatus() == OrderStatus.PREPARING
                                && (left = deadline - System.currentTimeMillis()) > 0) {
                            order.wait(left);
                        }
                        cookedOnTimer = order.getStatus() == OrderStatus.PREPARING;
                        if (cookedOnTimer) {
                            // Food is done; it stays on the staff board until staff presses "Ready for pickup".
                            order.markCooked();
                        }
                    }
                    if (cookedOnTimer) {
                        notifyListeners();
                    }
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Result returned after successfully placing an order.
     */
    public static class PlacedOrderResult {
        private final Order order;
        private final File receiptFile;

        public PlacedOrderResult(Order order, File receiptFile) {
            this.order = order;
            this.receiptFile = receiptFile;
        }

        public Order getOrder() {
            return order;
        }

        public File getReceiptFile() {
            return receiptFile;
        }
    }
}
