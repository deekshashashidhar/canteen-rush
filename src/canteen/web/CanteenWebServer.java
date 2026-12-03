package canteen.web;

import canteen.exception.InvalidOrderException;
import canteen.exception.OutOfStockException;
import canteen.model.ComboDeal;
import canteen.model.MenuItem;
import canteen.model.Order;
import canteen.model.OrderStatus;
import canteen.model.Orderable;
import canteen.model.PaymentMethod;
import canteen.service.FileStorageManager;
import canteen.service.KitchenManager;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Pure Java HTTP web interface for Canteen Rush using JDK's built-in HttpServer.
 * Zero JavaScript or external frameworks — reuses the exact same OOP model,
 * Decorator add-ons, custom exceptions, FileStorageManager, and 3-thread KitchenManager.
 *
 * Customer page: "/" (menu, cart, checkout) with two auto-refreshing iframes,
 * "/my-orders" (this browser's orders) and "/board" (public pickup board).
 * Staff page: "/staff" (restock, rush hour, stock, sales, CSV export), optionally
 * protected by the STAFF_PIN environment variable.
 */
public class CanteenWebServer {

    private static final int MAX_QTY_PER_ADD = 10;
    private static final Set<String> SAFE_REDIRECTS = Set.of("/", "/my-orders", "/staff", "/staff/board");

    /** One cart row: a menu item with its add-ons and how many of them. */
    private static class CartEntry {
        final MenuItem item;
        final boolean cheese;
        final boolean large;
        int qty;

        CartEntry(MenuItem item, boolean cheese, boolean large, int qty) {
            this.item = item;
            this.cheese = cheese;
            this.large = large;
            this.qty = qty;
        }

        String key() {
            return key(item, cheese, large);
        }

        static String key(MenuItem item, boolean cheese, boolean large) {
            return item.getId() + (cheese ? "+cheese" : "") + (large ? "+large" : "");
        }
    }

    private static class SessionState {
        final Map<String, CartEntry> cart = new LinkedHashMap<>();
        final List<Integer> myOrderIds = new ArrayList<>();
        String errorMessage;
        String infoMessage;
        String lastReceipt;
        int lastReceiptOrderId;
        String lastName = "";
        String ordersFrameMessage;
        boolean staff;
    }

    private final KitchenManager kitchen;
    private final String staffPin;
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();

    public CanteenWebServer(KitchenManager kitchen, String staffPin) {
        this.kitchen = kitchen;
        this.staffPin = staffPin == null ? "" : staffPin.trim();
    }

    public static void main(String[] args) throws IOException {
        String portEnv = System.getenv("PORT");
        int port = 80;
        if (portEnv != null && !portEnv.trim().isEmpty()) {
            port = Integer.parseInt(portEnv.trim());
        } else if (args.length > 0) {
            port = Integer.parseInt(args[0]);
        }

        String dataDir = System.getenv("CANTEEN_DATA_DIR");
        if (dataDir == null || dataDir.trim().isEmpty()) {
            dataDir = "data";
        }

        FileStorageManager storage = new FileStorageManager(dataDir);
        KitchenManager kitchen = new KitchenManager(storage);
        HttpServer server = startServer(port, kitchen, System.getenv("STAFF_PIN"));

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(2);
            kitchen.shutdown();
        }));

        System.out.println("Canteen Rush Pure-Java Web Server listening on port " + port);
    }

    /**
     * Starts the web app on the given port (0 picks a free port) and returns the running server.
     * Used by main() and by the automated tests.
     */
    public static HttpServer startServer(int port, KitchenManager kitchen, String staffPin) throws IOException {
        CanteenWebServer app = new CanteenWebServer(kitchen, staffPin);
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", app::route);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        return server;
    }

    // ---------- Routing ----------

    private void route(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        boolean post = "POST".equalsIgnoreCase(ex.getRequestMethod());
        try {
            if (post) {
                switch (path) {
                    case "/cart/add" -> handleAddToCart(ex);
                    case "/cart/update" -> handleUpdateCart(ex);
                    case "/cart/clear" -> handleClearCart(ex);
                    case "/order/place" -> handlePlaceOrder(ex);
                    case "/order/cancel" -> handleCancelOrder(ex);
                    case "/order/collect" -> handleCollectOrder(ex);
                    case "/order/ready" -> handleMarkReady(ex);
                    case "/staff/login" -> handleStaffLogin(ex);
                    case "/staff/logout" -> handleStaffLogout(ex);
                    case "/staff/rush" -> handleRushHour(ex);
                    case "/staff/restock" -> handleRestock(ex);
                    default -> sendText(ex, 404, "Not Found");
                }
                return;
            }
            switch (path) {
                case "/" -> handleHome(ex);
                case "/board" -> handlePublicBoard(ex);
                case "/my-orders" -> handleMyOrders(ex);
                case "/receipt" -> handleReceiptDownload(ex);
                case "/staff" -> handleStaffHome(ex);
                case "/staff/board" -> handleStaffBoard(ex);
                case "/staff/history.csv" -> handleHistoryCsv(ex);
                case "/health" -> sendText(ex, 200, "OK");
                default -> sendText(ex, 404, "Not Found");
            }
        } catch (RuntimeException err) {
            System.err.println("Request failed for " + path + ": " + err);
            sendText(ex, 500, "Something went wrong.");
        }
    }

    // ---------- Session & HTTP Helpers ----------

    private String resolveSessionId(HttpExchange ex) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies != null) {
            for (String header : cookies) {
                for (String part : header.split(";")) {
                    String trimmed = part.trim();
                    if (trimmed.startsWith("canteen_sid=")) {
                        String val = trimmed.substring("canteen_sid=".length()).trim();
                        if (!val.isEmpty()) {
                            return val;
                        }
                    }
                }
            }
        }
        String sid = UUID.randomUUID().toString();
        ex.getResponseHeaders().add("Set-Cookie", "canteen_sid=" + sid + "; Path=/; HttpOnly; SameSite=Lax");
        return sid;
    }

    private SessionState getSession(HttpExchange ex) {
        String sid = resolveSessionId(ex);
        return sessions.computeIfAbsent(sid, k -> new SessionState());
    }

    private boolean isStaff(SessionState session) {
        if (staffPin.isEmpty()) {
            return true; // demo mode: no PIN configured
        }
        synchronized (session) {
            return session.staff;
        }
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> map = new HashMap<>();
        if (raw == null || raw.isEmpty()) {
            return map;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String val = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(key, val);
            }
        }
        return map;
    }

    private Map<String, String> parseFormBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            return parseQuery(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static int parseIntOr(String s, int fallback) {
        if (s == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void redirect(HttpExchange ex, String location) throws IOException {
        ex.getResponseHeaders().set("Location", SAFE_REDIRECTS.contains(location) ? location : "/");
        ex.sendResponseHeaders(303, -1);
        ex.close();
    }

    private static void sendHtml(HttpExchange ex, int status, String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void sendText(HttpExchange ex, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void sendDownload(HttpExchange ex, String contentType, String filename, byte[] bytes)
            throws IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String money(double v) {
        return String.format("AED %.2f", v);
    }

    /** Wait estimate in whole minutes, rounded up. */
    private static String formatWait(int seconds) {
        int minutes = KitchenManager.toMinutes(seconds);
        if (minutes <= 0) {
            return "any moment now";
        }
        return "about " + minutes + " min";
    }

    private static String plural(int n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }

    /** Expands grouped cart rows into one decorated Orderable per unit. */
    private List<Orderable> expandCart(SessionState session) throws InvalidOrderException {
        List<Orderable> lines = new ArrayList<>();
        for (CartEntry e : session.cart.values()) {
            for (int i = 0; i < e.qty; i++) {
                lines.add(kitchen.buildOrderLine(e.item, e.cheese, e.large));
            }
        }
        return lines;
    }

    private static int unitsInCart(SessionState session, MenuItem item) {
        int n = 0;
        for (CartEntry e : session.cart.values()) {
            if (e.item == item) {
                n += e.qty;
            }
        }
        return n;
    }

    private static boolean ownsOrder(SessionState session, int orderId) {
        synchronized (session) {
            return session.myOrderIds.contains(orderId);
        }
    }

    // ---------- Customer Actions ----------

    /**
     * Adds every menu item with a quantity above zero in one go (multi-select ordering).
     */
    private void handleAddToCart(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        Map<String, String> form = parseFormBody(ex);

        List<String> added = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        synchronized (session) {
            session.errorMessage = null;
            session.infoMessage = null;
            for (MenuItem m : kitchen.getMenu()) {
                int qty = parseIntOr(form.get("qty_" + m.getId()), 0);
                if (qty <= 0) {
                    continue;
                }
                qty = Math.min(qty, MAX_QTY_PER_ADD);
                boolean cheese = "on".equals(form.get("cheese_" + m.getId()));
                boolean large = "on".equals(form.get("large_" + m.getId()));
                int already = unitsInCart(session, m);
                int stock = m.getStock();
                if (already + qty > stock) {
                    int canAdd = Math.max(0, stock - already);
                    problems.add(canAdd == 0
                            ? m.getName() + " is sold out" + (already > 0 ? " (all remaining are in your cart)" : "")
                            : "only " + canAdd + " more " + m.getName() + " available");
                    continue;
                }
                try {
                    Orderable sample = kitchen.buildOrderLine(m, cheese, large);
                    String key = CartEntry.key(m, cheese, large);
                    CartEntry entry = session.cart.get(key);
                    if (entry == null) {
                        session.cart.put(key, new CartEntry(m, cheese, large, qty));
                    } else {
                        entry.qty += qty;
                    }
                    added.add(qty + " × " + sample.getDescription());
                } catch (InvalidOrderException err) {
                    problems.add(err.getMessage());
                }
            }
            if (added.isEmpty() && problems.isEmpty()) {
                session.errorMessage = "Set a quantity for at least one item, then press 'Add to cart'.";
            } else {
                if (!added.isEmpty()) {
                    session.infoMessage = "Added to cart: " + String.join(", ", added) + ".";
                }
                if (!problems.isEmpty()) {
                    String joined = String.join("; ", problems);
                    session.errorMessage = "Not added: " + joined + (joined.endsWith(".") ? "" : ".");
                }
            }
        }
        redirect(ex, "/");
    }

    /**
     * Changes one cart row: op = inc, dec or remove.
     */
    private void handleUpdateCart(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        Map<String, String> form = parseFormBody(ex);
        String key = form.get("key");
        String op = form.getOrDefault("op", "");
        synchronized (session) {
            session.errorMessage = null;
            session.infoMessage = null;
            CartEntry entry = key == null ? null : session.cart.get(key);
            if (entry != null) {
                switch (op) {
                    case "inc" -> {
                        if (unitsInCart(session, entry.item) + 1 > entry.item.getStock()) {
                            session.errorMessage = "No more " + entry.item.getName() + " in stock.";
                        } else {
                            entry.qty++;
                        }
                    }
                    case "dec" -> {
                        entry.qty--;
                        if (entry.qty <= 0) {
                            session.cart.remove(key);
                        }
                    }
                    case "remove" -> session.cart.remove(key);
                    default -> { }
                }
            }
        }
        redirect(ex, "/");
    }

    private void handleClearCart(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        synchronized (session) {
            session.cart.clear();
            session.errorMessage = null;
            session.infoMessage = "Cart cleared.";
        }
        redirect(ex, "/");
    }

    private void handlePlaceOrder(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        Map<String, String> form = parseFormBody(ex);
        String customerName = form.getOrDefault("customerName", "");
        PaymentMethod payment = PaymentMethod.fromString(form.get("payment"));

        synchronized (session) {
            session.errorMessage = null;
            session.infoMessage = null;
            session.lastName = customerName;
            try {
                List<Orderable> lines = expandCart(session);
                KitchenManager.PlacedOrderResult res = kitchen.placeOrder(customerName, lines, payment);
                Order order = res.getOrder();
                session.cart.clear();
                session.myOrderIds.add(order.getId());
                session.lastReceipt = order.formatReceipt();
                session.lastReceiptOrderId = order.getId();
                session.lastName = order.getCustomerName();
                session.infoMessage = "Order #" + order.getId() + " placed for " + order.getCustomerName()
                        + ". Track it under 'My orders'.";
            } catch (InvalidOrderException | OutOfStockException err) {
                session.errorMessage = err.getMessage();
            }
        }
        redirect(ex, "/");
    }

    private void handleCancelOrder(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        Map<String, String> form = parseFormBody(ex);
        int orderId = parseIntOr(form.get("orderId"), -1);
        String back = form.getOrDefault("back", "/my-orders");
        String message;
        if (!ownsOrder(session, orderId) && !isStaff(session)) {
            message = "You can only cancel your own orders.";
        } else {
            try {
                kitchen.cancelOrder(orderId);
                message = "Order #" + orderId + " cancelled.";
            } catch (InvalidOrderException err) {
                message = err.getMessage();
            }
        }
        synchronized (session) {
            if ("/my-orders".equals(back)) {
                session.ordersFrameMessage = message;
            } else {
                session.infoMessage = message;
            }
        }
        redirect(ex, back);
    }

    private void handleCollectOrder(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        Map<String, String> form = parseFormBody(ex);
        int orderId = parseIntOr(form.get("orderId"), -1);
        String back = form.getOrDefault("back", "/my-orders");
        if (ownsOrder(session, orderId) || isStaff(session)) {
            try {
                kitchen.markCollected(orderId);
            } catch (InvalidOrderException ignored) {
                // Already collected (e.g. auto-cleared): nothing to do.
            }
        }
        redirect(ex, back);
    }

    /**
     * Staff presses "Ready for pickup" on an order that is being cooked. Only then does the
     * customer's dashboard switch to "Collect your order".
     */
    private void handleMarkReady(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        Map<String, String> form = parseFormBody(ex);
        int orderId = parseIntOr(form.get("orderId"), -1);
        String back = form.getOrDefault("back", "/staff/board");
        if (isStaff(session)) {
            try {
                kitchen.markReady(orderId);
            } catch (InvalidOrderException ignored) {
                // Already ready or not cooking any more (double click): the board shows the current state.
            }
        }
        redirect(ex, back);
    }

    private void handleReceiptDownload(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        int orderId = parseIntOr(parseQuery(ex.getRequestURI().getRawQuery()).get("id"), -1);
        Order order = kitchen.findOrder(orderId);
        boolean signedInStaff;
        synchronized (session) {
            signedInStaff = session.staff; // demo mode (no PIN) does not unlock other people's receipts
        }
        if (order == null || (!ownsOrder(session, orderId) && !signedInStaff)) {
            sendText(ex, 404, "Receipt not found.");
            return;
        }
        sendDownload(ex, "text/plain; charset=UTF-8", "canteen-rush-receipt-" + orderId + ".txt",
                order.formatReceipt().getBytes(StandardCharsets.UTF_8));
    }

    // ---------- Staff Actions ----------

    private void handleStaffLogin(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        Map<String, String> form = parseFormBody(ex);
        String pin = form.getOrDefault("pin", "");
        boolean ok = !staffPin.isEmpty() && MessageDigest.isEqual(
                pin.getBytes(StandardCharsets.UTF_8), staffPin.getBytes(StandardCharsets.UTF_8));
        synchronized (session) {
            session.staff = ok;
            session.errorMessage = ok ? null : "Wrong staff PIN.";
        }
        redirect(ex, "/staff");
    }

    private void handleStaffLogout(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        synchronized (session) {
            session.staff = false;
        }
        redirect(ex, "/");
    }

    private void handleRushHour(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        if (isStaff(session)) {
            String info = null;
            String err = null;
            try {
                int made = kitchen.simulateRushHour();
                info = "Rush hour triggered: " + made + " orders queued across " + kitchen.getCookCount() + " cooks.";
            } catch (OutOfStockException e) {
                err = e.getMessage() + " Click 'Restock menu' to replenish.";
            }
            synchronized (session) {
                session.infoMessage = info;
                session.errorMessage = err;
            }
        }
        redirect(ex, "/staff");
    }

    private void handleRestock(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        if (isStaff(session)) {
            kitchen.restockAll();
            synchronized (session) {
                session.errorMessage = null;
                session.infoMessage = "All menu items restocked to default inventory levels.";
            }
        }
        redirect(ex, "/staff");
    }

    private void handleHistoryCsv(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        if (!isStaff(session)) {
            redirect(ex, "/staff");
            return;
        }
        File file = kitchen.getStorage().getHistoryFile();
        byte[] bytes = file.exists()
                ? Files.readAllBytes(file.toPath())
                : "OrderID,Customer,TotalAED,Time,Cook,Items\n".getBytes(StandardCharsets.UTF_8);
        sendDownload(ex, "text/csv; charset=UTF-8", "order_history.csv", bytes);
    }

    // ---------- Shared HTML ----------

    private static final String BASE_CSS =
            "*{box-sizing:border-box;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;}"
            + "body{margin:0;background:#f5f7fa;color:#2b2f32;}"
            + "a{color:#0b5ed7;}"
            + ".btn{border:none;border-radius:6px;padding:10px 16px;font-weight:700;font-size:14px;cursor:pointer;color:#fff;text-decoration:none;display:inline-block;}"
            + ".btn-primary{background:#0b5ed7;}.btn-primary:hover{background:#094db1;}"
            + ".btn-slate{background:#495057;}.btn-slate:hover{background:#343a40;}"
            + ".btn-light{background:#e9ecef;color:#2b2f32;}.btn-light:hover{background:#dee2e6;}"
            + ".btn-danger{background:#b02a37;}.btn-danger:hover{background:#8f1f2b;}"
            + ".btn-sm{padding:4px 9px;font-size:12px;}"
            + ".btn-full{width:100%;margin-top:8px;}"
            + ".alert{padding:10px 14px;border-radius:6px;margin-bottom:12px;font-size:14px;font-weight:600;}"
            + ".alert-err{background:#fdeaea;color:#b91c1c;border:1px solid #f5c2c7;}"
            + ".alert-ok{background:#e3f6e8;color:#146c43;border:1px solid #badbcc;}"
            + ".badge{font-size:11px;font-weight:700;padding:2px 6px;border-radius:4px;background:#e8f1fc;color:#0b5ed7;margin-left:6px;white-space:nowrap;}"
            + ".badge-veg{background:#e3f6e8;color:#146c43;}.badge-nonveg{background:#fdeaea;color:#b02a37;}"
            + ".badge-low{background:#fff3cd;color:#8a5a00;}.badge-out{background:#f1f3f5;color:#6c757d;}"
            + ".muted{color:#6c757d;font-size:12px;}"
            + ".bar{height:7px;background:#e9ecef;border-radius:4px;overflow:hidden;margin-top:4px;}"
            + ".bar>span{display:block;height:100%;background:#0b5ed7;}"
            + "table{width:100%;border-collapse:collapse;font-size:13px;}"
            + "th,td{text-align:left;padding:6px 8px;border-bottom:1px solid #e9ecef;}"
            + "th{color:#495057;font-size:12px;}";

    private static void appendAlerts(StringBuilder html, String errMsg, String infoMsg) {
        if (errMsg != null) {
            html.append("<div class='alert alert-err' role='alert'>").append(esc(errMsg)).append("</div>");
        }
        if (infoMsg != null) {
            html.append("<div class='alert alert-ok' role='status'>").append(esc(infoMsg)).append("</div>");
        }
    }

    // ---------- Customer Page ----------

    private void handleHome(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        boolean vegOnly = "veg".equals(parseQuery(ex.getRequestURI().getRawQuery()).get("diet"));

        List<CartEntry> cartCopy = new ArrayList<>();
        List<Orderable> cartLines = new ArrayList<>();
        String errMsg;
        String infoMsg;
        String receipt;
        int receiptOrderId;
        String lastName;
        synchronized (session) {
            for (CartEntry e : session.cart.values()) {
                cartCopy.add(new CartEntry(e.item, e.cheese, e.large, e.qty));
            }
            try {
                cartLines = expandCart(session);
            } catch (InvalidOrderException ignored) {
                // Cart only ever holds validated combinations.
            }
            errMsg = session.errorMessage;
            infoMsg = session.infoMessage;
            receipt = session.lastReceipt;
            receiptOrderId = session.lastReceiptOrderId;
            lastName = session.lastName;
            session.errorMessage = null;
            session.infoMessage = null;
        }

        double subtotal = 0.0;
        for (Orderable line : cartLines) {
            subtotal += line.getPrice();
        }
        double discount = ComboDeal.discountFor(cartLines);
        double total = Math.max(0.0, subtotal - discount);
        int slowestPrep = 0;
        for (Orderable line : cartLines) {
            slowestPrep = Math.max(slowestPrep, line.getPrepSeconds());
        }
        int queueLength = kitchen.getQueueLength();

        StringBuilder html = new StringBuilder(16384);
        html.append("<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>")
            .append("<meta name='viewport' content='width=device-width, initial-scale=1.0'>")
            .append("<title>Canteen Rush — Order food</title>")
            .append("<style>").append(BASE_CSS)
            .append("body{padding:18px;}")
            .append(".shell{max-width:1280px;margin:0 auto;background:#fff;border:1px solid #c8cdd2;border-radius:10px;padding:18px;box-shadow:0 4px 16px rgba(0,0,0,.05);}")
            .append(".topbar{display:flex;justify-content:space-between;align-items:center;border-bottom:1px solid #c8cdd2;padding-bottom:12px;margin-bottom:16px;flex-wrap:wrap;gap:10px;}")
            .append(".topbar h1{margin:0;font-size:26px;color:#1b365d;}.subtitle{font-size:13px;color:#5c646b;margin-top:2px;}")
            .append(".grid{display:grid;grid-template-columns:1.1fr 1fr 1fr;gap:16px;}")
            .append("@media(max-width:1060px){.grid{grid-template-columns:1fr 1fr;}.grid>.col:last-child{grid-column:1 / -1;}}")
            .append("@media(max-width:700px){body{padding:8px;}.shell{padding:12px;}.grid{grid-template-columns:1fr;}}")
            .append(".col{border:1px solid #c8cdd2;border-radius:8px;padding:14px;background:#fff;display:flex;flex-direction:column;min-width:0;}")
            .append(".col h2{margin:0 0 10px 0;font-size:18px;color:#1b365d;}")
            .append(".filters{font-size:13px;margin-bottom:8px;display:flex;gap:10px;align-items:center;flex-wrap:wrap;}")
            .append(".filters a{padding:3px 9px;border-radius:12px;border:1px solid #c8cdd2;text-decoration:none;color:#2b2f32;}")
            .append(".filters a.on{background:#1b365d;color:#fff;border-color:#1b365d;}")
            .append(".kitchen{font-size:12px;color:#495057;margin-bottom:8px;}")
            .append(".sums div.eta{display:block;font-size:13px;background:#e8f1fc;border:1px solid #b6d4fe;color:#084298;border-radius:6px;padding:7px 9px;margin-top:8px;}")
            .append(".deal{font-size:12px;background:#fff8e1;border:1px solid #ffe08a;color:#7a5600;border-radius:6px;padding:6px 9px;margin-bottom:8px;}")
            .append(".cat{font-size:12px;font-weight:700;text-transform:uppercase;letter-spacing:.04em;color:#6c757d;margin:10px 0 5px;}")
            .append(".menu-item{display:flex;justify-content:space-between;gap:10px;padding:9px 10px;border:1px solid #dee2e6;border-radius:6px;margin-bottom:7px;}")
            .append(".menu-item.soldout{opacity:.55;background:#f8f9fa;}")
            .append(".meta{font-size:13px;color:#495057;margin-top:2px;}.note{font-size:11px;color:#6c757d;}")
            .append(".addon{display:inline-flex;align-items:center;gap:4px;font-size:12px;margin:5px 10px 0 0;cursor:pointer;}")
            .append(".qty{display:flex;flex-direction:column;align-items:flex-end;gap:2px;font-size:11px;color:#6c757d;}")
            .append(".qty input{width:62px;padding:6px;border:1px solid #c8cdd2;border-radius:6px;font-size:14px;text-align:center;}")
            .append(".cart-box{border:1px solid #c8cdd2;border-radius:6px;min-height:120px;padding:8px;background:#fcfdff;font-size:14px;}")
            .append(".cart-row{display:flex;justify-content:space-between;align-items:center;gap:8px;padding:6px 2px;border-bottom:1px dashed #e1e5ea;}")
            .append(".cart-row:last-child{border-bottom:none;}")
            .append(".cart-row form{display:flex;gap:4px;margin:0;}")
            .append(".sums{margin:10px 0;font-size:14px;}.sums div{display:flex;justify-content:space-between;}")
            .append(".total{font-size:18px;font-weight:700;color:#1b365d;margin-top:4px;}")
            .append(".disc{color:#146c43;}")
            .append("label.field{font-size:14px;font-weight:600;display:block;margin-top:6px;}")
            .append("input[type=text]{width:100%;padding:9px 10px;border:1px solid #c8cdd2;border-radius:6px;font-size:14px;margin-top:4px;}")
            .append("fieldset{border:1px solid #dee2e6;border-radius:6px;margin:10px 0 0;padding:6px 10px;font-size:14px;}")
            .append("fieldset legend{font-weight:600;font-size:13px;padding:0 4px;}")
            .append("fieldset label{margin-right:12px;white-space:nowrap;cursor:pointer;}")
            .append(".receipt{margin-top:12px;border:2px solid #0b5ed7;border-radius:8px;padding:10px;background:#f8fafc;}")
            .append(".receipt pre{margin:0;font-family:Consolas,monospace;font-size:12px;white-space:pre-wrap;}")
            .append("iframe{width:100%;border:none;}")
            .append(".footer{margin-top:14px;font-size:12px;color:#6c757d;text-align:right;}")
            .append("</style></head><body><div class='shell'>");

        // Top bar (customer-facing; developer and staff controls live on /staff)
        html.append("<div class='topbar'><div><h1>Canteen Rush</h1>")
            .append("<div class='subtitle'>Order ahead, skip the queue. Pick up when your number shows as ready.</div></div>")
            .append("<a class='btn btn-light' href='/staff'>Staff view</a></div>");

        appendAlerts(html, errMsg, infoMsg);

        html.append("<div class='grid'>");

        // Column 1: Menu with a quantity per item (multi-select)
        html.append("<div class='col'><h2>Menu</h2>")
            .append("<div class='filters'><span class='muted'>Show:</span>")
            .append("<a href='/'").append(vegOnly ? "" : " class='on'").append(">All</a>")
            .append("<a href='/?diet=veg'").append(vegOnly ? " class='on'" : "").append(">Vegetarian only</a></div>")
            .append("<div class='deal'>").append(esc(ComboDeal.DESCRIPTION)).append("</div>")
            .append("<div class='kitchen'>Kitchen right now: <b>").append(plural(queueLength, "order"))
            .append("</b> in the queue, ").append(kitchen.getCookCount()).append(" cooks.</div>")
            .append("<form method='POST' action='/cart/add'>");
        String lastCategory = null;
        for (MenuItem m : kitchen.getMenu()) {
            if (vegOnly && !m.isVegetarianFriendly()) {
                continue;
            }
            if (!m.getCategory().equals(lastCategory)) {
                lastCategory = m.getCategory();
                html.append("<div class='cat'>").append(esc(lastCategory)).append("</div>");
            }
            int stock = m.getStock();
            boolean out = stock <= 0;
            String id = esc(m.getId());
            html.append("<div class='menu-item").append(out ? " soldout" : "").append("'><div>")
                .append("<div><b id='name_").append(id).append("'>").append(esc(m.getName())).append("</b>");
            if ("Food".equals(m.getCategory())) {
                html.append(m.isVegetarianFriendly()
                        ? "<span class='badge badge-veg'>Veg</span>"
                        : "<span class='badge badge-nonveg'>Non-veg</span>");
            }
            if (out) {
                html.append("<span class='badge badge-out'>Sold out</span>");
            } else if (m.isLowStock()) {
                html.append("<span class='badge badge-low'>Only ").append(stock).append(" left</span>");
            }
            html.append("</div><div class='meta'>").append(money(m.getBasePrice()))
                .append(" &middot; takes about ").append(m.getPrepMinutes()).append(" min</div>")
                .append("<div class='note'>").append(esc(m.getPrepNote())).append("</div>");
            if (!out && m.allowsExtraCheese()) {
                html.append("<label class='addon'><input type='checkbox' name='cheese_").append(id).append("'> Extra cheese (+AED 3.00)</label>");
            }
            if (!out && m.allowsLargeSize()) {
                html.append("<label class='addon'><input type='checkbox' name='large_").append(id).append("'> Large size (+AED 4.00)</label>");
            }
            html.append("</div><div class='qty'><label for='qty_").append(id).append("'>Qty</label>")
                .append("<input type='number' id='qty_").append(id).append("' name='qty_").append(id)
                .append("' min='0' max='").append(Math.max(0, Math.min(stock, MAX_QTY_PER_ADD)))
                .append("' value='0' aria-label='Quantity of ").append(esc(m.getName())).append("'")
                .append(out ? " disabled" : "").append("></div></div>");
        }
        html.append("<button class='btn btn-primary btn-full' type='submit'>Add selected to cart</button>")
            .append("</form></div>");

        // Column 2: Cart and checkout
        html.append("<div class='col'><h2>Your cart</h2><div class='cart-box'>");
        if (cartCopy.isEmpty()) {
            html.append("<span class='muted'>Your cart is empty. Set a quantity next to one or more items and press 'Add selected to cart'.</span>");
        } else {
            for (CartEntry e : cartCopy) {
                Orderable sample;
                try {
                    sample = kitchen.buildOrderLine(e.item, e.cheese, e.large);
                } catch (InvalidOrderException err) {
                    continue; // never stored: add-ons are validated when added
                }
                double unit = sample.getPrice();
                String desc = sample.getDescription();
                String key = esc(e.key());
                html.append("<div class='cart-row'><div><b>").append(e.qty).append(" × </b>").append(esc(desc))
                    .append("<div class='muted'>").append(money(unit * e.qty)).append("</div></div>")
                    .append("<form method='POST' action='/cart/update'><input type='hidden' name='key' value='").append(key).append("'>")
                    .append("<button class='btn btn-light btn-sm' name='op' value='dec' aria-label='One less ").append(esc(desc)).append("'>−</button>")
                    .append("<button class='btn btn-light btn-sm' name='op' value='inc' aria-label='One more ").append(esc(desc)).append("'>+</button>")
                    .append("<button class='btn btn-light btn-sm' name='op' value='remove' aria-label='Remove ").append(esc(desc)).append("'>Remove</button>")
                    .append("</form></div>");
            }
        }
        html.append("</div><div class='sums'>");
        if (discount > 0) {
            html.append("<div><span>Subtotal</span><span>").append(money(subtotal)).append("</span></div>")
                .append("<div class='disc'><span>Combo discount (×").append(ComboDeal.countCombos(cartLines))
                .append(")</span><span>−").append(money(discount)).append("</span></div>");
        }
        html.append("<div class='total'><span>Total</span><span>").append(money(total)).append("</span></div>");
        if (!cartCopy.isEmpty()) {
            html.append("<div class='eta'>If you order now: ready in <b>")
                .append(formatWait(kitchen.estimateSecondsForNewOrder(slowestPrep))).append("</b>")
                .append(queueLength > 0 ? " (" + plural(queueLength, "order") + " ahead of you)" : "")
                .append(".</div>");
        }
        html.append("</div>")
            .append("<form method='POST' action='/order/place'>")
            .append("<label class='field' for='customerName'>Your name</label>")
            .append("<input type='text' id='customerName' name='customerName' placeholder='Student / staff name' required minlength='2' maxlength='")
            .append(KitchenManager.MAX_NAME_LENGTH).append("' value='").append(esc(lastName)).append("' autocomplete='name'>")
            .append("<fieldset><legend>Pay at pickup with</legend>");
        for (PaymentMethod pm : PaymentMethod.values()) {
            html.append("<label><input type='radio' name='payment' value='").append(pm.name()).append("'")
                .append(pm == PaymentMethod.CASH ? " checked" : "").append("> ").append(esc(pm.getLabel())).append("</label>");
        }
        html.append("</fieldset>")
            .append("<button class='btn btn-primary btn-full' type='submit'").append(cartCopy.isEmpty() ? " disabled" : "")
            .append(">Place order</button></form>");
        if (!cartCopy.isEmpty()) {
            html.append("<form method='POST' action='/cart/clear'>")
                .append("<button class='btn btn-slate btn-full' type='submit'>Clear cart</button></form>");
        }

        if (receipt != null) {
            html.append("<div class='receipt'><div style='display:flex;justify-content:space-between;align-items:center;margin-bottom:6px;'>")
                .append("<b style='color:#0b5ed7;'>Your latest receipt</b>")
                .append("<a class='btn btn-light btn-sm' href='/receipt?id=").append(receiptOrderId).append("'>Download</a></div>")
                .append("<pre>").append(esc(receipt)).append("</pre></div>");
        }
        html.append("</div>");

        // Column 3: this browser's orders + public pickup board (auto-refreshing iframes)
        html.append("<div class='col' style='padding:10px;'>")
            .append("<iframe src='/my-orders' title='My orders' style='height:300px;'></iframe>")
            .append("<iframe src='/board' title='Pickup board' style='height:360px;'></iframe>")
            .append("</div>");

        html.append("</div>"); // grid
        html.append("<div class='footer'>Prices in UAE dirhams. Payment is taken at the pickup counter.</div>");
        html.append("</div></body></html>");
        sendHtml(ex, 200, html.toString());
    }

    /**
     * This browser's orders with live status, queue position, estimated wait, cancel and collect.
     */
    private void handleMyOrders(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        List<Integer> ids;
        String infoMsg;
        synchronized (session) {
            ids = new ArrayList<>(session.myOrderIds);
            // Messages from cancel actions taken inside this frame are shown here.
            infoMsg = session.ordersFrameMessage;
            session.ordersFrameMessage = null;
        }

        StringBuilder html = new StringBuilder(4096);
        html.append("<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>")
            .append("<meta http-equiv='refresh' content='3'>")
            .append("<style>").append(BASE_CSS)
            .append("body{background:#fff;padding:4px;}")
            .append("h2{margin:0 0 8px 0;font-size:18px;color:#1b365d;}")
            .append(".order{border:1px solid #dee2e6;border-radius:6px;padding:8px 10px;margin-bottom:7px;font-size:13px;}")
            .append(".order form{display:inline;margin:0;}")
            .append(".st{font-weight:700;}.st-PLACED{color:#8a5a00;}.st-PREPARING{color:#0b5ed7;}.st-READY{color:#146c43;}")
            .append(".order.ready{border:2px solid #3b9454;background:#e3f6e8;}")
            .append(".collect{font-size:16px;font-weight:800;color:#146c43;margin-top:4px;}")
            .append(".st-COLLECTED,.st-CANCELLED{color:#6c757d;}")
            .append(".row{display:flex;justify-content:space-between;align-items:center;gap:8px;}")
            .append("</style></head><body><h2>My orders</h2>");
        if (infoMsg != null) {
            html.append("<div class='alert alert-ok' role='status'>").append(esc(infoMsg)).append("</div>");
        }

        int shown = 0;
        for (int i = ids.size() - 1; i >= 0 && shown < 5; i--) {
            Order o = kitchen.findOrder(ids.get(i));
            if (o == null) {
                continue;
            }
            shown++;
            OrderStatus st = o.getStatus();
            boolean awaitingStaff = o.isAwaitingStaff();
            html.append("<div class='order").append(st == OrderStatus.READY ? " ready" : "").append("'><div class='row'><div><b>#")
                .append(o.getId()).append("</b> &middot; ")
                .append(money(o.getTotal())).append("</div><span class='st st-").append(st.name()).append("'>");
            switch (st) {
                case PLACED -> html.append("In queue");
                case PREPARING -> html.append(awaitingStaff ? "Almost ready" : "Cooking");
                case READY -> html.append("Ready");
                case COLLECTED -> html.append("Collected");
                case CANCELLED -> html.append("Cancelled");
            }
            html.append("</span></div>");
            if (st == OrderStatus.PLACED) {
                int ahead = kitchen.getOrdersAhead(o);
                html.append("<div class='muted'>")
                    .append(ahead > 0 ? plural(ahead, "order") + " ahead of you" : "Next in line")
                    .append(" &middot; ready in ").append(formatWait(kitchen.estimateSecondsUntilReady(o)))
                    .append("</div><form method='POST' action='/order/cancel'>")
                    .append("<input type='hidden' name='orderId' value='").append(o.getId()).append("'>")
                    .append("<input type='hidden' name='back' value='/my-orders'>")
                    .append("<button class='btn btn-danger btn-sm' style='margin-top:6px;'>Cancel order</button></form>");
            } else if (st == OrderStatus.PREPARING) {
                html.append("<div class='muted'>")
                    .append(awaitingStaff
                            ? "Being packed. We'll tell you here when it's ready to collect."
                            : "Being cooked &middot; ready in " + formatWait(o.getRemainingPrepSeconds()))
                    .append("</div>");
            } else if (st == OrderStatus.READY) {
                html.append("<div class='collect'>Collect your order!</div>")
                    .append("<div class='muted'>Show order number #").append(o.getId()).append(" at the counter.</div>")
                    .append("<form method='POST' action='/order/collect'>")
                    .append("<input type='hidden' name='orderId' value='").append(o.getId()).append("'>")
                    .append("<input type='hidden' name='back' value='/my-orders'>")
                    .append("<button class='btn btn-primary btn-sm' style='margin-top:6px;'>I've collected it</button></form>");
            }
            html.append(" <a class='muted' href='/receipt?id=").append(o.getId()).append("' target='_top'>Receipt</a></div>");
        }
        if (shown == 0) {
            html.append("<div class='muted'>Orders you place from this browser show up here with your place in the queue and how many minutes until they're ready.</div>");
        }
        html.append("</body></html>");
        sendHtml(ex, 200, html.toString());
    }

    /**
     * Public pickup board: order numbers and first names only, with estimated minutes.
     */
    private void handlePublicBoard(HttpExchange ex) throws IOException {
        List<Order> preparing = new ArrayList<>();
        List<Order> ready = new ArrayList<>();
        for (Order o : kitchen.getSessionOrders()) {
            if (o.getStatus() == OrderStatus.PREPARING) {
                preparing.add(o);
            } else if (o.getStatus() == OrderStatus.READY) {
                ready.add(o);
            }
        }

        StringBuilder html = new StringBuilder(4096);
        html.append("<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>")
            .append("<meta http-equiv='refresh' content='2'>")
            .append("<style>").append(BASE_CSS)
            .append("body{background:#fff;padding:4px;}")
            .append("h2{margin:0 0 8px 0;font-size:18px;color:#1b365d;display:flex;justify-content:space-between;align-items:center;}")
            .append(".live{font-size:11px;color:#146c43;background:#e3f6e8;padding:2px 7px;border-radius:10px;}")
            .append(".sec{margin-bottom:9px;border:1px solid #c8cdd2;border-radius:6px;overflow:hidden;}")
            .append(".sec-h{padding:5px 9px;font-size:13px;font-weight:700;border-left:6px solid;}")
            .append(".h-prep{background:#d6e8ff;border-color:#4b7bb8;}.h-ready{background:#cff2d8;border-color:#3b9454;}")
            .append(".sec-b{max-height:120px;overflow-y:auto;padding:5px 7px;font-size:13px;}")
            .append(".card{padding:4px 7px;border:1px solid #dee2e6;border-radius:4px;margin-bottom:4px;background:#fff;}")
            .append(".tiles{display:flex;flex-wrap:wrap;gap:5px;}")
            .append(".tile{padding:5px 9px;border-radius:5px;background:#e3f6e8;color:#146c43;font-weight:700;font-size:14px;}")
            .append("</style></head><body>")
            .append("<h2>Pickup board <span class='live'>Live</span></h2>")
            .append("<div class='muted' style='margin-bottom:8px;'>").append(kitchen.getQueueLength())
            .append(" order(s) waiting in the queue</div>");

        html.append("<div class='sec'><div class='sec-h h-ready'>Ready for pickup (").append(ready.size())
            .append(")</div><div class='sec-b'>");
        if (ready.isEmpty()) {
            html.append("<div class='muted'>None yet</div>");
        } else {
            html.append("<div class='tiles'>");
            for (Order o : ready) {
                html.append("<span class='tile'>#").append(o.getId()).append(" ").append(esc(o.getDisplayName())).append("</span>");
            }
            html.append("</div>");
        }
        html.append("</div></div>");

        html.append("<div class='sec'><div class='sec-h h-prep'>Now cooking (").append(preparing.size())
            .append(")</div><div class='sec-b'>");
        if (preparing.isEmpty()) {
            html.append("<div class='muted'>Kitchen is idle</div>");
        } else {
            for (Order o : preparing) {
                html.append("<div class='card'>#").append(o.getId()).append(" ").append(esc(o.getDisplayName()))
                    .append(" <span class='muted'>&middot; ")
                    .append(o.isAwaitingStaff() ? "almost ready" : "ready in " + formatWait(o.getRemainingPrepSeconds()))
                    .append("</span></div>");
            }
        }
        html.append("</div></div></body></html>");
        sendHtml(ex, 200, html.toString());
    }

    // ---------- Staff Page ----------

    private void handleStaffHome(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        String errMsg;
        String infoMsg;
        synchronized (session) {
            errMsg = session.errorMessage;
            infoMsg = session.infoMessage;
            session.errorMessage = null;
            session.infoMessage = null;
        }

        StringBuilder html = new StringBuilder(12288);
        html.append("<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>")
            .append("<meta name='viewport' content='width=device-width, initial-scale=1.0'>")
            .append("<title>Canteen Rush — Staff</title>")
            .append("<style>").append(BASE_CSS)
            .append("body{padding:18px;}")
            .append(".shell{max-width:1280px;margin:0 auto;background:#fff;border:1px solid #c8cdd2;border-radius:10px;padding:18px;}")
            .append(".topbar{display:flex;justify-content:space-between;align-items:center;border-bottom:1px solid #c8cdd2;padding-bottom:12px;margin-bottom:16px;flex-wrap:wrap;gap:10px;}")
            .append(".topbar h1{margin:0;font-size:24px;color:#1b365d;}")
            .append(".actions{display:flex;gap:8px;flex-wrap:wrap;}.actions form{margin:0;}")
            .append(".tiles{display:grid;grid-template-columns:repeat(4,1fr);gap:10px;margin-bottom:16px;}")
            .append("@media(max-width:800px){.tiles{grid-template-columns:repeat(2,1fr);}.grid{grid-template-columns:1fr !important;}}")
            .append(".tile{border:1px solid #dee2e6;border-radius:8px;padding:10px 12px;}")
            .append(".tile .v{font-size:22px;font-weight:700;color:#1b365d;}.tile .l{font-size:12px;color:#6c757d;}")
            .append(".grid{display:grid;grid-template-columns:1fr 1.3fr;gap:16px;}")
            .append(".col{border:1px solid #c8cdd2;border-radius:8px;padding:14px;min-width:0;}")
            .append(".col h2{margin:0 0 10px 0;font-size:17px;color:#1b365d;}")
            .append("iframe{width:100%;height:640px;border:none;}")
            .append(".login{max-width:340px;margin:40px auto;}.login input{width:100%;padding:9px;border:1px solid #c8cdd2;border-radius:6px;font-size:15px;margin:6px 0;}")
            .append(".footer{margin-top:14px;font-size:12px;color:#6c757d;}")
            .append("</style></head><body><div class='shell'>");

        if (!isStaff(session)) {
            html.append("<div class='login'><h1 style='color:#1b365d;'>Staff sign-in</h1>");
            appendAlerts(html, errMsg, null);
            html.append("<form method='POST' action='/staff/login'><label for='pin'>Staff PIN</label>")
                .append("<input type='password' id='pin' name='pin' required autocomplete='current-password'>")
                .append("<button class='btn btn-primary btn-full'>Sign in</button></form>")
                .append("<p><a href='/'>Back to ordering</a></p></div></div></body></html>");
            sendHtml(ex, 200, html.toString());
            return;
        }

        html.append("<div class='topbar'><div><h1>Canteen Rush — Staff</h1>")
            .append("<div class='muted'>Kitchen controls, stock and sales</div></div><div class='actions'>")
            .append("<a class='btn btn-light' href='/'>Customer view</a>")
            .append("<form method='POST' action='/staff/restock'><button class='btn btn-slate'>Restock menu</button></form>")
            .append("<form method='POST' action='/staff/rush'><button class='btn btn-primary'>Simulate rush hour</button></form>");
        if (!staffPin.isEmpty()) {
            html.append("<form method='POST' action='/staff/logout'><button class='btn btn-light'>Sign out</button></form>");
        }
        html.append("</div></div>");

        if (staffPin.isEmpty()) {
            html.append("<div class='alert' style='background:#fff3cd;border:1px solid #ffe08a;color:#7a5600;'>")
                .append("Demo mode: this page is open to everyone. Set the STAFF_PIN environment variable to require a PIN.</div>");
        }
        appendAlerts(html, errMsg, infoMsg);

        int completed = kitchen.getHistoryLines().size();
        html.append("<div class='tiles'>")
            .append("<div class='tile'><div class='v'>").append(completed).append("</div><div class='l'>Completed orders (all time)</div></div>")
            .append("<div class='tile'><div class='v'>").append(money(kitchen.getTotalSales())).append("</div><div class='l'>Total sales (all time)</div></div>")
            .append("<div class='tile'><div class='v'>").append(kitchen.getQueueLength()).append("</div><div class='l'>Orders waiting for a cook</div></div>")
            .append("<div class='tile'><div class='v'>").append(formatAverage(kitchen.getAverageWaitSeconds()))
            .append("</div><div class='l'>Average wait since restart</div></div></div>");

        html.append("<div class='grid'><div>");

        // Stock table
        html.append("<div class='col' style='margin-bottom:16px;'><h2>Stock</h2><table><tr><th>Item</th><th>Category</th><th>Stock</th><th>Status</th></tr>");
        for (MenuItem m : kitchen.getMenu()) {
            int stock = m.getStock();
            html.append("<tr><td>").append(esc(m.getName())).append("</td><td>").append(esc(m.getCategory()))
                .append("</td><td>").append(stock).append(" / ").append(m.getDefaultStock()).append("</td><td>")
                .append(stock <= 0 ? "<span class='badge badge-out'>Sold out</span>"
                        : m.isLowStock() ? "<span class='badge badge-low'>Low</span>" : "<span class='badge badge-veg'>OK</span>")
                .append("</td></tr>");
        }
        html.append("</table></div>");

        // Best sellers
        html.append("<div class='col' style='margin-bottom:16px;'><h2>Best sellers since restart</h2>");
        Map<String, Integer> sales = kitchen.getItemSalesSinceStart();
        if (sales.isEmpty()) {
            html.append("<div class='muted'>No finished orders since the server started.</div>");
        } else {
            int max = sales.values().iterator().next();
            html.append("<table>");
            for (Map.Entry<String, Integer> e : sales.entrySet()) {
                html.append("<tr><td style='width:40%'>").append(esc(e.getKey())).append("</td><td style='width:15%'>")
                    .append(e.getValue()).append("</td><td><div class='bar'><span style='width:")
                    .append(e.getValue() * 100 / Math.max(1, max)).append("%'></span></div></td></tr>");
            }
            html.append("</table>");
        }
        html.append("</div>");

        html.append("<div class='col'><h2>Data</h2>")
            .append("<p><a class='btn btn-light' href='/staff/history.csv'>Download order history (CSV)</a></p>")
            .append("<div class='muted'>Runtime: Java ").append(esc(System.getProperty("java.version")))
            .append(" (com.sun.net.httpserver) &middot; ").append(kitchen.getCookCount()).append(" cook threads &middot; data folder: ")
            .append(esc(kitchen.getStorage().getHistoryFile().getParent()))
            .append("</div><div class='muted' style='margin-top:6px;'>Note: if the data folder is under /tmp on a serverless host, ")
            .append("history can be lost when the instance restarts.</div></div>");

        html.append("</div><div class='col' style='padding:10px;'>")
            .append("<iframe src='/staff/board' title='Kitchen board'></iframe></div></div>");

        html.append("</div></body></html>");
        sendHtml(ex, 200, html.toString());
    }

    /**
     * Full kitchen board for staff: every active order with items, cook and pickup controls.
     */
    private void handleStaffBoard(HttpExchange ex) throws IOException {
        SessionState session = getSession(ex);
        if (!isStaff(session)) {
            sendText(ex, 403, "Staff only.");
            return;
        }
        List<Order> placed = new ArrayList<>();
        List<Order> preparing = new ArrayList<>();
        List<Order> ready = new ArrayList<>();
        for (Order o : kitchen.getSessionOrders()) {
            switch (o.getStatus()) {
                case PLACED -> placed.add(o);
                case PREPARING -> preparing.add(o);
                case READY -> ready.add(o);
                default -> { }
            }
        }

        StringBuilder html = new StringBuilder(8192);
        html.append("<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>")
            .append("<meta http-equiv='refresh' content='2'>")
            .append("<style>").append(BASE_CSS)
            .append("body{background:#fff;padding:4px;}")
            .append("h2{margin:0 0 8px 0;font-size:17px;color:#1b365d;}")
            .append(".sec{margin-bottom:9px;border:1px solid #c8cdd2;border-radius:6px;overflow:hidden;}")
            .append(".sec-h{padding:5px 9px;font-size:13px;font-weight:700;border-left:6px solid;}")
            .append(".h-placed{background:#ffebc2;border-color:#b28735;}.h-prep{background:#d6e8ff;border-color:#4b7bb8;}.h-ready{background:#cff2d8;border-color:#3b9454;}")
            .append(".sec-b{max-height:150px;overflow-y:auto;padding:5px 7px;font-size:13px;}")
            .append(".card{padding:5px 8px;border:1px solid #dee2e6;border-radius:4px;margin-bottom:4px;display:flex;justify-content:space-between;gap:8px;align-items:center;}")
            .append(".card form{margin:0;}")
            .append(".card.done{border:2px solid #3b9454;background:#f1fbf3;}")
            .append(".flag{font-size:11px;font-weight:700;color:#146c43;}")
            .append(".hist{border:1px solid #c8cdd2;border-radius:6px;padding:7px;height:150px;overflow-y:auto;font-family:Consolas,monospace;font-size:11.5px;background:#fcfdff;white-space:pre;}")
            .append("</style></head><body><h2>Kitchen board <span class='muted'>(auto-refresh 2s)</span></h2>");

        html.append("<div class='sec'><div class='sec-h h-placed'>Queued (FIFO) (").append(placed.size()).append(")</div><div class='sec-b'>");
        if (placed.isEmpty()) {
            html.append("<div class='muted'>None</div>");
        }
        for (Order o : placed) {
            html.append("<div class='card'><div><b>#").append(o.getId()).append("</b> ").append(esc(o.getCustomerName()))
                .append("<div class='muted'>").append(esc(itemSummary(o))).append("</div></div>")
                .append("<form method='POST' action='/order/cancel' target='_top'><input type='hidden' name='orderId' value='")
                .append(o.getId()).append("'><input type='hidden' name='back' value='/staff'>")
                .append("<button class='btn btn-light btn-sm'>Cancel</button></form></div>");
        }
        html.append("</div></div>");

        html.append("<div class='sec'><div class='sec-h h-prep'>Cooking (").append(preparing.size()).append(")</div><div class='sec-b'>");
        if (preparing.isEmpty()) {
            html.append("<div class='muted'>None</div>");
        }
        for (Order o : preparing) {
            boolean done = o.isAwaitingStaff();
            html.append("<div class='card").append(done ? " done" : "").append("'><div><b>#").append(o.getId()).append("</b> ")
                .append(esc(o.getCustomerName()))
                .append(" <span class='muted'>&middot; ").append(esc(o.getAssignedCook())).append(" &middot; ")
                .append(done ? "</span><span class='flag'>Cooking time is up: press Ready when it's packed</span>"
                        : "about " + Math.max(1, KitchenManager.toMinutes(o.getRemainingPrepSeconds())) + " min left</span>")
                .append("<div class='muted'>").append(esc(itemSummary(o))).append("</div></div>")
                .append("<form method='POST' action='/order/ready'><input type='hidden' name='orderId' value='")
                .append(o.getId()).append("'><input type='hidden' name='back' value='/staff/board'>")
                .append("<button class='btn btn-primary btn-sm'>Ready for pickup</button></form></div>");
        }
        html.append("</div></div>");

        html.append("<div class='sec'><div class='sec-h h-ready'>Ready for pickup (").append(ready.size()).append(")</div><div class='sec-b'>");
        if (ready.isEmpty()) {
            html.append("<div class='muted'>None</div>");
        }
        for (Order o : ready) {
            html.append("<div class='card'><div><b>#").append(o.getId()).append("</b> ").append(esc(o.getCustomerName()))
                .append(" <span class='muted'>&middot; ").append(esc(o.getPaymentMethod().getLabel())).append(" &middot; ")
                .append(money(o.getTotal())).append("</span></div>")
                .append("<form method='POST' action='/order/collect'><input type='hidden' name='orderId' value='")
                .append(o.getId()).append("'><input type='hidden' name='back' value='/staff/board'>")
                .append("<button class='btn btn-primary btn-sm'>Mark collected</button></form></div>");
        }
        html.append("</div></div>")
            .append("<div class='muted' style='margin-bottom:8px;'>Ready orders are cleared automatically after ")
            .append(KitchenManager.AUTO_COLLECT_SECONDS / 60).append(" minutes.</div>");

        html.append("<div style='font-size:13px;font-weight:700;margin:6px 0 4px 0;'>Order history</div><div class='hist'>");
        List<String> hist = kitchen.getHistoryLines();
        if (hist.isEmpty()) {
            html.append("No completed orders yet.");
        } else {
            for (String line : hist) {
                html.append(esc(line)).append('\n');
            }
        }
        html.append("</div></body></html>");
        sendHtml(ex, 200, html.toString());
    }

    private static String formatAverage(double seconds) {
        if (seconds <= 0) {
            return "–";
        }
        return seconds < 60 ? String.format("%.0f s", seconds) : String.format("%.1f min", seconds / 60.0);
    }

    private static String itemSummary(Order o) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Orderable line : o.getItems()) {
            counts.merge(line.getDescription(), 1, Integer::sum);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(e.getValue()).append(" × ").append(e.getKey());
        }
        return sb.toString();
    }
}
