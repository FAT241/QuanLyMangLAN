package com.lanmanager.client.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.lanmanager.common.protocol.json.JsonCodec;
import java.util.List;
import org.junit.jupiter.api.Test;

class SessionEndNoticeTest {
  @Test
  void distinguishesRemovalBlockAndNormalEndForTheExactSession() {
    for (String reason :
        List.of("REMOVED_BY_TEACHER", "CLASS_BLOCKED", "ACCESS_REVOKED", "CLASS_ENDED")) {
      var status =
          JsonCodec.object(
              "closedSessions",
              List.of(
                  JsonCodec.object(
                      "id",
                      20,
                      "end_reason",
                      "CLASS_ENDED",
                      "class_name",
                      "Buổi khác",
                      "ended_at",
                      2000),
                  JsonCodec.object(
                      "id",
                      10,
                      "end_reason",
                      reason,
                      "class_name",
                      "Kiểm tra mạng",
                      "ended_at",
                      1000)));
      var notice = SessionEndNotice.fromStatus(status, 10);
      assertEquals(!reason.equals("CLASS_ENDED"), notice.removed());
      assertTrue(notice.message().contains("Kiểm tra mạng"));
      assertFalse(notice.message().contains("Buổi khác"));
      if (reason.equals("CLASS_BLOCKED"))
        assertTrue(notice.message().contains("chặn tham gia lại"));
      if (reason.equals("REMOVED_BY_TEACHER"))
        assertTrue(notice.message().contains("Giáo viên đã đưa bạn ra"));
    }
  }

  @Test
  void handlesOlderServerAndUnknownSessionWithoutClaimingAKick() {
    assertFalse(SessionEndNotice.fromStatus(JsonCodec.object(), 100).removed());
    assertFalse(
        SessionEndNotice.fromStatus(JsonCodec.object("closedSessions", List.of()), 100).removed());
  }
}
