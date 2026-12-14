package com.lanmanager.client;

import static com.lanmanager.client.SwingBot.*;
import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.lanmanager.client.ui.StudentFrame;
import com.lanmanager.common.config.ApplicationConfig;
import com.lanmanager.common.protocol.json.JsonCodec;
import com.lanmanager.common.ui.AppTheme;
import com.lanmanager.server.PostgresTestDatabase;
import com.lanmanager.server.ServerBackend;
import com.lanmanager.server.classroom.ActivityMonitor;
import com.lanmanager.server.ui.TeacherFrame;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfSystemProperty(named = "test.ui.bot", matches = "true")
@ExtendWith(PostgresTestDatabase.class)
class ClassroomUiBotTest {
  private static final String EMAIL = "student@example.test";
  private static final String OUTSIDER = "other@example.test";
  private static final String PASSWORD = "test-password-123";
  private static final String EXAM = "Kiểm tra tự động";
  private static final String WEBSITE = "learn.example.test";
  @TempDir Path temporary;
  private ServerBackend backend;
  private TeacherFrame teacher;
  private StudentFrame student;

  @Test
  @Timeout(180)
  void teacherAndStudentUseClassroomButtons() throws Exception {
    assertFalse(GraphicsEnvironment.isHeadless(), "Bot cần phiên desktop để mở Swing.");
    var serverConfig =
        config(
            "server",
            "http.port=0\nudp.port=0\nactivity.seconds=300\n" + PostgresTestDatabase.properties());
    try (var server = new ServerBackend(serverConfig)) {
      backend = server;
      backend.accounts.createAccount("teacher", PASSWORD, "Giáo viên thử", "TEACHER");
      var clientConfig =
          config(
              "client",
              "server.host=127.0.0.1\nserver.http.port="
                  + server.http.port()
                  + "\nserver.udp.port="
                  + server.udp.port()
                  + "\nudp.client.port=0\ndryRun=true\n");
      String image = sampleImage();
      try (var agent = new ClientAgent(clientConfig, command -> simulate(command, image))) {
        try {
          ui(
              () -> {
                AppTheme.install();
                teacher = new TeacherFrame(server);
                student = new StudentFrame(agent);
                teacher.setVisible(true);
                student.setVisible(true);
              });
          signIn(teacher, "teacher", PASSWORD);
          createClass(EXAM, true);
          createAccountsAndCheckRoster();
          examAndAccess();
          monitoringAndHistory();
          kickAndEnd();
          manageAccountsAndClasses();
        } finally {
          ui(
              () -> {
                for (Window window : Window.getWindows()) {
                  if (window.isDisplayable()) window.dispose();
                }
              });
        }
      }
    }
  }

  private void createAccountsAndCheckRoster() throws Exception {
    click(teacher, "Danh sách lớp");
    var roster = dialog("Danh sách lớp và ghi chú buổi");
    row(roster, "Chưa có tài khoản");
    var notes = component(roster, JTextArea.class);
    ui(() -> notes.setText("Ghi chú của bot"));
    click(roster, "Lưu quyền và ghi chú");
    stored("ghi chú buổi", "SELECT 1 FROM class_sessions WHERE notes='Ghi chú của bot'");
    ui(roster::dispose);

    click(teacher, "Quản lý");
    click(teacher, "Quản lý tài khoản");
    var accounts = dialog("Quản lý tài khoản");
    for (String email : List.of(EMAIL, OUTSIDER)) {
      click(accounts, "Tạo tài khoản");
      var form = dialog("Tạo tài khoản");
      ui(
          () -> {
            var fields =
                visible(form, JTextField.class).stream()
                    .filter(field -> !(field instanceof JPasswordField))
                    .toList();
            fields.get(0).setText(email);
            fields
                .get(1)
                .setText(email.equals(EMAIL) ? "Sinh viên thử" : "Sinh viên ngoài danh sách");
            visible(form, JPasswordField.class).get(0).setText(PASSWORD);
          });
      option(form, "ok");
      message("Đã tạo tài khoản");
      row(accounts, email);
    }
    ui(accounts::dispose);
    System.out.println("PASS: tạo buổi kiểm tra, nhập danh sách email, ghi chú, tạo tài khoản");
  }

