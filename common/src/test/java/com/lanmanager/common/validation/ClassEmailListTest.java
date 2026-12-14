package com.lanmanager.common.validation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class ClassEmailListTest {
  @Test
  void parsesPastedEmailsAndCountsDuplicates() {
    var parsed =
        ClassEmailList.parse(
            "\uFEFFPhat@school.edu.vn; nhu@school.edu.vn\n"
                + "PHAT@SCHOOL.EDU.VN, third@school.edu.vn\t");
    parsed.requireValid();
    assertEquals(
        List.of("phat@school.edu.vn", "nhu@school.edu.vn", "third@school.edu.vn"), parsed.emails());
    assertEquals(1, parsed.duplicates());
  }

  @Test
  void refusesInvalidEntriesInsteadOfSilentlySkippingThem() {
    for (String invalid :
        List.of(
            "name",
            "a@school",
            "a@@school.edu",
            "a..b@school.edu",
            "a@-school.edu",
            "a@school..edu",
            "x".repeat(45) + "@school.edu")) {
      var parsed = ClassEmailList.parse("valid@school.edu\n" + invalid);
      assertEquals(List.of(invalid), parsed.invalid());
      assertThrows(IllegalArgumentException.class, parsed::requireValid);
    }
    assertThrows(
        IllegalArgumentException.class, () -> ClassEmailList.parse(" , ; ").requireValid());
    assertThrows(IllegalArgumentException.class, () -> ClassEmailList.parse("x".repeat(64001)));
  }
}
