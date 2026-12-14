package com.lanmanager.client.ui;

import com.google.gson.*;

/** Chỉ thông báo lý do của phiên đang mở, không nhắc lại phiên cũ. */
record SessionEndNotice(String title, String message, boolean removed) {
  static SessionEndNotice fromStatus(JsonObject status, long sessionId) {
    JsonArray closed = status.getAsJsonArray("closedSessions");
    if (closed != null)
      for (JsonElement item : closed) {
        JsonObject row = item.getAsJsonObject();
        if (row.get("id").getAsLong() != sessionId) continue;
        String reason =
            row.get("end_reason").isJsonNull() ? "" : row.get("end_reason").getAsString();
        boolean removed =
            java.util.Set.of("REMOVED_BY_TEACHER", "CLASS_BLOCKED", "ACCESS_REVOKED")
                .contains(reason);
        String message =
            switch (reason) {
              case "REMOVED_BY_TEACHER" ->
                  "Giáo viên đã đưa bạn ra khỏi buổi. Bạn có thể tham gia lại nếu được giáo viên"
                      + " cho phép.";
              case "CLASS_BLOCKED" ->
                  "Giáo viên đã đưa bạn ra khỏi buổi và chặn tham gia lại. Hãy liên hệ giáo viên để"
                      + " được mở quyền.";
              case "ACCESS_REVOKED" ->
                  "Giáo viên đã thu hồi quyền tham gia của bạn. Hãy liên hệ giáo viên để kiểm tra"
                      + " danh sách lớp.";
              case "CLASS_ENDED" -> "Giáo viên đã kết thúc buổi.";
              case "CONNECTION_LOST" ->
                  "Phiên tham gia đã đóng do mất kết nối. Bạn có thể chọn lại buổi để tham gia.";
              case "SERVER_INTERRUPTED" -> "Máy chủ đã khởi động lại. Bạn cần tham gia lại buổi.";
              default -> "Phiên tham gia đã kết thúc.";
            };
        String time =
            java.time.Instant.ofEpochMilli(row.get("ended_at").getAsLong())
                .atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy"));
        return new SessionEndNotice(
            removed ? "Bạn đã bị đưa ra khỏi buổi" : "Buổi tham gia đã đóng",
            "Buổi: "
                + row.get("class_name").getAsString()
                + "\nThời điểm: "
                + time
                + "\n\n"
                + message,
            removed);
      }
    return new SessionEndNotice(
        "Buổi tham gia đã đóng", "Phiên tham gia đã kết thúc. Vui lòng chọn lại buổi.", false);
  }
}
