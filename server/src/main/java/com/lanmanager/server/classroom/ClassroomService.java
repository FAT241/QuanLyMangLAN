package com.lanmanager.server.classroom;

import com.google.gson.*;
import com.lanmanager.common.protocol.json.JsonCodec;
import com.lanmanager.common.validation.ClassEmailList;
import com.lanmanager.server.account.AccountService;
import com.lanmanager.server.account.AccountService.User;
import com.lanmanager.server.service.MachineRegistry;
import com.lanmanager.server.storage.ClassroomDatabase;
import java.sql.SQLException;
import java.util.Set;

/** Nghiệp vụ buổi học, phiên sinh viên và ghi nhận sự việc. */
public final class ClassroomService {
  private final ClassroomDatabase database;

  public ClassroomService(ClassroomDatabase database) throws SQLException {
    this.database = database;
    database.execute(
        "UPDATE student_sessions SET ended_at=?,end_reason='SERVER_INTERRUPTED' WHERE ended_at IS"
            + " NULL",
        System.currentTimeMillis());
  }

  public synchronized long startClass(User teacher, String name, String type) throws SQLException {
    return startClass(teacher, name, type, false, "");
  }

  public synchronized long startClass(
      User teacher, String name, String type, boolean restricted, String emailText)
      throws SQLException {
    AccountService.requireTeacher(teacher);
    if (name.isBlank() || name.length() > 200 || !Set.of("CLASS", "EXAM").contains(type))
      throw new IllegalArgumentException("Tên hoặc loại buổi không hợp lệ");
    var parsed = ClassEmailList.parse(emailText);
    if (restricted || !emailText.isBlank()) parsed.requireValid();
    long[] created = new long[1];
    database.transaction(
        () -> {
          created[0] =
              database.insert(
                  "INSERT INTO class_sessions(name,type,teacher_id,started_at,restricted)"
                      + " VALUES(?,?,?,?,?)",
                  name.trim(),
                  type,
                  teacher.id(),
                  System.currentTimeMillis(),
                  restricted ? 1 : 0);
          for (String email : parsed.emails()) {
            // Không cấp quyền nếu hai tài khoản cũ dùng cùng email khác chữ hoa/thường.
            if (database.query("SELECT id FROM accounts WHERE lower(username)=?", email).size() > 1)
              throw new IllegalArgumentException("Email đang trùng ở nhiều tài khoản: " + email);
            database.execute(
                "INSERT INTO class_email_members(class_id,email) VALUES(?,?)", created[0], email);
          }
        });
    return created[0];
  }

  public synchronized void endClass(User teacher, long id) throws SQLException {
    requireClassTeacher(teacher, id);
    long now = System.currentTimeMillis();
    database.transaction(
        () -> {
          database.execute(
              "UPDATE class_sessions SET ended_at=? WHERE id=? AND ended_at IS NULL", now, id);
          database.execute(
              "UPDATE student_sessions SET ended_at=?,end_reason='CLASS_ENDED' WHERE class_id=? AND"
                  + " ended_at IS NULL",
              now,
              id);
          database.execute(
              "UPDATE exam_attempts SET closed_at=?,end_reason='CLASS_ENDED' WHERE class_id=? AND"
                  + " closed_at IS NULL",
              now,
              id);
        });
  }

