package com.lanmanager.server;

import static org.junit.jupiter.api.Assertions.*;

import com.lanmanager.common.config.ApplicationConfig;
import com.lanmanager.common.protocol.json.JsonCodec;
import com.lanmanager.server.account.AccountService.User;
import com.lanmanager.server.classroom.MonitoringService;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

@ExtendWith(PostgresTestDatabase.class)
class ClassAccessTest {
  @TempDir Path temp;
  ServerBackend server;
  User teacher, student, other;
  long classId;
  com.lanmanager.server.service.MachineRegistry.Machine machine;

  @BeforeEach
  void setup() throws Exception {
    Path config = temp.resolve("server.properties");
    Files.writeString(
        config,
        "http.port=0\nudp.port=0\nactivity.seconds=300\n" + PostgresTestDatabase.properties());
    server = new ServerBackend(new ApplicationConfig(config));
    server.accounts.createAccount("teacher", "correct-password", "Teacher", "TEACHER");
    server.accounts.createAccount("sv@example.edu", "correct-password", "Student", "STUDENT");
    server.accounts.createAccount("other", "correct-password", "Other teacher", "TEACHER");
    teacher = server.accounts.authenticate(server.accounts.login("teacher", "correct-password"));
    student =
        server.accounts.authenticate(server.accounts.login("sv@example.edu", "correct-password"));
    other = server.accounts.authenticate(server.accounts.login("other", "correct-password"));
    classId = server.classroom.startClass(teacher, "Buổi thử", "CLASS");
    machine =
        server.machines.register(
            JsonCodec.object("machineId", "pc", "machineName", "PC", "udpPort", 9879), "127.0.0.1");
  }

  @AfterEach
  void close() throws Exception {
    if (server != null) server.close();
  }

