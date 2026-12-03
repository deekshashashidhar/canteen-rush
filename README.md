# Canteen Rush — Campus Canteen Order & Kitchen Simulator

> **Live Web Demo (100% Pure Java on Vercel):** **https://canteen-rush-mocha.vercel.app**

A modular, multithreaded campus canteen order and kitchen simulator built **100% in Java (JDK 21)** with **zero JavaScript** and **zero external JAR dependencies**. Ships with both a **Java Swing desktop GUI** for local demos and a **pure-Java HTTP web server** (`com.sun.net.httpserver.HttpServer`) deployed as an OCI container on Vercel.

---

## Course & Team Details

- **Institution:** Birla Institute of Technology & Science, Pilani — Dubai Campus
- **Course:** CSF213 / ECOM F213 / MAC F212 — Object Oriented Programming (First Semester 2026–27)
- **Instructor-in-Charge:** Prof. Rajendra Shivaji Patil
- **Team Name:** No Clue (Group 70)

| Team Member | Roll Number (BITS ID) |
| --- | --- |
| **Ritvik Raj Pamidi** | `2025ACPS0842U` |
| **Deeksha Shashidhar** | `2025ACPS0583U` |
| **Komatireddy Shriansh Reddy** | `2025ACPS0542U` |

---

## Key Features

- **Categorized & Sorted Menu:** Concrete subclasses (`FoodItem`, `BeverageItem`, `DessertItem`) extend abstract `MenuItem` and implement `Preparable` and `Comparable<MenuItem>`, sorted automatically by category with live stock counts and prep-station notes.
- **Dynamic Add-On Customization (Decorator Pattern):** Wrap menu items at runtime with `ExtraCheeseDecorator` (+AED 3.00, food only) and/or `LargeSizeDecorator` (+AED 4.00, drinks only). Each `MenuItem` subclass declares which add-ons apply, so nonsense combinations such as cheese on iced tea are rejected.
- **Multithreaded Kitchen Simulation:** Three concurrent daemon cook threads (`Cook 1`, `Cook 2`, `Cook 3`) pull orders FIFO from a shared `LinkedBlockingQueue<Order>`, moving each order through `PLACED -> PREPARING -> READY -> COLLECTED` (or `PLACED -> CANCELLED`) based on the longest item preparation time. Ready orders nobody collects are cleared after 2 minutes by a scheduled housekeeping thread.
- **Combo Deal & Payment Choice:** Every Food + Beverage pair in an order earns AED 3.00 off (`ComboDeal`), and customers pick how they will pay at pickup (`PaymentMethod`: cash, card or campus wallet). Both appear on the receipt.
- **Rush Hour & Restock Controls:** Trigger a 10-order randomized burst to stress-test synchronization and concurrency, or reset all menu inventory to default levels in one click.
- **Custom Checked Exception Handling:** Domain exceptions (`CanteenException`, `InvalidOrderException`, `OutOfStockException`) enforce input preconditions and protect the `stock >= 0` class invariant atomically.
- **Persistent File Handling (`java.io`):**
  - Appends completed orders to `data/order_history.csv` and reloads historical orders, next Order ID, and cumulative sales on startup.
  - Persists and restores live menu stock via `data/inventory.csv`.
  - Exports formatted itemized customer receipts to `data/receipts/receipt_<id>.txt`.
