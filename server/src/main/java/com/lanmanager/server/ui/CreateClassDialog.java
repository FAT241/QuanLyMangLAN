package com.lanmanager.server.ui;

import com.lanmanager.common.protocol.json.JsonCodec;
import com.lanmanager.common.ui.*;
import com.lanmanager.common.validation.ClassEmailList;
import java.awt.*;
import javax.swing.*;
import javax.swing.event.*;

/** Nhập danh sách và kiểm tra email trước khi mở buổi cho sinh viên. */
final class CreateClassDialog extends JDialog {
  private final JTextField name = new JTextField(32);
  private final JComboBox<String> type = new JComboBox<>(new String[] {"Buổi học", "Kiểm tra"});
  private final JCheckBox restricted = new JCheckBox("Chỉ email trong danh sách được tham gia");
  private final JTextArea emails = new JTextArea(10, 42);
  private final JTextArea feedback = new JTextArea(3, 42);
  private final JButton create = AppTheme.button("Tạo buổi", true);
  private boolean saving;

  CreateClassDialog(TeacherFrame teacher, java.util.function.LongConsumer completed) {
    super(teacher, "Tạo buổi và danh sách lớp", true);
    JPanel form = new JPanel();
    form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
    form.setBorder(BorderFactory.createEmptyBorder(20, 24, 20, 24));
    addField(form, "Tên buổi", name);
    addField(form, "Loại buổi", type);
    restricted.setAlignmentX(Component.LEFT_ALIGNMENT);
    form.add(restricted);
    form.add(Box.createVerticalStrut(8));
    form.add(new JLabel("Bỏ chọn: mọi tài khoản sinh viên đều có thể tham gia."));
    form.add(Box.createVerticalStrut(12));
    JLabel label = new JLabel("Danh sách email (dán vào ô bên dưới)");
    label.setLabelFor(emails);
    form.add(label);
    form.add(new JLabel("Ngăn cách bằng xuống dòng, dấu phẩy hoặc dấu chấm phẩy."));
    form.add(new JLabel("Email là tên đăng nhập do giáo viên cấp, tối đa 50 ký tự."));
    form.add(Box.createVerticalStrut(8));
    JScrollPane scroll = new JScrollPane(emails);
    scroll.setAlignmentX(Component.LEFT_ALIGNMENT);
    form.add(scroll);
    form.add(Box.createVerticalStrut(8));
    feedback.setEditable(false);
    feedback.setLineWrap(true);
    feedback.setWrapStyleWord(true);
    feedback.setOpaque(false);
    feedback.setFont(UIManager.getFont("Label.font"));
    feedback.setAlignmentX(Component.LEFT_ALIGNMENT);
    form.add(feedback);
    JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    actions.setAlignmentX(Component.LEFT_ALIGNMENT);
    JButton cancel = AppTheme.button("Hủy", false);
    cancel.addActionListener(e -> dispose());
    actions.add(cancel);
    actions.add(create);
    form.add(actions);
    setContentPane(form);
    DocumentListener changes =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent e) {
            validateForm();
          }

          public void removeUpdate(DocumentEvent e) {
            validateForm();
          }

          public void changedUpdate(DocumentEvent e) {
            validateForm();
          }
        };
    name.getDocument().addDocumentListener(changes);
    emails.getDocument().addDocumentListener(changes);
    restricted.addActionListener(e -> validateForm());
    create.addActionListener(
        e -> {
          var body =
              JsonCodec.object(
                  "name",
                  name.getText().trim(),
                  "type",
                  type.getSelectedIndex() == 0 ? "CLASS" : "EXAM",
                  "restricted",
                  restricted.isSelected() ? 1 : 0);
          if (restricted.isSelected()) body.addProperty("emails", emails.getText());
          saving = true;
          name.setEnabled(false);
          type.setEnabled(false);
          restricted.setEnabled(false);
          emails.setEnabled(false);
          create.setEnabled(false);
          cancel.setEnabled(false);
          setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
          feedback.setText("Đang tạo buổi và lưu danh sách…");
          String access = teacher.token;
          new SwingWorker<com.google.gson.JsonObject, Void>() {
            protected com.google.gson.JsonObject doInBackground() throws Exception {
              return teacher.callWithToken(access, "classes/start", body);
            }

            protected void done() {
              saving = false;
              name.setEnabled(true);
              type.setEnabled(true);
              restricted.setEnabled(true);
              cancel.setEnabled(true);
              setDefaultCloseOperation(DISPOSE_ON_CLOSE);
              try {
                var result = get();
                dispose();
                if (java.util.Objects.equals(access, teacher.token))
                  completed.accept(result.get("id").getAsLong());
              } catch (Exception error) {
                validateForm();
                var cause = error.getCause() == null ? error : error.getCause();
                JOptionPane.showMessageDialog(
                    CreateClassDialog.this,
                    cause.getMessage(),
                    "Chưa tạo được buổi",
                    JOptionPane.ERROR_MESSAGE);
              }
            }
          }.execute();
        });
    validateForm();
    setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    pack();
    setMinimumSize(getSize());
    setLocationRelativeTo(teacher);
  }

  private void validateForm() {
    emails.setEnabled(restricted.isSelected());
    boolean valid = !name.getText().isBlank() && name.getText().trim().length() <= 200;
    try {
      if (restricted.isSelected()) {
        var parsed = ClassEmailList.parse(emails.getText());
        parsed.requireValid();
        feedback.setText(
            parsed.emails().size()
                + " email hợp lệ · Đã gộp "
                + parsed.duplicates()
                + " email trùng.");
      } else feedback.setText("Buổi mở cho mọi tài khoản sinh viên.");
      feedback.setForeground(AppTheme.MUTED);
    } catch (IllegalArgumentException error) {
      valid = false;
      feedback.setText(error.getMessage());
      feedback.setForeground(new Color(180, 40, 40));
    }
    create.setEnabled(valid && !saving);
  }

  private void addField(JPanel form, String text, JComponent input) {
    JLabel label = new JLabel(text);
    label.setLabelFor(input);
    form.add(label);
    input.setAlignmentX(Component.LEFT_ALIGNMENT);
    input.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
    form.add(input);
    form.add(Box.createVerticalStrut(12));
  }
}