  @Test
  void emailListIsSavedBeforeAccountsExistAndEnforcedForEachClass() throws Exception {
    long restricted =
        server.classroom.startClass(
            teacher,
            "Lớp email",
            "CLASS",
            true,
            "SV@EXAMPLE.EDU; future@example.edu\nsv@example.edu");
    var roster = server.classroom.roster(teacher, restricted, server.machines);
    assertEquals(2, roster.getAsJsonArray("rows").size());
    assertEquals(2, roster.get("missing").getAsInt());
    long session = server.classroom.joinClass(student, restricted, machine);
    server.classroom.settings(teacher, restricted, true, "Giữ quyền theo email");
    assertEquals(1, server.classroom.studentStatus(student).getAsJsonArray("sessions").size());
    server.classroom.kick(teacher, session, true);
    var closed =
        server
            .classroom
            .studentStatus(student)
            .getAsJsonArray("closedSessions")
            .get(0)
            .getAsJsonObject();
    assertEquals(session, closed.get("id").getAsLong());
    assertEquals("CLASS_BLOCKED", closed.get("end_reason").getAsString());
    assertEquals("Lớp email", closed.get("class_name").getAsString());
    assertTrue(closed.get("ended_at").getAsLong() > 0);
    assertThrows(
        SecurityException.class, () -> server.classroom.joinClass(student, restricted, machine));
    server.accounts.createAccount("Future@Example.edu", "correct-password", "Future", "STUDENT");
    User future =
        server.accounts.authenticate(
            server.accounts.login("FUTURE@example.edu", "correct-password"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            server.accounts.createAccount(
                "future@EXAMPLE.edu", "correct-password", "Duplicate", "STUDENT"));
    long futureSession = server.classroom.joinClass(future, restricted, machine);
    server.classroom.kick(teacher, futureSession, false);
    assertEquals(
        "REMOVED_BY_TEACHER",
        server
            .classroom
            .studentStatus(future)
            .getAsJsonArray("closedSessions")
            .get(0)
            .getAsJsonObject()
            .get("end_reason")
            .getAsString());
    long otherClass =
        server.classroom.startClass(teacher, "Lớp khác", "CLASS", true, "another@example.edu");
    assertThrows(
        SecurityException.class, () -> server.classroom.joinClass(future, otherClass, machine));
    assertEquals(2, server.classroom.listClasses(future).size()); // Buổi mở và buổi đúng email.
    server.close();
    server = new ServerBackend(new ApplicationConfig(temp.resolve("server.properties")));
    assertEquals(
        2,
        server
            .classroom
            .roster(teacher, restricted, server.machines)
            .getAsJsonArray("rows")
            .size());
  }

  @Test
  void invalidEmailListDoesNotCreateAPartialClass() throws Exception {
    int before = server.classroom.listClasses(teacher).size();
    assertThrows(
        IllegalArgumentException.class,
        () -> server.classroom.startClass(teacher, "Sai", "CLASS", true, ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            server.classroom.startClass(teacher, "Sai", "CLASS", true, "sv@example.edu;not-email"));
    assertThrows(
        SecurityException.class,
        () -> server.classroom.startClass(student, "Sai", "CLASS", true, "sv@example.edu"));
    assertEquals(before, server.classroom.listClasses(teacher).size());
  }

  @Test
  void httpJoinUsesAuthenticatedAccountNotClaimedEmail() throws Exception {
    var http =
        new com.lanmanager.common.protocol.http.HttpTransport("127.0.0.1", server.http.port());
    var teacherHeaders =
        java.util.Map.of("X-User-Token", server.accounts.login("teacher", "correct-password"));
    var created =
        http.send(
            "POST",
            "/api/v1/classroom/classes/start",
            JsonCodec.object(
                "name",
                "Riêng tư",
                "type",
                "CLASS",
                "restricted",
                1,
                "emails",
                "allowed@example.edu"),
            teacherHeaders);
    assertEquals(201, created.status());
    long restricted = created.json().get("id").getAsLong();
    var studentHeaders =
        java.util.Map.of(
            "X-User-Token",
            server.accounts.login("sv@example.edu", "correct-password"),
            "X-Lan-Session",
            machine.sessionId());
    assertEquals(
        403,
        http.send(
                "POST",
                "/api/v1/classroom/students/join",
                JsonCodec.object(
                    "classId",
                    restricted,
                    "email",
                    "allowed@example.edu",
                    "username",
                    "allowed@example.edu"),
                studentHeaders)
            .status());
    var denied =
        assertThrows(
            com.lanmanager.common.protocol.http.ClassroomClient.RequestException.class,
            () ->
                com.lanmanager.common.protocol.http.ClassroomClient.call(
                    http,
                    "students/join",
                    JsonCodec.object("classId", restricted),
                    studentHeaders.get("X-User-Token"),
                    machine.sessionId()));
    assertFalse(denied.loginExpired());
    var expired =
        assertThrows(
            com.lanmanager.common.protocol.http.ClassroomClient.RequestException.class,
            () ->
                com.lanmanager.common.protocol.http.ClassroomClient.call(
                    http, "me", JsonCodec.object(), "expired-token", machine.sessionId()));
    assertTrue(expired.loginExpired());
    assertEquals(
        400,
        http.send(
                "POST",
                "/api/v1/classroom/classes/start",
                JsonCodec.object(
                    "name", "Sai", "type", "CLASS", "restricted", 1, "emails", "bad-email"),
                teacherHeaders)
            .status());
    assertTrue(server.classroom.studentStatus(student).getAsJsonArray("closedSessions").isEmpty());
  }

  @Test
  void membershipCountsBlockingAndOwnership() throws Exception {
    server.classroom.settings(teacher, classId, true, "Ghi chú giữ lại");
    assertTrue(server.classroom.listClasses(student).isEmpty());
    assertThrows(
        SecurityException.class, () -> server.classroom.joinClass(student, classId, machine));
    assertThrows(
        SecurityException.class,
        () -> server.classroom.setMember(other, classId, student.username(), false));
    assertThrows(
        SecurityException.class, () -> server.classroom.roster(student, classId, server.machines));
    server.classroom.setMember(teacher, classId, student.username(), false);
    assertEquals(
        1, server.classroom.roster(teacher, classId, server.machines).get("missing").getAsInt());
    long session = server.classroom.joinClass(student, classId, machine);
    assertEquals(
        1, server.classroom.roster(teacher, classId, server.machines).get("connected").getAsInt());
    assertThrows(SecurityException.class, () -> server.classroom.kick(other, session, true));
    server.classroom.kick(teacher, session, true);
    assertTrue(server.classroom.studentStatus(student).getAsJsonArray("sessions").isEmpty());
    assertThrows(
        SecurityException.class, () -> server.classroom.joinClass(student, classId, machine));
    assertEquals(
        1, server.classroom.roster(teacher, classId, server.machines).get("blocked").getAsInt());
    server.classroom.setMember(teacher, classId, student.username(), false);
    long rejoined = server.classroom.joinClass(student, classId, machine);
    server.classroom.kick(teacher, rejoined, false);
    assertEquals(
        1, server.classroom.roster(teacher, classId, server.machines).get("missing").getAsInt());
    assertTrue(server.classroom.joinClass(student, classId, machine) > rejoined);
  }

  @Test
  void closeAndRestartPreserveNotesAndViolation() throws Exception {
    long session = server.classroom.joinClass(student, classId, machine);
    server.classroom.settings(teacher, classId, false, "Ghi chú tiếng Việt");
    long violation =
        server.classroom.flagViolation(teacher, session, "Sự việc", System.currentTimeMillis());
    server.classroom.reviewViolation(teacher, violation, "CONFIRMED", 2, "Ghi chú sự việc");
    server.classroom.endClass(teacher, classId);
    server.close();
    server = null;
    server = new ServerBackend(new ApplicationConfig(temp.resolve("server.properties")));
    var roster = server.classroom.roster(teacher, classId, server.machines);
    assertEquals(
        "Ghi chú tiếng Việt", roster.getAsJsonObject("settings").get("notes").getAsString());
    assertEquals(1, roster.get("missing").getAsInt());
    assertEquals(
        "Ghi chú sự việc",
        server
            .classroom
            .report(teacher, classId)
            .getAsJsonArray("violations")
            .get(0)
            .getAsJsonObject()
            .get("note")
            .getAsString());
    assertEquals(1, server.classroom.listClasses(teacher).size());
  }

  @Test
  void liveFramesDoNotAccumulateAndAreDeniedAfterKick() throws Exception {
    long session = server.classroom.joinClass(student, classId, machine);
    var monitoring =
        new MonitoringService(
            server.classroom,
            server.machines,
            server.requests,
            server.classroomDatabase,
            temp.resolve("evidence"));
    for (int i = 0; i < 105; i++) {
      String id = monitoring.request(teacher, session, "GET_LIVE_SCREEN", JsonCodec.object());
      var command = server.requests.poll(machine.sessionId());
      assertNotNull(command);
      server.requests.result(
          machine.sessionId(),
          JsonCodec.object(
              "commandId",
              command.get("commandId").getAsString(),
              "ok",
              true,
              "payload",
              JsonCodec.object("capturedAt", System.currentTimeMillis())));
      assertEquals("COMPLETED", monitoring.result(teacher, id).get("status").getAsString());
    }
    String pending = monitoring.request(teacher, session, "GET_LIVE_SCREEN", JsonCodec.object());
    server.classroom.kick(teacher, session, true);
    assertThrows(IllegalArgumentException.class, () -> monitoring.result(teacher, pending));
    assertThrows(
        IllegalArgumentException.class,
        () -> monitoring.request(teacher, session, "GET_LIVE_SCREEN", JsonCodec.object()));
  }

  @Test
  void accessRoutesValidateInputAndRejectOtherTeachersOverHttp() throws Exception {
    var http =
        new com.lanmanager.common.protocol.http.HttpTransport("127.0.0.1", server.http.port());
    String token = server.accounts.login("teacher", "correct-password");
    String otherToken = server.accounts.login("other", "correct-password");
    var headers = java.util.Map.of("X-User-Token", token);
    assertEquals(
        400,
        http.send(
                "POST",
                "/api/v1/classroom/classes/settings",
                JsonCodec.object("classId", classId, "restricted", 1),
                headers)
            .status());
    assertEquals(
        403,
        http.send(
                "POST",
                "/api/v1/classroom/classes/member",
                JsonCodec.object("classId", classId, "username", student.username(), "blocked", 0),
                java.util.Map.of("X-User-Token", otherToken))
            .status());
    assertEquals(
        200,
        http.send(
                "POST",
                "/api/v1/classroom/classes/member",
                JsonCodec.object("classId", classId, "username", student.username(), "blocked", 0),
                headers)
            .status());
    assertEquals(
        200,
        http.send(
                "POST",
                "/api/v1/classroom/classes/settings",
                JsonCodec.object("classId", classId, "restricted", 1, "notes", ""),
                headers)
            .status());
    long session = server.classroom.joinClass(student, classId, machine);
    assertEquals(
        201,
        http.send(
                "POST",
                "/api/v1/classroom/monitor/request",
                JsonCodec.object("studentSessionId", session, "type", "GET_LIVE_SCREEN"),
                headers)
            .status());
    assertEquals(
        200,
        http.send(
                "POST",
                "/api/v1/classroom/students/kick",
                JsonCodec.object("studentSessionId", session, "blocked", 1),
                headers)
            .status());
    assertEquals(
        1,
        http.send(
                "POST",
                "/api/v1/classroom/classes/roster",
                JsonCodec.object("classId", classId),
                headers)
            .json()
            .get("blocked")
            .getAsInt());
    assertTrue(server.classroom.studentStatus(student).getAsJsonArray("sessions").isEmpty());
  }
}