  /** Xóa hẳn buổi học và toàn bộ dữ liệu tham gia, làm bài, hoạt động, đánh dấu liên quan. */
  public synchronized void deleteClass(User teacher, long id) throws SQLException {
    database.transaction(
        () -> {
          requireClassTeacher(teacher, id);
          database.execute(
              "DELETE FROM evidence WHERE violation_id IN"
                  + " (SELECT v.id FROM violations v JOIN student_sessions s"
                  + " ON s.id=v.student_session_id WHERE s.class_id=?)",
              id);
          database.execute(
              "DELETE FROM teacher_actions WHERE violation_id IN"
                  + " (SELECT v.id FROM violations v JOIN student_sessions s"
                  + " ON s.id=v.student_session_id WHERE s.class_id=?)",
              id);
          database.execute(
              "DELETE FROM violations WHERE student_session_id IN"
                  + " (SELECT id FROM student_sessions WHERE class_id=?)",
              id);
          database.execute(
              "DELETE FROM rule_alerts WHERE rule_id IN"
                  + " (SELECT id FROM monitor_rules WHERE class_id=?)"
                  + " OR activity_id IN (SELECT a.id FROM activity_records a"
                  + " JOIN student_sessions s ON s.id=a.student_session_id WHERE s.class_id=?)",
              id,
              id);
          database.execute(
              "DELETE FROM rule_scan_offsets WHERE rule_id IN"
                  + " (SELECT id FROM monitor_rules WHERE class_id=?)"
                  + " OR student_session_id IN"
                  + " (SELECT id FROM student_sessions WHERE class_id=?)",
              id,
              id);
          database.execute(
              "DELETE FROM activity_records WHERE student_session_id IN"
                  + " (SELECT id FROM student_sessions WHERE class_id=?)",
              id);
          database.execute(
              "DELETE FROM system_errors WHERE student_session_id IN"
                  + " (SELECT id FROM student_sessions WHERE class_id=?)",
              id);
          database.execute(
              "DELETE FROM control_actions WHERE student_session_id IN"
                  + " (SELECT id FROM student_sessions WHERE class_id=?)",
              id);
          database.execute("DELETE FROM exam_attempts WHERE class_id=?", id);
          database.execute("DELETE FROM student_sessions WHERE class_id=?", id);
          database.execute("DELETE FROM monitor_rules WHERE class_id=?", id);
          database.execute("DELETE FROM class_sessions WHERE id=?", id);
        });
  }

  public synchronized long joinClass(User student, long classId, MachineRegistry.Machine machine)
      throws SQLException {
    if (!student.role().equals("STUDENT"))
      throw new SecurityException("Chỉ tài khoản sinh viên được tham gia");
    if (machine == null || !machine.online())
      throw new SecurityException("Máy con chưa đăng ký hoặc mất kết nối");
    if (database
        .query(
            "SELECT c.id FROM class_sessions c LEFT JOIN class_members m ON m.class_id=c.id AND"
                + " m.account_id=? WHERE c.id=? AND COALESCE(m.blocked,0)=0 AND (c.restricted=0 OR"
                + " m.account_id IS NOT NULL OR EXISTS (SELECT 1 FROM class_email_members e JOIN"
                + " accounts a ON lower(a.username)=e.email WHERE e.class_id=c.id AND a.id=?))",
            student.id(),
            classId,
            student.id())
        .isEmpty())
      throw new SecurityException("Bạn chưa được cấp quyền hoặc đã bị chặn khỏi buổi này");
    if (database
        .query("SELECT id FROM class_sessions WHERE id=? AND ended_at IS NULL", classId)
        .isEmpty()) throw new IllegalArgumentException("Buổi học không mở");
    if (!database
        .query(
            "SELECT id FROM student_sessions WHERE ended_at IS NULL AND (account_id=? OR"
                + " machine_id=?)",
            student.id(),
            machine.id())
        .isEmpty())
      throw new IllegalStateException("Sinh viên hoặc máy đã có phiên; kết thúc phiên cũ trước");
    long now = System.currentTimeMillis();
    long[] joined = new long[1];
    database.transaction(
        () -> {
          database.execute(
              "INSERT INTO class_members(class_id,account_id) VALUES(?,?) ON CONFLICT DO NOTHING",
              classId,
              student.id());
          joined[0] =
              database.insert(
                  "INSERT INTO"
                      + " student_sessions(account_id,machine_id,agent_session,class_id,signed_in_at,last_seen_at)"
                      + " VALUES(?,?,?,?,?,?)",
                  student.id(),
                  machine.id(),
                  machine.sessionId(),
                  classId,
                  now,
                  now);
        });
    return joined[0];
  }

  public synchronized void leaveClass(User student, long id) throws SQLException {
    requireStudentSession(student, id);
    database.execute(
        "UPDATE student_sessions SET ended_at=?,end_reason='SIGNED_OUT' WHERE id=? AND ended_at IS"
            + " NULL",
        System.currentTimeMillis(),
        id);
  }