  private void examAndAccess() throws Exception {
    signIn(student, OUTSIDER, PASSWORD);
    label(student, "Sinh viên ngoài danh sách");
    click(student, "Tải lại danh sách");
    await(
        "danh sách buổi đã tải",
        () ->
            ui(
                () ->
                    visible(student, AbstractButton.class).stream()
                            .anyMatch(b -> "Tải lại danh sách".equals(b.getText()) && b.isEnabled())
                        ? true
                        : null));
    assertTrue(
        ui(
            () ->
                visible(student, JList.class).stream()
                    .allMatch(list -> list.getModel().getSize() == 0)));
    click(student, "Đăng xuất");
    signIn(student, EMAIL, PASSWORD);
    join(EXAM);
    click(student, "Bắt đầu làm bài");
    label(student, "Đang làm bài");
    click(student, "Ghi nhận nộp bài");
    option(dialog("Xác nhận nộp bài"), "yes");
    label(student, "Đã ghi nhận nộp bài");
    stored(
        "thời điểm làm và nộp bài", "SELECT 1 FROM exam_attempts WHERE submitted_at >= started_at");
    System.out.println("PASS: đăng nhập hai tài khoản, lọc quyền vào buổi, bắt đầu và nộp bài");
  }

  private void monitoringAndHistory() throws Exception {
    click(teacher, "Mở quy tắc");
    var rules = dialog("Quy tắc cảnh báo");
    click(rules, "Thêm quy tắc");
    var rule = dialog("Thêm cảnh báo");
    var pattern = component(rule, JTextField.class);
    ui(() -> pattern.setText(WEBSITE));
    option(rule, "ok");
    row(rules, WEBSITE);
    menu(rules, "Tác vụ quy tắc", "Tắt quy tắc");
    row(rules, "Đã tắt");
    menu(rules, "Tác vụ quy tắc", "Bật quy tắc");
    row(rules, "Đang bật");
    ui(rules::dispose);
    new ActivityMonitor(backend.classroomDatabase, backend.machines, backend.requests).collect();
    stored("cảnh báo từ lịch sử mẫu", "SELECT 1 FROM rule_alerts");

    click(teacher, "Lớp học");
    click(teacher, "Màn hình trực tiếp");
    var live = dialog("Màn hình lớp trực tiếp");
    var tile = component(live, JButton.class, button -> button.getIcon() instanceof ImageIcon);
    click(live, "Tạm dừng");
    label(live, "Đã tạm dừng");
    click(live, "Tiếp tục");
    component(
        live, JButton.class, button -> button == tile && button.getIcon() instanceof ImageIcon);
    ui(live::dispose);

    var profile = openProfile();
    click(profile, "Xem màn hình");
    var single = dialog("Màn hình — Sinh viên thử");
    component(single, JButton.class, button -> button.getIcon() instanceof ImageIcon);
    ui(single::dispose);
    menu(profile, "Thao tác", "Chụp ảnh bằng chứng");
    var screenshot = dialog("Màn hình phiên");
    component(screenshot, JLabel.class, label -> label.getIcon() instanceof ImageIcon);
    ui(screenshot::dispose);
    menu(profile, "Thao tác", "Lấy lịch sử trình duyệt");
    option(dialog("Lấy lịch sử trong phiên"), "ok");
    var visits = dialog("Lượt truy cập — Phiên");
    row(visits, WEBSITE);
    ui(visits::dispose);
    menu(profile, "Thao tác", "Xem ứng dụng / đóng ứng dụng");
    var processes = dialog("Ứng dụng — Phiên");
    row(processes, "sample.exe");
    click(processes, "Đóng ứng dụng được chọn");
    option(dialog("Xác nhận"), "yes");
    message("Đã nhận lệnh mô phỏng TERMINATE_PROCESS");
    ui(processes::dispose);
    menu(profile, "Thao tác", "Khóa màn hình");
    option(dialog("Xác nhận"), "yes");
    message("Đã nhận lệnh mô phỏng LOCK_SCREEN");
    ui(profile::dispose);

    click(teacher, "Lịch sử");
    click(teacher, "Bộ lọc thêm");
    select(teacher, "Truy cập web");
    click(teacher, "Tìm kiếm");
    row(teacher, WEBSITE);
    menu(teacher, "Thao tác", "Xuất toàn bộ kết quả");
    Path history = saveCsv("history.csv", "Đã xuất toàn bộ kết quả");
    assertTrue(Files.readString(history).contains(WEBSITE));

    click(teacher, "Đánh dấu");
    select(teacher, "Cảnh báo");
    row(teacher, WEBSITE);
    click(teacher, "Đánh dấu sự việc");
    var flag = dialog("Input");
    var description = component(flag, JTextField.class);
    ui(() -> description.setText("Sự việc do bot đánh dấu"));
    option(flag, "ok");
    message("Đã đánh dấu #");
    select(teacher, "Đánh dấu & điểm");
    row(teacher, "Sự việc do bot đánh dấu");
    click(teacher, "Xem xét sự việc");
    var review = dialog("Xem xét đánh dấu");
    click(review, "Gắn ảnh màn hình vừa chụp");
    message("Đã lưu ảnh bằng chứng");
    var points = component(review, JSpinner.class);
    var reason =
        component(review, JTextField.class, field -> !(field instanceof JFormattedTextField));
    ui(
        () -> {
          points.setValue(3);
          reason.setText("Lý do kiểm thử");
        });
    option(review, "ok");
    stored("điểm trừ", "SELECT 1 FROM violations WHERE penalty_points=3");
    select(teacher, "Ảnh bằng chứng");
    var evidence = component(teacher, JTable.class, grid -> grid.getRowCount() > 0);
    ui(() -> evidence.setRowSelectionInterval(0, 0));
    click(teacher, "Mở ảnh bằng chứng");
    ui(dialog("Bằng chứng #")::dispose);

    click(teacher, "Quản lý");
    click(teacher, "Xem nhật ký");
    row(teacher, "Đọc lịch sử Edge");
    select(teacher, "Lệnh điều khiển");
    row(teacher, "LOCK_SCREEN");
    row(teacher, "TERMINATE_PROCESS");
    select(teacher, "Lịch sử chỉnh sửa");
    row(teacher, "Lý do kiểm thử");
    System.out.println(
        "PASS: quy tắc, cảnh báo, màn hình trực tiếp, ảnh, web, ứng dụng, lệnh, lịch sử, điểm, nhật"
            + " ký");
  }