- **Dual Interface (100% Pure Java):**
  - **Desktop GUI (`canteen.ui.CanteenRushApp`):** 3-column Java Swing interface with live Observer updates and receipt popups.
  - **Live Web App (`canteen.web.CanteenWebServer`):** Built strictly with JDK's `com.sun.net.httpserver.HttpServer`, HTML forms, and auto-refreshing pure-HTML iframes (zero JavaScript):
    - **Customer page (`/`):** order several items at once with a quantity per item, per-item add-ons, veg / non-veg tags and a vegetarian filter, low-stock and sold-out labels, a cart with − / + / Remove per row, combo discount, name validation and payment choice.
    - **My orders (`/my-orders`):** each browser sees its own orders with queue position, estimated wait (replays the FIFO queue against the cooks' workload), cooking progress, *Cancel* while still queued (stock is returned), *I've collected it*, and a receipt download.
    - **Pickup board (`/board`):** order numbers and first names only, with cooking progress.
    - **Staff page (`/staff`):** restock, rush-hour simulation, stock table, best sellers, average wait, order history CSV download, and a full kitchen board with *Mark collected*. Set the `STAFF_PIN` environment variable to require a PIN; without it the page runs in open demo mode.

---

## OOP Concepts & Design Patterns Mapped

| Concept / Pattern | Implementation in Canteen Rush |
| --- | --- |
| **Abstraction & Inheritance** | Abstract `MenuItem` extended by `FoodItem`, `BeverageItem`, `DessertItem`; `CanteenRushFrame extends JFrame`; `InvalidOrderException` & `OutOfStockException` extend `CanteenException`. |
| **Interfaces & Polymorphism** | `Preparable`, `Comparable<MenuItem>`, `Orderable`, `OrderListener`, `Runnable`, plus Swing listeners (`ActionListener`, `ListSelectionListener`, `ChangeListener`). |
| **Decorator Pattern** | Custom `Orderable` / `AddOnDecorator` (`ExtraCheeseDecorator`, `LargeSizeDecorator`) for meal add-ons; Swing `JScrollPane` and `CompoundBorder` for GUI decoration. |
| **Observer Pattern** | Custom `OrderListener` notified by `KitchenManager` (marshaled onto the Swing EDT via `SwingUtilities.invokeLater`); Swing Delegation Event Model & `DefaultListModel`. |
| **Composite Pattern** | Nested Swing `JPanel` containers composing leaf components (`JLabel`, `JButton`, `JCheckBox`, `JTextField`). |
| **Strategy Pattern** | Interchangeable Swing Layout Managers (`BorderLayout`, `GridLayout`, `BoxLayout`, `FlowLayout`) and custom `ListCellRenderer`s. |
| **Exception Handling** | Custom checked exception hierarchy (`try-catch` in UI/web handlers), `InterruptedException` in `CookWorker`, and `try-with-resources` `IOException` handling in `FileStorageManager`. |
| **Multithreading & Synchronization** | 3 daemon `CookWorker` threads, FIFO `BlockingQueue`, `synchronized (inventoryLock)`, `volatile` fields, `AtomicInteger`, and `CopyOnWriteArrayList`. |
| **Defensive Copying** | `Order` stores `Collections.unmodifiableList(new ArrayList<>(items))` so clearing the cart never mutates submitted orders. |
| **File Handling (`java.io`)** | `BufferedReader`, `BufferedWriter`, `FileReader`, `FileWriter`, and `File` managing CSV logs, inventory snapshots, and `.txt` receipts. |

---

## Project Structure

```text
canteen-rush/
├── Dockerfile.vercel                 # Multi-stage Java 21 OCI container for Vercel
├── .vercelignore
├── README.md
└── src/canteen/
    ├── exception/
    │   ├── CanteenException.java        # Base checked domain exception
    │   ├── InvalidOrderException.java   # Validation precondition violation
    │   └── OutOfStockException.java     # Inventory invariant violation
    ├── model/
    │   ├── Preparable.java              # Interface for kitchen items
    │   ├── MenuItem.java                # Abstract base class (Preparable, Comparable)
    │   ├── FoodItem.java                # Concrete subclass (Food)
    │   ├── BeverageItem.java            # Concrete subclass (Beverage)
    │   ├── DessertItem.java             # Concrete subclass (Dessert)
    │   ├── Orderable.java               # Decorator Component interface
    │   ├── BaseOrderLine.java           # Decorator Concrete Component
    │   ├── AddOnDecorator.java          # Abstract Decorator
    │   ├── ExtraCheeseDecorator.java    # Concrete Decorator (+AED 3.00)
    │   ├── LargeSizeDecorator.java      # Concrete Decorator (+AED 4.00)
    │   ├── OrderStatus.java             # Enum state machine (PLACED/PREPARING/READY/COLLECTED/CANCELLED)
    │   ├── PaymentMethod.java           # Enum: cash, card, campus wallet
    │   ├── ComboDeal.java               # Food + Beverage combo discount rule
    │   └── Order.java                   # Order aggregate with defensive list copy, timings, totals
    ├── service/
    │   ├── OrderListener.java           # Custom Observer interface
    │   ├── FileStorageManager.java      # CSV & receipt File I/O persistence
    │   └── KitchenManager.java          # 3 cook threads, BlockingQueue, sync, Subject
    ├── ui/
    │   ├── CanteenRushFrame.java        # Swing JFrame GUI
    │   └── CanteenRushApp.java          # Desktop Swing entry point
    └── web/
        └── CanteenWebServer.java        # 100% Pure Java HTTP server (Vercel web app)
```

---

## Requirements

- **JDK 17+** (tested on **JDK 21**)

## How to Compile & Run Locally

### 1. Desktop Java Swing GUI (Recommended for Local Demo)

**Windows PowerShell:**
```powershell
$files = Get-ChildItem -Recurse -Filter *.java src | ForEach-Object { $_.FullName }
javac -d out $files
java -cp out canteen.ui.CanteenRushApp
```

**macOS / Linux:**
```bash
javac -d out $(find src -name "*.java")
java -cp out canteen.ui.CanteenRushApp
```

### 2. Pure-Java Web Server Locally

**Windows PowerShell:**
```powershell
$env:PORT = "8080"
java -cp out canteen.web.CanteenWebServer
# Open http://localhost:8080
```

**macOS / Linux:**
```bash
PORT=8080 java -cp out canteen.web.CanteenWebServer
# Open http://localhost:8080
```

To protect the staff page (`/staff`), also set `STAFF_PIN` (for example `$env:STAFF_PIN = "4321"` in PowerShell or `STAFF_PIN=4321` on macOS / Linux). On Vercel, add it as an environment variable in the project settings.

---

## Live Deployment (Vercel Container)

- **Production URL:** https://canteen-rush-mocha.vercel.app
- **Container Configuration:** Deployed via [`Dockerfile.vercel`](Dockerfile.vercel) using `eclipse-temurin:21-jdk-alpine` (build) and `eclipse-temurin:21-jre-alpine` (runtime), listening on `$PORT` (default `80`).
- **Note on Cloud Persistence:** On Vercel's serverless container runtime, instances scale to zero after inactivity, so `/tmp/canteen-data` resets on cold starts; running locally persists `data/order_history.csv`, `data/inventory.csv`, and `data/receipts/` permanently on disk.