  public synchronized void checkStudentConnections(MachineRegistry machines) throws SQLException {
    for (var item : database.query("SELECT * FROM student_sessions WHERE ended_at IS NULL")) {
      var row = item.getAsJsonObject();
      var machine = machines.get(row.get("machine_id").getAsString());
      long id = row.get("id").getAsLong();
      if (machine == null
          || !machine.online()
          || !row.get("agent_session").getAsString().equals(machine.sessionId())) {
        database.execute(
            "UPDATE student_sessions SET ended_at=?,end_reason='CONNECTION_LOST' WHERE id=?",
            System.currentTimeMillis(),
            id);
      } else
        database.execute(
            "UPDATE student_sessions SET last_seen_at=? WHERE id=?", machine.lastSeen(), id);
    }
  }

  public synchronized long recordActivity(User student, long sessionId, JsonObject body)
      throws SQLException {
    requireStudentSession(student, sessionId);
    String kind = JsonCodec.requiredText(body, "kind", 20),
        key = JsonCodec.requiredText(body, "sourceKey", 200),
        details = JsonCodec.requiredText(body, "details", 8000);
    if (!Set.of("WEB", "PROCESS").contains(kind))
      throw new IllegalArgumentException("Loại hoạt động sai");
    long sourceAt =
        JsonCodec.requiredLong(body, "sourceAt", 0, System.currentTimeMillis() + 300000);
    var session =
        database
            .query("SELECT signed_in_at FROM student_sessions WHERE id=?", sessionId)
            .get(0)
            .getAsJsonObject();
    if (sourceAt < session.get("signed_in_at").getAsLong())
      throw new IllegalArgumentException("Hoạt động nằm ngoài phiên");
    database.execute(
        "INSERT INTO"
            + " activity_records(student_session_id,kind,source_key,details,source_at,observed_at)"
            + " VALUES(?,?,?,?,?,?) ON CONFLICT(student_session_id,kind,source_key) DO NOTHING",
        sessionId,
        kind,
        key,
        details,
        sourceAt,
        System.currentTimeMillis());
    return database
        .query(
            "SELECT id FROM activity_records WHERE student_session_id=? AND kind=? AND"
                + " source_key=?",
            sessionId,
            kind,
            key)
        .get(0)
        .getAsJsonObject()
        .get("id")
        .getAsLong();
  }

  public synchronized long flagViolation(
      User teacher, long sessionId, String details, long occurredAt) throws SQLException {
    requireSessionTeacher(teacher, sessionId);
    long now = System.currentTimeMillis();
    var session =
        database
            .query("SELECT signed_in_at,ended_at FROM student_sessions WHERE id=?", sessionId)
            .get(0)
            .getAsJsonObject();
    long end = session.get("ended_at").isJsonNull() ? now : session.get("ended_at").getAsLong();
    if (details.isBlank()
        || details.length() > 8000
        || occurredAt < session.get("signed_in_at").getAsLong()
        || occurredAt > end)
      throw new IllegalArgumentException("Sự việc phải nằm trong phiên sinh viên");
    final long[] id = new long[1];
    database.transaction(
        () -> {
          id[0] =
              database.insert(
                  "INSERT INTO"
                      + " violations(student_session_id,details,occurred_at,teacher_id,updated_at)"
                      + " VALUES(?,?,?,?,?)",
                  sessionId,
                  details,
                  occurredAt,
                  teacher.id(),
                  now);
          database.execute(
              "INSERT INTO teacher_actions(teacher_id,violation_id,action,new_value,at)"
                  + " VALUES(?,?,'FLAG',?,?)",
              teacher.id(),
              id[0],
              details,
              now);
        });
    return id[0];
  }

