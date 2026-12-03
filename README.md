# Canteen Rush

**A campus canteen ordering system with a simulated kitchen, built in Java.**

Students order food from a web page and see how many minutes their order will take. Three cook threads work through the queue, and canteen staff confirm each order when it is packed, which tells the student to come and collect it.

**Live demo:** https://canteen-rush-nine.vercel.app &nbsp;·&nbsp; **Team repository:** [Rifvik/canteen-rush](https://github.com/Rifvik/canteen-rush)

- Built with Java 21 and the JDK's own libraries, no frameworks or external JARs
- Two front ends on one kitchen: a **web app** (JDK `HttpServer`) and a **Swing desktop app**
- Object-oriented programming course project, BITS Pilani Dubai Campus

---

## How an order works

1. **Order.** The student picks dishes, quantities and add-ons, enters a name and chooses how to pay at pickup. Before ordering, the cart shows *"If you order now: ready in about N min"*.
2. **Wait in the queue.** *My orders* shows how many orders are ahead and the estimated wait. The order can still be cancelled at this stage, and its stock goes back on the menu.
3. **Cooking.** The first free cook (of three) takes the order and cooks it for as long as its slowest dish takes. When that time is up the cook moves to the next order, and staff see the order highlighted on their board.
4. **Ready for pickup.** Staff press **Ready for pickup** when the order is packed. Only then does the student's page say **"Collect your order!"**, and the pickup board shows the order number.
5. **Collected.** The student presses *I've collected it* and can download a receipt. Ready orders that nobody collects are cleared after 15 minutes.

### How the wait is estimated

The estimate replays the queue against the three cooks: each order ahead goes to whichever cook is free first and takes as long as its slowest dish. The result depends on **how many orders are ahead** and **what was ordered**, and is shown rounded up to whole minutes. For example, a burger and an iced tea in an empty kitchen shows "about 8 min", because the burger takes 8 minutes and the tea is made alongside it.

---

## Menu

| Item | Type | Price (AED) | Prep time | Add-ons |
| --- | --- | --- | --- | --- |
| Chicken Burger | Food · non-veg | 18.00 | 8 min | Extra cheese +3.00 |
| Veg Burger | Food · veg | 15.00 | 7 min | Extra cheese +3.00 |
| Paneer Wrap | Food · veg | 16.00 | 6 min | Extra cheese +3.00 |
| Iced Tea | Beverage | 8.00 | 2 min | Large +4.00 |
| Mango Smoothie | Beverage | 12.00 | 3 min | Large +4.00 |
| Chocolate Brownie | Dessert | 10.00 | 3 min | – |

**Combo deal:** every Food + Beverage pair in an order takes AED 3.00 off. Payment is cash, card or campus wallet, paid at pickup.

---

## Pages of the web app

| Page | Who uses it | What it does |
| --- | --- | --- |
| `/` | Students | Menu with veg filter, stock labels and prep times; cart with quantities, combo discount and the wait estimate before ordering |
| `/my-orders` | Students | Each browser's own orders: orders ahead, minutes left, cancel, "Collect your order!", receipt download |
| `/board` | Pickup screen | Order numbers and first names only, with minutes left and orders ready to collect |
| `/staff` | Canteen staff | Kitchen board with **Ready for pickup** and **Mark collected**, stock table, restock, rush-hour test, best sellers, average wait, order history CSV |

The staff page is open in demo mode. Set the `STAFF_PIN` environment variable to require a PIN.

The **desktop app** (`canteen.ui.CanteenRushApp`) runs the same kitchen in a three-column Swing window, with a *Mark selected order ready* button for staff.

---

## Course & Team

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

## OOP concepts and design patterns

