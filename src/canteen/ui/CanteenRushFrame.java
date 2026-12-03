package canteen.ui;

import canteen.exception.InvalidOrderException;
import canteen.exception.OutOfStockException;
import canteen.model.MenuItem;
import canteen.model.Order;
import canteen.model.Orderable;
import canteen.service.KitchenManager;
import canteen.service.OrderListener;

import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Main Java Swing GUI window for Canteen Rush.
 * Extends JFrame (Inheritance) and implements OrderListener (Observer Pattern).
 */
public class CanteenRushFrame extends JFrame implements OrderListener {
    private static final Color PRIMARY_BLUE = new Color(0x0B5ED7);
    private static final Color SECONDARY_SLATE = new Color(0x495057);
    private static final Color TEXT_DARK = new Color(0x2B2F32);
    private static final Color BORDER_GRAY = new Color(0xC8CDD2);
    private static final Color STATUS_BG = new Color(0xF4F6F8);
    private static final Font BODY_FONT = new Font("SansSerif", Font.PLAIN, 15);
    private static final Font BOLD_FONT = BODY_FONT.deriveFont(Font.BOLD);

    private final KitchenManager kitchen;
    private final List<Orderable> cart = new ArrayList<>();

    private final DefaultListModel<MenuItem> menuModel = new DefaultListModel<>();
    private final JList<MenuItem> menuList = new JList<>(menuModel);
    private final JCheckBox cheeseBox = new JCheckBox("Extra cheese (+AED 3.00)");
    private final JCheckBox largeBox = new JCheckBox("Large size (+AED 4.00)");
    private final JTextArea cartArea = new JTextArea(10, 22);
    private final JLabel totalLabel = new JLabel("Total: AED 0.00");
    private final JTextField nameField = new JTextField();

    private final DefaultListModel<String> placedModel = new DefaultListModel<>();
    private final DefaultListModel<String> preparingModel = new DefaultListModel<>();
    private final DefaultListModel<String> readyModel = new DefaultListModel<>();
    private final JList<String> preparingList = new JList<>(preparingModel);
    private final JTextArea historyArea = new JTextArea(6, 24);
    private final JLabel statusBarLabel = new JLabel();