  public synchronized void reviewViolation(
      User teacher, long violationId, String status, int points, String note) throws SQLException {
    JsonArray rows = database.query("SELECT * FROM violations WHERE id=?", violationId);
    if (rows.isEmpty()) throw new IllegalArgumentException("Không có đánh dấu này");
    JsonObject before = rows.get(0).getAsJsonObject();
    requireSessionTeacher(teacher, before.get("student_session_id").getAsLong());
    if (!Set.of("CONFIRMED", "DISMISSED").contains(status)
        || points < 0
        || points > 100
        || (status.equals("DISMISSED") && points != 0)
        || note.isBlank()
        || note.length() > 2000)
      throw new IllegalArgumentException("Điểm trừ/ghi chú không hợp lệ");
    long now = System.currentTimeMillis();
    database.transaction(
        () -> {
          database.execute(
              "UPDATE violations SET status=?,penalty_points=?,note=?,updated_at=? WHERE id=?",
              status,
              points,
              note,
              now,
              violationId);
          database.execute(
              "INSERT INTO"
                  + " teacher_actions(teacher_id,violation_id,action,previous_value,new_value,at)"
                  + " VALUES(?,?,'REVIEW',?,?,?)",
              teacher.id(),
              violationId,
              before.toString(),
              JsonCodec.object("status", status, "points", points, "note", note).toString(),
              now);
        });
  }

  public synchronized void recordError(
      User student, long sessionId, String code, String message, boolean resolved)
      throws SQLException {
    requireStudentSession(student, sessionId);
    long now = System.currentTimeMillis();
    if (!code.matches("[A-Z_]{2,60}") || message.isBlank() || message.length() > 2000)
      throw new IllegalArgumentException("Thông tin lỗi không hợp lệ");
    if (resolved)
      database.execute(
          "UPDATE system_errors SET resolved_at=? WHERE student_session_id=? AND code=? AND"
              + " resolved_at IS NULL",
          now,
          sessionId,
          code);
    else {
      int count =
          database.execute(
              "UPDATE system_errors SET"
                  + " message=?,last_seen_at=?,occurrence_count=occurrence_count+1 WHERE"
                  + " student_session_id=? AND code=? AND resolved_at IS NULL",
              message,
              now,
              sessionId,
              code);
      if (count == 0)
        database.execute(
            "INSERT INTO system_errors(student_session_id,code,message,first_seen_at,last_seen_at)"
                + " VALUES(?,?,?,?,?)",
            sessionId,
            code,
            message,
            now,
            now);
    }
  }

  public synchronized JsonObject report(User teacher, long classId) throws SQLException {
    return new ClassroomReportService(database, this).report(teacher, classId);
  }

  public synchronized JsonArray listClasses(User user) throws SQLException {
    return user.role().equals("TEACHER")
        ? database.query(
            "SELECT * FROM class_sessions WHERE teacher_id=? ORDER BY id DESC", user.id())
        : database.query(
            "SELECT c.id,c.name,c.type,c.started_at,c.ended_at FROM class_sessions c LEFT JOIN"
                + " class_members m ON m.class_id=c.id AND m.account_id=? WHERE c.ended_at IS NULL"
                + " AND COALESCE(m.blocked,0)=0 AND (c.restricted=0 OR m.account_id IS NOT NULL OR"
                + " EXISTS (SELECT 1 FROM class_email_members e JOIN accounts a ON"
                + " lower(a.username)=e.email WHERE e.class_id=c.id AND a.id=?)) ORDER BY c.id"
                + " DESC",
            user.id(),
            user.id());
  }