  private void kickAndEnd() throws Exception {
    var profile = openProfile();
    menu(profile, "Thao tác", "Đưa ra khỏi buổi");
    option(dialog("Quản lý truy cập"), "yes");
    message("Giáo viên đã đưa bạn ra khỏi buổi. Bạn có thể tham gia lại");
    ui(profile::dispose);
    join(EXAM);
    var newProfile = openProfile();
    menu(newProfile, "Thao tác", "Đưa ra và chặn vào lại");
    option(dialog("Quản lý truy cập"), "yes");
    message("Giáo viên đã đưa bạn ra khỏi buổi và chặn tham gia lại");
    ui(newProfile::dispose);
    click(teacher, "Danh sách lớp");
    var roster = dialog("Danh sách lớp và ghi chú buổi");
    row(roster, "Đã chặn");
    click(roster, "Bỏ chặn");
    stored("bỏ chặn", "SELECT 1 FROM class_members WHERE blocked=0");
    ui(roster::dispose);
    click(student, "Tải lại danh sách");
    join(EXAM);
    menu(teacher, "Quản lý buổi", "Kết thúc buổi");
    option(dialog("Xác nhận"), "yes");
    message("Giáo viên đã kết thúc buổi.");
    menu(teacher, "Quản lý buổi", "Xuất báo cáo");
    Path report = saveCsv("report.csv", "Đã xuất báo cáo các phiên sinh viên");
    assertTrue(Files.readString(report).contains(EMAIL));
    System.out.println("PASS: đưa ra, tham gia lại, chặn, bỏ chặn, kết thúc buổi và xuất CSV");
  }

