package com.lanmanager.client;

import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import javax.swing.*;

/** Điều khiển các thành phần Swing của phiên test trên luồng giao diện. */
final class SwingBot {
  static <T> T ui(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeLater(task);
    return task.get(5, TimeUnit.SECONDS);
  }

  static void ui(Runnable action) throws Exception {
    ui(
        () -> {
          action.run();
          return null;
        });
  }

  static <T> T await(String description, Callable<T> probe) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    do {
      T value = probe.call();
      if (value != null) return value;
      Thread.sleep(50);
    } while (System.nanoTime() < deadline);
    var windows =
        ui(
            () ->
                Arrays.stream(Window.getWindows())
                    .filter(Window::isShowing)
                    .map(
                        window ->
                            window instanceof JDialog dialog
                                ? dialog.getTitle()
                                    + ": "
                                    + visible(dialog, JOptionPane.class).stream()
                                        .map(pane -> String.valueOf(pane.getMessage()))
                                        .toList()
                                : window.getClass().getSimpleName())
                    .toList());
    throw new AssertionError("Không thấy " + description + ". Cửa sổ đang mở: " + windows);
  }

  static <T extends Component> List<T> visible(Container root, Class<T> type) {
    List<T> found = new ArrayList<>();
    for (Component child : root.getComponents()) {
      if (!child.isShowing()) continue;
      if (type.isInstance(child)) found.add(type.cast(child));
      if (child instanceof Container container) found.addAll(visible(container, type));
    }
    return found;
  }

  static <T extends Component> T component(Container root, Class<T> type, Predicate<T> filter)
      throws Exception {
    return await(
        type.getSimpleName(),
        () -> ui(() -> visible(root, type).stream().filter(filter).findFirst().orElse(null)));
  }

  static <T extends Component> T component(Container root, Class<T> type) throws Exception {
    return component(root, type, ignored -> true);
  }

  static void click(AbstractButton button) {
    // Hộp thoại modal mở vòng lặp sự kiện riêng nên luồng test vẫn có thể điền và xác nhận.
    SwingUtilities.invokeLater(() -> button.doClick(0));
  }

  static void click(Container root, String text) throws Exception {
    click(component(root, AbstractButton.class, b -> text.equals(b.getText()) && b.isEnabled()));
  }

  static void menu(Container root, String trigger, String item) throws Exception {
    click(root, trigger);
    var action =
        await(
            "menu " + item,
            () ->
                ui(
                    () -> {
                      for (var element : MenuSelectionManager.defaultManager().getSelectedPath()) {
                        if (element instanceof JPopupMenu popup) {
                          for (JMenuItem entry : visible(popup, JMenuItem.class)) {
                            if (item.equals(entry.getText()) && entry.isEnabled()) return entry;
                          }
                        }
                      }
                      return null;
                    }));
    SwingUtilities.invokeLater(
        () -> {
          MenuSelectionManager.defaultManager().clearSelectedPath();
          action.doClick(0);
        });
  }

  static JDialog dialog(String prefix) throws Exception {
    return await(
        "hộp thoại “" + prefix + "”",
        () ->
            ui(
                () ->
                    Arrays.stream(Window.getWindows())
                        .filter(JDialog.class::isInstance)
                        .map(JDialog.class::cast)
                        .filter(Window::isShowing)
                        .filter(dialog -> dialog.getTitle().startsWith(prefix))
                        .findFirst()
                        .orElse(null)));
  }

  static void option(Container dialog, String key) throws Exception {
    click(dialog, ui(() -> UIManager.getString("OptionPane." + key + "ButtonText")));
  }

  static void message(String fragment) throws Exception {
    var dialog =
        await(
            "thông báo “" + fragment + "”",
            () ->
                ui(
                    () ->
                        Arrays.stream(Window.getWindows())
                            .filter(JDialog.class::isInstance)
                            .map(JDialog.class::cast)
                            .filter(Window::isShowing)
                            .filter(
                                window ->
                                    visible(window, JOptionPane.class).stream()
                                        .anyMatch(
                                            pane ->
                                                String.valueOf(pane.getMessage())
                                                    .contains(fragment)))
                            .findFirst()
                            .orElse(null)));
    option(dialog, "ok");
    await("đóng thông báo", () -> ui(() -> dialog.isShowing() ? null : true));
  }

  static void select(Container root, String item) throws Exception {
    var combo = component(root, JComboBox.class, box -> itemIndex(box, item) >= 0);
    ui(() -> combo.setSelectedIndex(itemIndex(combo, item)));
  }

  private static int itemIndex(JComboBox<?> box, String item) {
    for (int i = 0; i < box.getItemCount(); i++) {
      if (String.valueOf(box.getItemAt(i)).startsWith(item)) return i;
    }
    return -1;
  }

  static void row(Container root, String value) throws Exception {
    var table = component(root, JTable.class, grid -> rowIndex(grid, value) >= 0);
    ui(
        () -> {
          int index = rowIndex(table, value);
          table.setRowSelectionInterval(index, index);
        });
  }

  private static int rowIndex(JTable table, String text) {
    for (int row = 0; row < table.getRowCount(); row++) {
      for (int column = 0; column < table.getColumnCount(); column++) {
        if (String.valueOf(table.getValueAt(row, column)).contains(text)) return row;
      }
    }
    return -1;
  }

  static void label(Container root, String text) throws Exception {
    component(
        root, JLabel.class, label -> label.getText() != null && label.getText().contains(text));
  }
}