  public synchronized JsonObject roster(User teacher, long classId, MachineRegistry machines)
      throws SQLException {
    requireClassTeacher(teacher, classId);
    JsonArray rows =
        database.query(
            "SELECT a.id,a.username,a.full_name,COALESCE(m.blocked,0) AS blocked, s.id AS"
                + " student_session_id,s.machine_id,s.agent_session FROM accounts a LEFT JOIN"
                + " class_members m ON m.account_id=a.id AND m.class_id=? LEFT JOIN"
                + " student_sessions s ON s.account_id=a.id AND s.class_id=? AND s.ended_at IS NULL"
                + " WHERE a.role='STUDENT' AND (m.account_id IS NOT NULL OR s.id IS NOT NULL"
                + " OR EXISTS(SELECT 1 FROM class_email_members e WHERE e.class_id=?"
                + " AND e.email=lower(a.username))) ORDER"
                + " BY a.full_name",
            classId,
            classId,
            classId);
    int connected = 0, blocked = 0;
    for (var entry : rows) {
      var row = entry.getAsJsonObject();
      boolean denied = row.get("blocked").getAsInt() == 1;
      var machine =
          row.get("machine_id").isJsonNull()
              ? null
              : machines.get(row.get("machine_id").getAsString());
      boolean online =
          !denied
              && machine != null
              && machine.online()
              && machine.sessionId().equals(row.get("agent_session").getAsString());
      row.addProperty("connection", denied ? "Đã chặn" : online ? "Đã kết nối" : "Chưa kết nối");
      if (online) connected++;
      if (denied) blocked++;
    }
    for (var pending :
        database.query(
            "SELECT e.email FROM class_email_members e WHERE e.class_id=? AND NOT EXISTS"
                + " (SELECT 1 FROM accounts a WHERE lower(a.username)=e.email AND a.role='STUDENT')"
                + " ORDER BY e.email",
            classId)) {
      rows.add(
          JsonCodec.object(
              "id",
              null,
              "full_name",
              "Chưa có tài khoản",
              "username",
              pending.getAsJsonObject().get("email").getAsString(),
              "blocked",
              0,
              "connection",
              "Chưa có tài khoản"));
    }
    var settings =
        database
            .query("SELECT restricted,notes,ended_at FROM class_sessions WHERE id=?", classId)
            .get(0);
    return JsonCodec.object(
        "rows",
        rows,
        "connected",
        connected,
        "missing",
        rows.size() - connected - blocked,
        "blocked",
        blocked,
        "settings",
        settings);
  }

  public synchronized void setMember(User teacher, long classId, String username, boolean blocked)
      throws SQLException {
    requireClassTeacher(teacher, classId);
    var accounts =
        database.query(
            "SELECT id FROM accounts WHERE username=? AND role='STUDENT'", username.trim());
    if (accounts.isEmpty())
      throw new IllegalArgumentException(
          "Chưa có tài khoản sinh viên với email/tên đăng nhập này. Tạo tài khoản trước.");
    long accountId = accounts.get(0).getAsJsonObject().get("id").getAsLong();
    database.transaction(
        () -> {
          database.execute(
              "INSERT INTO class_members(class_id,account_id,blocked) VALUES(?,?,?)"
                  + " ON CONFLICT(class_id,account_id) DO UPDATE SET blocked=EXCLUDED.blocked",
              classId,
              accountId,
              blocked ? 1 : 0);
          if (blocked)
            database.execute(
                "UPDATE student_sessions SET ended_at=?,end_reason='CLASS_BLOCKED'"
                    + " WHERE class_id=? AND account_id=? AND ended_at IS NULL",
                System.currentTimeMillis(),
                classId,
                accountId);
        });
  }

  public synchronized void kick(User teacher, long sessionId, boolean block) throws SQLException {
    requireSessionTeacher(teacher, sessionId);
    var row =
        database
            .query(
                "SELECT s.class_id,a.username FROM student_sessions s JOIN accounts a ON"
                    + " a.id=s.account_id WHERE s.id=?",
                sessionId)
            .get(0)
            .getAsJsonObject();
    if (block)
      setMember(teacher, row.get("class_id").getAsLong(), row.get("username").getAsString(), true);
    else
      database.execute(
          "UPDATE student_sessions SET ended_at=?,end_reason='REMOVED_BY_TEACHER' WHERE id=? AND"
              + " ended_at IS NULL",
          System.currentTimeMillis(),
          sessionId);
  }

  public synchronized void settings(User teacher, long classId, boolean restricted, String notes)
      throws SQLException {
    requireClassTeacher(teacher, classId);
    if (notes.length() > 8000) throw new IllegalArgumentException("Ghi chú tối đa 8000 ký tự");
    database.transaction(
        () -> {
          database.execute(
              "UPDATE class_sessions SET restricted=?,notes=? WHERE id=?",
              restricted ? 1 : 0,
              notes,
              classId);
          if (restricted)
            database.execute(
                "UPDATE student_sessions s SET ended_at=?,end_reason='ACCESS_REVOKED' WHERE"
                    + " class_id=? AND ended_at IS NULL AND NOT EXISTS(SELECT 1 FROM class_members"
                    + " m WHERE m.class_id=s.class_id AND m.account_id=s.account_id AND"
                    + " m.blocked=0) AND NOT EXISTS(SELECT 1 FROM class_email_members e"
                    + " JOIN accounts a ON lower(a.username)=e.email WHERE e.class_id=s.class_id"
                    + " AND a.id=s.account_id)",
                System.currentTimeMillis(),
                classId);
        });
  }