  private void manageAccountsAndClasses() throws Exception {
    createClass("Buổi học tự động", false);
    click(student, "Tải lại danh sách");
    join("Buổi học tự động");
    click(student, "Rời buổi");
    option(dialog("Rời buổi"), "yes");
    label(student, "Đã rời buổi");
    click(student, "Đăng xuất");
    component(student, JPasswordField.class);
    createClass("Buổi tạo nhầm", false);
    menu(teacher, "Quản lý buổi", "Xóa buổi tạo nhầm");
    option(dialog("Xác nhận xóa buổi"), "yes");
    await(
        "xóa buổi trống",
        () ->
            backend
                    .classroomDatabase
                    .query("SELECT 1 FROM class_sessions WHERE name='Buổi tạo nhầm'")
                    .isEmpty()
                ? true
                : null);
    menu(teacher, "Quản lý buổi", "Lịch sử các buổi và ghi chú");
    var history = dialog("Lịch sử các buổi");
    row(history, "Ghi chú của bot");
    click(history, "Mở buổi được chọn");

    click(teacher, "Quản lý");
    select(teacher, "Quản lý");
    click(teacher, "Quản lý tài khoản");
    var accounts = dialog("Quản lý tài khoản");
    row(accounts, OUTSIDER);
    menu(accounts, "Tác vụ tài khoản", "Khóa tài khoản");
    option(dialog("Xác nhận"), "yes");
    row(accounts, "Đã khóa");
    menu(accounts, "Tác vụ tài khoản", "Mở khóa");
    option(dialog("Xác nhận"), "yes");
    stored("mở khóa", "SELECT 1 FROM account_actions WHERE action='ENABLE'");
    row(accounts, OUTSIDER);
    menu(accounts, "Tác vụ tài khoản", "Đặt lại mật khẩu");
    var reset = dialog("Đặt lại mật khẩu");
    var password = component(reset, JPasswordField.class);
    ui(() -> password.setText("new-test-password-123"));
    option(reset, "ok");
    message("Đã đặt lại mật khẩu");
    ui(accounts::dispose);
    signIn(student, OUTSIDER, "new-test-password-123");
    label(student, "Sinh viên ngoài danh sách");
    click(student, "Đăng xuất");
    click(teacher, "Đăng xuất");
    component(teacher, JPasswordField.class);
    System.out.println(
        "PASS: buổi học thường, rời buổi, xóa buổi trống, lịch sử buổi, khóa/mở và đổi mật khẩu,"
            + " đăng xuất");
  }

  private void createClass(String name, boolean exam) throws Exception {
    menu(teacher, "Quản lý buổi", "Tạo buổi mới");
    var form = dialog("Tạo buổi và danh sách lớp");
    var nameField = component(form, JTextField.class);
    ui(() -> nameField.setText(name));
    if (exam) {
      select(form, "Kiểm tra");
      click(form, "Chỉ email trong danh sách được tham gia");
      var emails = component(form, JTextArea.class, Component::isEnabled);
      ui(() -> emails.setText(EMAIL + "; STUDENT@EXAMPLE.TEST\nnot-an-email"));
      assertFalse(
          ui(
              () ->
                  visible(form, JButton.class).stream()
                      .filter(button -> "Tạo buổi".equals(button.getText()))
                      .findFirst()
                      .orElseThrow()
                      .isEnabled()));
      ui(() -> emails.setText(EMAIL + "; STUDENT@EXAMPLE.TEST"));
    }
    click(form, "Tạo buổi");
    await(
        "buổi “" + name + "” được chọn",
        () ->
            ui(
                () ->
                    visible(teacher, JComboBox.class).stream()
                            .anyMatch(box -> String.valueOf(box.getSelectedItem()).startsWith(name))
                        ? true
                        : null));
  }

  private static void signIn(JFrame frame, String name, String password) throws Exception {
    var username = component(frame, JTextField.class, field -> !(field instanceof JPasswordField));
    var secret = component(frame, JPasswordField.class);
    ui(
        () -> {
          username.setText(name);
          secret.setText(password);
        });
    click(frame, "Đăng nhập");
    component(frame, JButton.class, button -> "Đăng xuất".equals(button.getText()));
  }

