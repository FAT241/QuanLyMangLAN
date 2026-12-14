package com.lanmanager.client.app;

import com.lanmanager.client.ClientAgent;
import com.lanmanager.client.ui.StudentFrame;
import com.lanmanager.common.config.ApplicationConfig;
import com.lanmanager.common.ui.AppTheme;
import java.nio.file.Path;
import javax.swing.SwingUtilities;

/** Chạy file này trong IDE để mở chương trình sinh viên. */
public final class ClientApplication {
  public static void main(String[] args) throws Exception {
    AppTheme.install();
    try {
      var agent =
          new ClientAgent(
              new ApplicationConfig(
                  args.length > 0 ? Path.of(args[0]) : ApplicationConfig.prepareClientConfig()));
      Runtime.getRuntime().addShutdownHook(new Thread(agent::close, "student-shutdown"));
      SwingUtilities.invokeLater(() -> new StudentFrame(agent).setVisible(true));
    } catch (Exception error) {
      String message =
          error instanceof java.net.BindException
              ? "Client đã chạy hoặc cổng UDP của client đang được sử dụng.\n"
                  + "Mở lại cửa sổ Sinh viên đang có; nếu chạy trong IDE, dừng lần Run cũ rồi"
                  + " chạy lại."
              : "Không khởi động được client: " + error.getMessage();
      SwingUtilities.invokeLater(
          () ->
              javax.swing.JOptionPane.showMessageDialog(
                  null,
                  message,
                  "Không mở được chương trình Sinh viên",
                  javax.swing.JOptionPane.ERROR_MESSAGE));
    }
  }
}