| Concept / Pattern | Where it is used |
| --- | --- |
| **Abstraction & Inheritance** | Abstract `MenuItem` extended by `FoodItem`, `BeverageItem`, `DessertItem`; `InvalidOrderException` and `OutOfStockException` extend `CanteenException`; `CanteenRushFrame extends JFrame`. |
| **Interfaces & Polymorphism** | `Preparable`, `Comparable<MenuItem>`, `Orderable`, `OrderListener`, `Runnable`, plus Swing listeners. |
| **Decorator Pattern** | `Orderable` / `AddOnDecorator` with `ExtraCheeseDecorator` and `LargeSizeDecorator`. Each item type declares which add-ons apply, so cheese on iced tea is rejected. |
| **Observer Pattern** | `KitchenManager` notifies `OrderListener`s on every status change (moved onto the Swing EDT with `SwingUtilities.invokeLater`). |
| **Enum State Machine** | `OrderStatus`: `PLACED → PREPARING → READY → COLLECTED`, or `PLACED → CANCELLED`. |
| **Multithreading & Synchronization** | Three daemon `CookWorker` threads on a FIFO `LinkedBlockingQueue`; `synchronized` stock updates; `wait` / `notifyAll` so the staff *Ready* press frees the cook; `volatile`, `AtomicInteger`, `CopyOnWriteArrayList`; a scheduled thread for the 15-minute clean-up. |
| **Exception Handling** | Custom checked exceptions guard input and keep `stock >= 0`; `InterruptedException` in the cooks; `try-with-resources` for file I/O. |
| **Defensive Copying** | `Order` keeps `Collections.unmodifiableList(new ArrayList<>(items))`, so clearing the cart never changes a placed order. |
| **File Handling (`java.io`)** | `FileStorageManager` writes `data/order_history.csv` and `data/inventory.csv`, reloads them on start-up, and exports receipts to `data/receipts/`. |

---

## Project structure

```text
canteen-rush/
├── Dockerfile.vercel                   # Builds and runs the web app on Vercel
├── README.md
├── src/canteen/
│   ├── exception/                      # CanteenException, InvalidOrderException, OutOfStockException
│   ├── model/
│   │   ├── MenuItem.java               # Abstract menu item (Preparable, Comparable)
│   │   ├── FoodItem / BeverageItem / DessertItem.java
│   │   ├── Orderable, BaseOrderLine, AddOnDecorator.java
│   │   ├── ExtraCheeseDecorator, LargeSizeDecorator.java
│   │   ├── Order.java                  # Items, totals, timings, status
│   │   ├── OrderStatus.java            # PLACED / PREPARING / READY / COLLECTED / CANCELLED
│   │   ├── ComboDeal.java, PaymentMethod.java
│   ├── service/
│   │   ├── KitchenManager.java         # Cook threads, queue, stock, wait estimates, Ready step
│   │   ├── FileStorageManager.java     # CSV history, inventory and receipts
│   │   └── OrderListener.java          # Observer interface
│   ├── ui/                             # Swing desktop app (CanteenRushApp, CanteenRushFrame)
│   └── web/CanteenWebServer.java       # Web app on the JDK's built-in HTTP server
└── test/canteen/CanteenRushTests.java  # 40 automated tests, plain Java
```

---

## Running it locally

Needs **JDK 17 or newer** (tested on JDK 21).

**Compile** (Windows PowerShell):
```powershell
$files = Get-ChildItem -Recurse -Filter *.java src | ForEach-Object { $_.FullName }
javac -encoding UTF-8 -d out $files
```
macOS / Linux: `javac -encoding UTF-8 -d out $(find src -name "*.java")`

**Web app** — then open http://localhost:8080:
```powershell
$env:PORT = "8080"
java -cp out canteen.web.CanteenWebServer
```
macOS / Linux: `PORT=8080 java -cp out canteen.web.CanteenWebServer`

**Desktop app:**
```powershell
java -cp out canteen.ui.CanteenRushApp
```

**Tests** — no JUnit needed; they finish in under 10 seconds and exit with status 1 if any fail:
```powershell
$files = Get-ChildItem -Recurse -Filter *.java src, test | ForEach-Object { $_.FullName }
javac -encoding UTF-8 -d out $files
java -cp out canteen.CanteenRushTests
```
macOS / Linux: `javac -encoding UTF-8 -d out $(find src test -name "*.java") && java -cp out canteen.CanteenRushTests`

They cover prices and combos, stock safety with 30 customers ordering at once, the cook threads, the staff *Ready* step, the minute estimates, saving and reloading data, and the web app end to end (sessions, staff PIN, receipts, input checks).

---

## Deployment

The live demo runs on Vercel as a container built from [`Dockerfile.vercel`](Dockerfile.vercel): it compiles `src/` with `eclipse-temurin:21-jdk-alpine` and runs on `eclipse-temurin:21-jre-alpine`, listening on `$PORT`. Every push to `main` deploys automatically.

Vercel stops idle containers, so the demo's data (kept in `/tmp/canteen-data`) resets after a while. Run it locally to keep order history, stock and receipts in `data/`.