  public record MonitoredMachine(String machineId, String agentSession) {}

  public synchronized MonitoredMachine requireMonitoredMachine(User teacher, long sessionId)
      throws SQLException {
    requireSessionTeacher(teacher, sessionId);
    var rows =
        database.query(
            "SELECT machine_id,agent_session FROM student_sessions WHERE id=? AND ended_at IS NULL",
            sessionId);
    if (rows.isEmpty()) throw new IllegalArgumentException("Phiên đã kết thúc");
    var row = rows.get(0).getAsJsonObject();
    return new MonitoredMachine(
        row.get("machine_id").getAsString(), row.get("agent_session").getAsString());
  }

  public synchronized void signOutStudent(User user) throws SQLException {
    if (user.role().equals("STUDENT"))
      database.execute(
          "UPDATE student_sessions SET ended_at=?,end_reason='SIGNED_OUT' WHERE account_id=? AND"
              + " ended_at IS NULL",
          System.currentTimeMillis(),
          user.id());
  }

  public synchronized long requireViolationSession(User teacher, long violationId)
      throws SQLException {
    var rows = database.query("SELECT student_session_id FROM violations WHERE id=?", violationId);
    if (rows.isEmpty()) throw new IllegalArgumentException("Không có đánh dấu");
    long sessionId = rows.get(0).getAsJsonObject().get("student_session_id").getAsLong();
    requireSessionTeacher(teacher, sessionId);
    return sessionId;
  }

  public synchronized JsonObject studentStatus(User student) throws SQLException {
    var rows =
        database.query(
            "SELECT id,class_id,machine_id,signed_in_at FROM student_sessions WHERE account_id=?"
                + " AND ended_at IS NULL",
            student.id());
    return JsonCodec.object(
        "sessions",
        rows,
        "closedSessions",
        database.query(
            "SELECT s.id,s.class_id,s.machine_id,s.ended_at,s.end_reason,c.name AS class_name"
                + " FROM student_sessions s JOIN class_sessions c ON c.id=s.class_id"
                + " WHERE s.account_id=? AND s.ended_at IS NOT NULL ORDER BY s.id DESC LIMIT 50",
            student.id()),
        "attempts",
        database.query(
            "SELECT * FROM exam_attempts WHERE account_id=? ORDER BY id DESC LIMIT 50",
            student.id()));
  }

  void requireClassTeacher(User teacher, long classId) throws SQLException {
    AccountService.requireTeacher(teacher);
    if (database
        .query("SELECT id FROM class_sessions WHERE id=? AND teacher_id=?", classId, teacher.id())
        .isEmpty()) throw new SecurityException("Không có quyền với buổi này");
  }

  void requireSessionTeacher(User teacher, long sessionId) throws SQLException {
    var rows = database.query("SELECT class_id FROM student_sessions WHERE id=?", sessionId);
    if (rows.isEmpty()) throw new IllegalArgumentException("Không có phiên sinh viên");
    requireClassTeacher(teacher, rows.get(0).getAsJsonObject().get("class_id").getAsLong());
  }

  void requireStudentSession(User student, long sessionId) throws SQLException {
    if (!student.role().equals("STUDENT")
        || database
            .query(
                "SELECT s.id FROM student_sessions s JOIN class_sessions c ON c.id=s.class_id WHERE"
                    + " s.id=? AND s.account_id=? AND s.ended_at IS NULL AND c.ended_at IS NULL",
                sessionId,
                student.id())
            .isEmpty()) throw new SecurityException("Phiên sinh viên không hợp lệ");
  }
}
