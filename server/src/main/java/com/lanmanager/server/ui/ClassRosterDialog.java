package com.lanmanager.server.ui;

import com.lanmanager.common.protocol.json.JsonCodec;
import com.lanmanager.common.ui.*;
import java.awt.*;
import javax.swing.*;

/** Danh sách được cấp quyền tồn tại cả khi sinh viên chưa vào buổi. */
final class ClassRosterDialog extends JDialog {
  private final TeacherFrame teacher;
  private final long classId;
  private final DataTable data =
      new DataTable(
          new String[] {"id", "full_name", "username", "connection"},
          new String[] {"Mã", "Họ tên", "Tài khoản / Email", "Kết nối"});
  private final JLabel count = new JLabel("Đang tải…");
  private final JCheckBox restricted = new JCheckBox("Chỉ sinh viên trong danh sách được tham gia");
  private final JTextArea notes = new JTextArea(4, 40);
  private boolean busy;
  private boolean initialized;
  private String savedNotes = "";
  private boolean savedRestricted;
  private final JButton save = AppTheme.button("Lưu quyền và ghi chú", true);
  private final Timer timer;

  ClassRosterDialog(TeacherFrame teacher, long classId) {
    super(teacher, "Danh sách lớp và ghi chú buổi", false);
    this.teacher = teacher;
    this.classId = classId;
    JPanel top = new JPanel();
    top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
    top.setBorder(BorderFactory.createEmptyBorder(12, 16, 8, 16));
    count.setAlignmentX(Component.LEFT_ALIGNMENT);
    restricted.setAlignmentX(Component.LEFT_ALIGNMENT);
    top.add(count);
    top.add(restricted);
    JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
    actions.setAlignmentX(Component.LEFT_ALIGNMENT);
    addButton(
        actions,
        "Thêm bằng email / tài khoản",
        () -> {
          String name =
              JOptionPane.showInputDialog(
                  this, "Email hoặc tên đăng nhập của tài khoản sinh viên:");
          if (name != null && !name.isBlank()) member(name, false);
        });
    addButton(actions, "Chặn / đưa ra", () -> selectedMember(true));
    addButton(actions, "Bỏ chặn", () -> selectedMember(false));
    top.add(actions);
    add(top, BorderLayout.NORTH);
    add(data);
    data.hideColumns("id");
    JPanel bottom = new JPanel(new BorderLayout(8, 8));
    notes.setLineWrap(true);
    notes.setWrapStyleWord(true);
    bottom.add(new JLabel("Ghi chú buổi (được giữ sau khi kết thúc)"), BorderLayout.NORTH);
    bottom.add(new JScrollPane(notes));
    save.setEnabled(false);
    save.addActionListener(
        e -> {
          var body =
              JsonCodec.object(
                  "classId",
                  classId,
                  "restricted",
                  restricted.isSelected() ? 1 : 0,
                  "notes",
                  notes.getText());
          SwingTasks.run(
              this,
              () -> teacher.call("classes/settings", body),
              r -> {
                savedNotes = body.get("notes").getAsString();
                savedRestricted = body.get("restricted").getAsInt() == 1;
                count.setText("Đã lưu quyền và ghi chú.");
                reload(false);
              });
        });
    bottom.add(save, BorderLayout.SOUTH);
    add(bottom, BorderLayout.SOUTH);
    setSize(850, 650);
    setLocationRelativeTo(teacher);
    setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
    timer = new Timer(3000, e -> reload(false));
    timer.start();
    addWindowListener(
        new java.awt.event.WindowAdapter() {
          public void windowClosing(java.awt.event.WindowEvent e) {
            boolean dirty =
                initialized
                    && (!notes.getText().equals(savedNotes)
                        || restricted.isSelected() != savedRestricted);
            if (dirty
                && JOptionPane.showConfirmDialog(
                        ClassRosterDialog.this,
                        "Quyền hoặc ghi chú chưa được lưu. Đóng và bỏ thay đổi? Chọn Không để quay"
                            + " lại bấm Lưu.",
                        "Thay đổi chưa lưu",
                        JOptionPane.YES_NO_OPTION)
                    != JOptionPane.YES_OPTION) return;
            dispose();
          }

          public void windowClosed(java.awt.event.WindowEvent e) {
            timer.stop();
          }
        });
    reload(true);
  }

  private void addButton(JPanel panel, String label, Runnable action) {
    JButton button = AppTheme.button(label, false);
    button.addActionListener(e -> action.run());
    panel.add(button);
  }

  private void selectedMember(boolean blocked) {
    if (data.table.getSelectedRow() < 0) return;
    String name = data.selected().get("username").getAsString();
    if (blocked
        && JOptionPane.showConfirmDialog(
                this,
                "Chặn và kết thúc phiên của " + name + "?",
                "Chặn truy cập lớp",
                JOptionPane.YES_NO_OPTION)
            != JOptionPane.YES_OPTION) return;
    member(name, blocked);
  }

  private void member(String name, boolean blocked) {
    SwingTasks.run(
        this,
        () ->
            teacher.call(
                "classes/member",
                JsonCodec.object("classId", classId, "username", name, "blocked", blocked ? 1 : 0)),
        r -> reload(false));
  }

  private void reload(boolean initial) {
    if (busy) return;
    busy = true;
    String access = teacher.token;
    new SwingWorker<com.google.gson.JsonObject, Void>() {
      protected com.google.gson.JsonObject doInBackground() throws Exception {
        return teacher.callWithToken(
            access, "classes/roster", JsonCodec.object("classId", classId));
      }

      protected void done() {
        busy = false;
        if (!isDisplayable() || !java.util.Objects.equals(access, teacher.token)) return;
        try {
          var r = get();
          data.setRows(r.getAsJsonArray("rows"));
          count.setText(
              "Tổng: "
                  + r.getAsJsonArray("rows").size()
                  + " · Đã kết nối: "
                  + r.get("connected")
                  + " · Chưa kết nối: "
                  + r.get("missing")
                  + " · Đã chặn: "
                  + r.get("blocked"));
          if (!initialized) {
            var s = r.getAsJsonObject("settings");
            restricted.setSelected(s.get("restricted").getAsInt() == 1);
            notes.setText(s.get("notes").getAsString());
            initialized = true;
            savedNotes = notes.getText();
            savedRestricted = restricted.isSelected();
            save.setEnabled(true);
          }
        } catch (Exception e) {
          count.setText(
              "Không tải được danh sách: "
                  + (e.getCause() == null ? e.getMessage() : e.getCause().getMessage()));
        }
      }
    }.execute();
  }
}