  private void join(String name) throws Exception {
    var list =
        component(
            student,
            JList.class,
            items -> {
              for (int i = 0; i < items.getModel().getSize(); i++)
                if (items.getModel().getElementAt(i).toString().contains(name)) return true;
              return false;
            });
    ui(
        () -> {
          for (int i = 0; i < list.getModel().getSize(); i++)
            if (list.getModel().getElementAt(i).toString().contains(name)) list.setSelectedIndex(i);
        });
    click(student, "Tham gia buổi");
    option(dialog("Tham gia"), "ok");
    component(student, JButton.class, button -> "Rời buổi".equals(button.getText()));
  }

  private JDialog openProfile() throws Exception {
    click(teacher, "Lớp học");
    var table = component(teacher, JTable.class, grid -> liveRow(grid) >= 0);
    ui(
        () -> {
          int row = liveRow(table);
          table.setRowSelectionInterval(row, row);
        });
    click(teacher, "Xem hồ sơ");
    return dialog("Hồ sơ sinh viên");
  }

  private static int liveRow(JTable table) {
    for (int column = 0; column < table.getColumnCount(); column++) {
      if (!"Giờ kết thúc".equals(table.getColumnName(column))) continue;
      for (int row = 0; row < table.getRowCount(); row++) {
        if ("—".equals(table.getValueAt(row, column))) return row;
      }
    }
    return -1;
  }

  private Path saveCsv(String filename, String message) throws Exception {
    var picker = dialog("");
    var chooser = component(picker, JFileChooser.class);
    var path = temporary.resolve(filename);
    ui(() -> chooser.setSelectedFile(path.toFile()));
    String approval =
        ui(
            () ->
                chooser.getApproveButtonText() == null
                    ? UIManager.getString("FileChooser.saveButtonText")
                    : chooser.getApproveButtonText());
    click(chooser, approval);
    message(message);
    assertTrue(Files.isRegularFile(path));
    return path;
  }

  private void stored(String description, String query) throws Exception {
    await(description, () -> backend.classroomDatabase.query(query).isEmpty() ? null : true);
  }

  private ApplicationConfig config(String name, String settings) throws Exception {
    return new ApplicationConfig(
        Files.writeString(temporary.resolve(name + ".properties"), settings));
  }

  private static String sampleImage() throws Exception {
    var image = new BufferedImage(96, 54, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    graphics.setColor(new Color(0x147D73));
    graphics.fillRect(0, 0, 96, 54);
    graphics.dispose();
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(image, "jpg", bytes);
    return Base64.getEncoder().encodeToString(bytes.toByteArray());
  }

  private static JsonObject simulate(JsonObject command, String image) {
    long now = System.currentTimeMillis();
    String type = command.get("type").getAsString();
    var visits =
        List.of(
            JsonCodec.object(
                "visitId",
                1,
                "url",
                "https://" + WEBSITE + "/test",
                "title",
                "Trang thử nghiệm",
                "visitTime",
                now));
    var processes =
        List.of(JsonCodec.object("pid", 12345, "name", "sample.exe", "startedAt", now - 60000));
    var payload =
        switch (type) {
          case "GET_SCREENSHOT", "GET_LIVE_SCREEN" ->
              JsonCodec.object("base64", image, "capturedAt", now);
          case "GET_PROCESSES" -> JsonCodec.object("processes", processes);
          case "GET_WEB_HISTORY" -> JsonCodec.object("entries", visits, "truncated", false);
          case "GET_ACTIVITY" ->
              JsonCodec.object(
                  "processes",
                  processes,
                  "browsers",
                  List.of(
                      JsonCodec.object("browser", "chrome", "entries", visits),
                      JsonCodec.object("browser", "edge", "error", "Lịch sử mẫu không có")));
          case "TERMINATE_PROCESS", "LOCK_SCREEN" ->
              JsonCodec.object("detail", "Đã nhận lệnh mô phỏng " + type);
          default -> throw new IllegalArgumentException("Lệnh ngoài kịch bản: " + type);
        };
    return JsonCodec.object("commandId", command.get("commandId"), "ok", true, "payload", payload);
  }
}
