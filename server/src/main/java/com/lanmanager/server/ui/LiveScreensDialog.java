package com.lanmanager.server.ui;

import com.google.gson.*;
import com.lanmanager.common.protocol.json.JsonCodec;
import com.lanmanager.common.ui.AppTheme;
import java.awt.*;
import java.awt.event.*;
import java.util.*;
import java.util.concurrent.*;
import javax.swing.*;

/** Chỉ lấy khung hình khi cửa sổ đang xem; mỗi máy có tối đa một yêu cầu đang chờ. */
final class LiveScreensDialog extends JDialog {
  private final TeacherFrame teacher;
  private final long classId;
  private final String access;
  private final JsonObject selected;
  private final JPanel grid = new JPanel(new GridLayout(0, 3, 12, 12));
  private final JLabel status = new JLabel("Đang tải danh sách màn hình…");
  private final Map<Long, Tile> tiles = new LinkedHashMap<>();
  private final ExecutorService workers =
      Executors.newFixedThreadPool(
          3,
          r -> {
            Thread t = new Thread(r, "live-screen");
            t.setDaemon(true);
            return t;
          });
  private final javax.swing.Timer timer;
  private boolean loading;
  private volatile boolean paused;
  private volatile boolean closed;
  private long rosterAt;
  private volatile long generation;

  LiveScreensDialog(TeacherFrame teacher, long classId, JsonObject selected) {
    super(
        teacher,
        selected == null
            ? "Màn hình lớp trực tiếp"
            : "Màn hình — " + selected.get("full_name").getAsString(),
        false);
    this.teacher = teacher;
    this.classId = classId;
    this.selected = selected;
    this.access = teacher.token;
    if (selected != null) grid.setLayout(new GridLayout(1, 1));
    JPanel toolbar = new JPanel(new BorderLayout(12, 0));
    toolbar.add(status);
    JButton pause = AppTheme.button("Tạm dừng", false);
    pause.addActionListener(
        e -> {
          paused = !paused;
          generation++;
          pause.setText(paused ? "Tiếp tục" : "Tạm dừng");
          for (Tile tile : tiles.values()) tile.clear(paused ? "Đã tạm dừng" : "Đang kết nối…");
        });
    toolbar.add(pause, BorderLayout.EAST);
    add(toolbar, BorderLayout.NORTH);
    JScrollPane scroll = new JScrollPane(grid);
    scroll.getVerticalScrollBar().setUnitIncrement(24);
    add(scroll);
    add(
        new JLabel(
            "Khung hình tự cập nhật · Vòng vàng là vị trí chuột · Bấm ô để phóng lớn · Không ghi"
                + " phím gõ"),
        BorderLayout.SOUTH);
    setSize(selected == null ? 1120 : 1200, 760);
    setLocationRelativeTo(teacher);
    setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    timer = new javax.swing.Timer(350, e -> tick());
    timer.start();
    addWindowListener(
        new WindowAdapter() {
          public void windowClosed(WindowEvent e) {
            closed = true;
            timer.stop();
            workers.shutdownNow();
          }
        });
  }

  private void tick() {
    if (closed) return;
    if (!Objects.equals(access, teacher.token)) {
      dispose();
      return;
    }
    long now = System.currentTimeMillis();
    if (!loading && now - rosterAt > 2000) reload();
    if (paused) return;
    for (Tile tile : tiles.values()) {
      if (tile.lastFrame > 0 && now - tile.lastFrame > 6000)
        tile.clear("Màn hình cũ — đang chờ kết nối lại");
      if (tile.session > 0 && !tile.busy && now - tile.lastAttempt > 350) request(tile);
    }
  }

  private void reload() {
    loading = true;
    rosterAt = System.currentTimeMillis();
    new SwingWorker<JsonObject, Void>() {
      protected JsonObject doInBackground() throws Exception {
        return teacher.callWithToken(
            access, "classes/roster", JsonCodec.object("classId", classId));
      }

      protected void done() {
        loading = false;
        if (closed) return;
        try {
          var result = get();
          Set<Long> present = new HashSet<>();
          for (var entry : result.getAsJsonArray("rows")) {
            var row = entry.getAsJsonObject();
            long account = row.get("id").getAsLong();
            if (selected != null && selected.get("account_id").getAsLong() != account) continue;
            present.add(account);
            Tile tile = tiles.get(account);
            if (tile == null) {
              tile = new Tile(row);
              tiles.put(account, tile);
              grid.add(tile.panel);
            }
            long session =
                row.get("connection").getAsString().equals("Đã kết nối")
                    ? row.get("student_session_id").getAsLong()
                    : 0;
            // Một cửa sổ chi tiết không được chuyển sang phiên mới của cùng sinh viên.
            if (selected != null && session != selected.get("id").getAsLong()) session = 0;
            if (tile.session != session || session == 0) {
              tile.session = session;
              tile.clear(session == 0 ? row.get("connection").getAsString() : "Đang lấy màn hình…");
            }
          }
          for (var it = tiles.entrySet().iterator(); it.hasNext(); ) {
            var item = it.next();
            if (!present.contains(item.getKey())) {
              grid.remove(item.getValue().panel);
              it.remove();
            }
          }
          status.setText(
              "Đã kết nối: "
                  + result.get("connected")
                  + " · Chưa kết nối: "
                  + result.get("missing")
                  + " · Đã chặn: "
                  + result.get("blocked"));
          grid.revalidate();
          grid.repaint();
        } catch (Exception error) {
          status.setText("Không tải được lớp: " + message(error));
          for (Tile tile : tiles.values()) {
            tile.session = 0;
            tile.clear("Mất kết nối");
          }
        }
      }
    }.execute();
  }