    public CanteenRushFrame(KitchenManager kitchen) {
        super("Canteen Rush — Campus Canteen Order & Kitchen Simulator");
        this.kitchen = kitchen;
        this.kitchen.addOrderListener(this);

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                kitchen.shutdown();
            }
        });

        JPanel root = new JPanel(new BorderLayout(16, 12));
        root.setBackground(Color.WHITE);
        root.setBorder(new EmptyBorder(16, 16, 12, 16));

        root.add(buildTopBar(), BorderLayout.NORTH);

        JPanel columns = new JPanel(new GridLayout(1, 3, 16, 0));
        columns.setOpaque(false);
        columns.add(buildMenuPanel());
        columns.add(buildCartPanel());
        columns.add(buildBoardPanel());
        root.add(columns, BorderLayout.CENTER);
        root.add(buildStatusBar(), BorderLayout.SOUTH);

        setContentPane(root);
        setSize(1200, 780);
        setMinimumSize(new Dimension(980, 660));
        setLocationRelativeTo(null);

        refreshBoard();
    }

    private JPanel buildTopBar() {
        JPanel bar = new JPanel(new BorderLayout(12, 0));
        bar.setOpaque(false);
        bar.setBorder(new CompoundBorder(new MatteBorder(0, 0, 1, 0, BORDER_GRAY), new EmptyBorder(0, 0, 10, 0)));

        JPanel titles = new JPanel();
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        titles.setOpaque(false);
        JLabel title = new JLabel("Canteen Rush");
        title.setFont(BODY_FONT.deriveFont(Font.BOLD, 26f));
        title.setForeground(TEXT_DARK);
        JLabel subtitle = new JLabel("Multithreaded Campus Kitchen Simulator · File-Persisted Orders & Inventory");
        subtitle.setFont(BODY_FONT.deriveFont(13f));
        subtitle.setForeground(SECONDARY_SLATE);
        titles.add(title);
        titles.add(subtitle);
        bar.add(titles, BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        actions.setOpaque(false);

        JButton restockBtn = styledButton("Restock menu", SECONDARY_SLATE);
        restockBtn.addActionListener(e -> {
            kitchen.restockAll();
            menuList.repaint();
        });

        JButton rushBtn = styledButton("Rush hour", PRIMARY_BLUE);
        rushBtn.addActionListener(e -> handleRushHour());

        actions.add(restockBtn);
        actions.add(rushBtn);
        bar.add(actions, BorderLayout.EAST);
        return bar;
    }

    private JPanel buildMenuPanel() {
        JPanel panel = buildColumn("Menu (Sorted by Category)");
        for (MenuItem item : kitchen.getMenu()) {
            menuModel.addElement(item);
        }

        menuList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        menuList.setFixedCellHeight(68);
        menuList.setCellRenderer((list, item, idx, sel, focus) -> {
            boolean out = item.getStock() <= 0;
            String stockHtml = out
                    ? "<font color='#C62828'><b>0 Out of stock</b></font>"
                    : "stock <b>" + item.getStock() + "</b>";
            String subColor = sel && !out ? "#E7F1FF" : "#5C646B";
            JLabel label = new JLabel("<html><b>" + item.getName() + "</b> "
                    + "<span style='color:" + subColor + ";font-size:11px;'>[" + item.getCategory() + "]</span><br>"
                    + "AED " + String.format("%.2f", item.getBasePrice())
                    + " · ~" + item.getPrepMinutes() + " min · " + stockHtml
                    + "<br><span style='color:" + subColor + ";font-size:11px;'>" + item.getPrepNote() + "</span></html>");
            label.setFont(BODY_FONT);
            label.setOpaque(true);
            label.setBorder(new CompoundBorder(new MatteBorder(0, 0, 1, 0, BORDER_GRAY), new EmptyBorder(4, 8, 4, 8)));
            label.setBackground(sel && !out ? PRIMARY_BLUE : Color.WHITE);
            label.setForeground(out ? Color.GRAY : sel ? Color.WHITE : TEXT_DARK);
            return label;
        });

        menuList.addListSelectionListener(e -> {
            MenuItem selected = menuList.getSelectedValue();
            if (!e.getValueIsAdjusting() && selected != null && selected.getStock() <= 0) {
                menuList.clearSelection();
                showError("Out of stock", selected.getName() + " is sold out. Click 'Restock menu' to replenish.");
            }
        });

        JScrollPane scrollPane = new JScrollPane(menuList);
        scrollPane.setBorder(new LineBorder(BORDER_GRAY));
        scrollPane.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(scrollPane);
        panel.add(Box.createVerticalStrut(10));

        JLabel addOnHeader = new JLabel("Optional Add-Ons (Decorator Pattern):");
        addOnHeader.setFont(BOLD_FONT.deriveFont(13f));
        addOnHeader.setForeground(SECONDARY_SLATE);
        addOnHeader.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(addOnHeader);
        panel.add(Box.createVerticalStrut(4));

        for (JCheckBox cb : new JCheckBox[]{cheeseBox, largeBox}) {
            cb.setFont(BODY_FONT);
            cb.setOpaque(false);
            cb.setAlignmentX(LEFT_ALIGNMENT);
            panel.add(cb);
        }
        panel.add(Box.createVerticalStrut(10));

        JButton addBtn = styledButton("Add to cart", PRIMARY_BLUE);
        addBtn.addActionListener(e -> handleAddToCart());
        panel.add(addBtn);
        return panel;
    }

    private JPanel buildCartPanel() {
        JPanel panel = buildColumn("Customer Cart");

        cartArea.setEditable(false);
        cartArea.setFont(BODY_FONT);
        cartArea.setLineWrap(true);
        cartArea.setWrapStyleWord(true);
        JScrollPane scrollPane = new JScrollPane(cartArea);
        scrollPane.setBorder(new LineBorder(BORDER_GRAY));
        scrollPane.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(scrollPane);
        panel.add(Box.createVerticalStrut(8));

        totalLabel.setFont(BOLD_FONT.deriveFont(17f));
        totalLabel.setForeground(TEXT_DARK);
        totalLabel.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(totalLabel);
        panel.add(Box.createVerticalStrut(14));

        JLabel nameLabel = new JLabel("Customer name");
        nameLabel.setFont(BODY_FONT);
        nameLabel.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(nameLabel);
        panel.add(Box.createVerticalStrut(4));

        nameField.setFont(BODY_FONT);
        nameField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        nameField.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(nameField);
        panel.add(Box.createVerticalStrut(10));

        JButton placeBtn = styledButton("Place order", PRIMARY_BLUE);
        placeBtn.addActionListener(e -> handlePlaceOrder());
        panel.add(placeBtn);
        panel.add(Box.createVerticalStrut(8));

        JButton clearBtn = styledButton("Clear cart", SECONDARY_SLATE);
        clearBtn.addActionListener(e -> {
            cart.clear();
            refreshCart();
        });
        panel.add(clearBtn);
        panel.add(Box.createVerticalGlue());
        return panel;
    }

    private JPanel buildBoardPanel() {
        JPanel panel = buildColumn("Live Kitchen Board");
        panel.add(buildBoardSection("Placed (FIFO Queue)", new Color(0xFFEBC2), new JList<>(placedModel)));
        panel.add(buildBoardSection("Preparing (3 Cook Threads)", new Color(0xD6E8FF), preparingList));
        JButton readyBtn = styledButton("Mark selected order ready", new Color(0x146C43));
        readyBtn.addActionListener(e -> handleMarkReady());
        panel.add(readyBtn);
        panel.add(Box.createVerticalStrut(8));
        panel.add(buildBoardSection("Ready for Pickup", new Color(0xCFF2D8), new JList<>(readyModel)));

        JLabel historyHeader = new JLabel("Order History (Persisted to CSV)");
        historyHeader.setFont(BOLD_FONT.deriveFont(14f));
        historyHeader.setForeground(TEXT_DARK);
        historyHeader.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(historyHeader);
        panel.add(Box.createVerticalStrut(4));

        historyArea.setEditable(false);
        historyArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane scrollPane = new JScrollPane(historyArea);
        scrollPane.setBorder(new LineBorder(BORDER_GRAY));
        scrollPane.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(scrollPane);
        return panel;
    }

    private JPanel buildBoardSection(String title, Color tint, JList<String> list) {
        JPanel section = new JPanel(new BorderLayout());
        section.setOpaque(false);
        section.setAlignmentX(LEFT_ALIGNMENT);
        section.setBorder(new EmptyBorder(0, 0, 8, 0));

        JLabel header = new JLabel(title);
        header.setFont(BOLD_FONT.deriveFont(14f));
        header.setOpaque(true);
        header.setBackground(tint);
        header.setForeground(TEXT_DARK);
        header.setBorder(new CompoundBorder(
                new MatteBorder(0, 6, 0, 0, tint.darker().darker()),
                new EmptyBorder(4, 8, 4, 8)));
        section.add(header, BorderLayout.NORTH);

        list.setFont(BODY_FONT.deriveFont(14f));
        list.setCellRenderer((l, val, i, sel, focus) -> {
            JLabel cell = new JLabel(val);
            cell.setFont(BODY_FONT.deriveFont(14f));
            cell.setBorder(new CompoundBorder(
                    new EmptyBorder(2, 0, 2, 0),
                    new CompoundBorder(new LineBorder(BORDER_GRAY), new EmptyBorder(4, 8, 4, 8))));
            return cell;
        });

        JScrollPane sp = new JScrollPane(list);
        sp.setBorder(new LineBorder(BORDER_GRAY));
        sp.setPreferredSize(new Dimension(300, 108));
        section.add(sp, BorderLayout.CENTER);
        return section;
    }

    private JPanel buildStatusBar() {
        JPanel status = new JPanel(new BorderLayout());
        status.setBackground(STATUS_BG);
        status.setBorder(new CompoundBorder(new LineBorder(BORDER_GRAY), new EmptyBorder(6, 10, 6, 10)));
        statusBarLabel.setFont(BODY_FONT.deriveFont(13f));
        statusBarLabel.setForeground(SECONDARY_SLATE);
        status.add(statusBarLabel, BorderLayout.WEST);
        return status;
    }

    private JPanel buildColumn(String title) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBackground(Color.WHITE);
        p.setBorder(new CompoundBorder(new LineBorder(BORDER_GRAY), new EmptyBorder(14, 14, 14, 14)));
        JLabel header = new JLabel(title);
        header.setFont(BODY_FONT.deriveFont(Font.BOLD, 19f));
        header.setForeground(TEXT_DARK);
        header.setAlignmentX(LEFT_ALIGNMENT);
        p.add(header);
        p.add(Box.createVerticalStrut(8));
        return p;
    }

    private JButton styledButton(String text, Color baseColor) {
        JButton btn = new JButton(text);
        btn.setFont(BOLD_FONT);
        btn.setBackground(baseColor);
        btn.setForeground(Color.WHITE);
        btn.setFocusPainted(false);
        btn.setOpaque(true);
        btn.setBorderPainted(false);
        btn.setAlignmentX(LEFT_ALIGNMENT);
        btn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.getModel().addChangeListener(e ->
                btn.setBackground(btn.getModel().isRollover() ? baseColor.darker() : baseColor));
        return btn;
    }

    // ---------- Action Handlers ----------

    private int countInCart(MenuItem target) {
        int count = 0;
        for (Orderable line : cart) {
            if (line.getBaseItem() == target) {
                count++;
            }
        }
        return count;
    }

    private void handleAddToCart() {
        MenuItem selected = menuList.getSelectedValue();
        try {
            Orderable line = kitchen.createOrderLine(
                    selected, cheeseBox.isSelected(), largeBox.isSelected(), countInCart(selected));
            cart.add(line);
            cheeseBox.setSelected(false);
            largeBox.setSelected(false);
            refreshCart();
        } catch (InvalidOrderException ex) {
            showError("Invalid selection", ex.getMessage());
        } catch (OutOfStockException ex) {
            showError("Out of stock", ex.getMessage());
        }
    }

    private void handlePlaceOrder() {
        try {
            KitchenManager.PlacedOrderResult result = kitchen.placeOrder(nameField.getText(), cart);
            cart.clear();
            nameField.setText("");
            refreshCart();
            menuList.repaint();
            showReceiptDialog(result);
        } catch (InvalidOrderException ex) {
            showError("Invalid order", ex.getMessage());
        } catch (OutOfStockException ex) {
            showError("Out of stock", ex.getMessage());
        }
    }

    private void handleRushHour() {
        try {
            kitchen.simulateRushHour();
            menuList.repaint();
        } catch (OutOfStockException ex) {
            showError("Out of stock", ex.getMessage() + " Click 'Restock menu' to replenish.");
        }
    }

    /** Staff confirms the selected cooking order is ready; customers then see it as ready for pickup. */
    private void handleMarkReady() {
        String selected = preparingList.getSelectedValue();
        if (selected == null) {
            showError("No order selected", "Select an order in the Preparing list first.");
            return;
        }
        try {
            int orderId = Integer.parseInt(selected.substring(1, selected.indexOf(' ')));
            kitchen.markReady(orderId);
        } catch (InvalidOrderException ex) {
            showError("Can't mark ready", ex.getMessage());
        } catch (RuntimeException ex) {
            showError("Can't mark ready", "Could not read the selected order number.");
        }
    }

    // ---------- Observer Callback & UI Refresh ----------

    @Override
    public void onKitchenStateChanged() {
        SwingUtilities.invokeLater(this::refreshBoard);
    }

    private void refreshCart() {
        StringBuilder sb = new StringBuilder();
        double total = 0.0;
        for (Orderable line : cart) {
            sb.append(line).append('\n');
            total += line.getPrice();
        }
        cartArea.setText(sb.toString());
        totalLabel.setText(String.format("Total: AED %.2f", total));
    }

    private void refreshBoard() {
        placedModel.clear();
        preparingModel.clear();
        readyModel.clear();
        for (Order o : kitchen.getSessionOrders()) {
            switch (o.getStatus()) {
                case PLACED -> placedModel.addElement("#" + o.getId() + " " + o.getCustomerName());
                case PREPARING -> preparingModel.addElement("#" + o.getId() + " " + o.getCustomerName() + " — " + o.getAssignedCook()
                        + (o.isAwaitingStaff() ? " (cooked, mark ready)" : ""));
                case READY -> readyModel.addElement("#" + o.getId() + " " + o.getCustomerName());
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String row : kitchen.getHistoryLines()) {
            sb.append(row).append('\n');
        }
        historyArea.setText(sb.toString());
        historyArea.setCaretPosition(0);
        menuList.repaint();

        statusBarLabel.setText(String.format(
                "Active Cooks: %d   |   Completed Orders: %d   |   Total Sales: AED %.2f   |   History File: %s",
                kitchen.getCookCount(),
                kitchen.getHistoryLines().size(),
                kitchen.getTotalSales(),
                kitchen.getStorage().getHistoryFile().getPath()));
    }

    // ---------- Dialogs ----------

    private void showError(String title, String message) {
        JOptionPane.showMessageDialog(this, message, title, JOptionPane.ERROR_MESSAGE);
    }

    private void showReceiptDialog(KitchenManager.PlacedOrderResult result) {
        StringBuilder sb = new StringBuilder(result.getOrder().formatReceipt());
        if (result.getReceiptFile() != null) {
            sb.append("\nSaved to: ").append(result.getReceiptFile().getPath());
        }
        JTextArea ta = new JTextArea(sb.toString());
        ta.setEditable(false);
        ta.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
        JOptionPane.showOptionDialog(this, ta, "Order Receipt", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new Object[]{"Close"}, "Close");
    }

    // ---------- Programmatic accessors for automated demo/screenshot capture ----------
    public JList<MenuItem> getMenuList() { return menuList; }
    public JCheckBox getCheeseBox() { return cheeseBox; }
    public JCheckBox getLargeBox() { return largeBox; }
    public JTextField getNameField() { return nameField; }
    public void triggerAddToCart() { handleAddToCart(); }
    public KitchenManager.PlacedOrderResult triggerPlaceOrderSilent()
            throws InvalidOrderException, OutOfStockException {
        KitchenManager.PlacedOrderResult res = kitchen.placeOrder(nameField.getText(), cart);
        cart.clear();
        nameField.setText("");
        refreshCart();
        menuList.repaint();
        return res;
    }
    public void triggerRushHour() { handleRushHour(); }
}