  private void request(Tile tile) {
    tile.busy = true;
    tile.lastAttempt = System.currentTimeMillis();
    long session = tile.session, version = generation;
    workers.submit(
        () -> {
          JsonObject frame = null;
          String error = null;
          try {
            if (closed || paused || version != generation) {
              SwingUtilities.invokeLater(() -> tile.busy = false);
              return;
            }
            var request =
                teacher.callWithToken(
                    access,
                    "monitor/request",
                    JsonCodec.object("studentSessionId", session, "type", "GET_LIVE_SCREEN"));
            String id = request.get("requestId").getAsString();
            for (int i = 0; i < 60 && !closed && !paused && version == generation; i++) {
              var response =
                  teacher.callWithToken(
                      access, "monitor/result", JsonCodec.object("requestId", id));
              if (response.get("status").getAsString().equals("COMPLETED")) {
                var result = response.getAsJsonObject("result");
                if (!result.get("ok").getAsBoolean())
                  throw new IllegalStateException(
                      result.getAsJsonObject("error").get("message").getAsString());
                frame = result.getAsJsonObject("payload");
                break;
              }
              if (response.get("status").getAsString().equals("FAILED"))
                throw new IllegalStateException("Máy không phản hồi");
              Thread.sleep(100);
            }
            if (frame == null) throw new IllegalStateException("Hết thời gian chờ màn hình");
          } catch (Exception e) {
            error = message(e);
          }
          JsonObject result = frame;
          String failure = error;
          SwingUtilities.invokeLater(
              () -> {
                tile.busy = false;
                if (closed
                    || paused
                    || generation != version
                    || tile.session != session
                    || !Objects.equals(access, teacher.token)) return;
                if (failure != null) {
                  tile.clear(failure);
                  return;
                }
                byte[] bytes = Base64.getDecoder().decode(result.get("base64").getAsString());
                ImageIcon original = new ImageIcon(bytes);
                int width = selected == null ? 320 : Math.max(320, grid.getWidth() - 30);
                int height =
                    Math.max(
                        1, original.getIconHeight() * width / Math.max(1, original.getIconWidth()));
                tile.screen.setIcon(
                    new ImageIcon(
                        original.getImage().getScaledInstance(width, height, Image.SCALE_FAST)));
                tile.screen.setText("");
                tile.lastFrame = System.currentTimeMillis();
                tile.state.setText(
                    "Trực tiếp · "
                        + java.time.Instant.ofEpochMilli(result.get("capturedAt").getAsLong())
                            .atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh"))
                            .toLocalTime()
                            .withNano(0));
              });
        });
  }

  private static String message(Exception e) {
    return e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
  }

  private final class Tile {
    final JPanel panel = new JPanel(new BorderLayout(0, 6));
    final JButton screen = new JButton("Chưa kết nối");
    final JLabel state = new JLabel("Chưa kết nối");
    long session, lastFrame, lastAttempt;
    boolean busy;

    Tile(JsonObject row) {
      panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
      panel.add(
          new JLabel(
              row.get("full_name").getAsString() + " · " + row.get("username").getAsString()),
          BorderLayout.NORTH);
      screen.setPreferredSize(new Dimension(320, 200));
      panel.add(screen);
      panel.add(state, BorderLayout.SOUTH);
      screen.addActionListener(
          e -> {
            if (session == 0 || selected != null) return;
            var student =
                JsonCodec.object(
                    "id",
                    session,
                    "account_id",
                    row.get("id").getAsLong(),
                    "full_name",
                    row.get("full_name").getAsString());
            new LiveScreensDialog(teacher, classId, student).setVisible(true);
          });
    }

    void clear(String text) {
      screen.setIcon(null);
      screen.setText(text);
      state.setText(text);
      lastFrame = 0;
    }
  }
}
