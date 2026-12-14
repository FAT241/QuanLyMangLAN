package com.lanmanager.common.validation;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Danh sách email dùng làm tên đăng nhập của tài khoản sinh viên. */
public final class ClassEmailList {
  private ClassEmailList() {}

  public record Parsed(List<String> emails, List<String> invalid, int duplicates) {
    public void requireValid() {
      if (!invalid.isEmpty())
        throw new IllegalArgumentException(
            "Email không hợp lệ (tối đa 50 ký tự): "
                + String.join(", ", invalid.stream().limit(5).toList()));
      if (emails.isEmpty()) throw new IllegalArgumentException("Hãy nhập ít nhất một email.");
    }
  }

  public static Parsed parse(String text) {
    if (text == null || text.length() > 64000)
      throw new IllegalArgumentException("Danh sách email tối đa 64.000 ký tự.");
    var emails = new LinkedHashSet<String>();
    var invalid = new LinkedHashSet<String>();
    int duplicates = 0;
    for (String item : text.replace("\uFEFF", "").split("[\\s,;]+")) {
      if (item.isBlank()) continue;
      String email = item.toLowerCase(Locale.ROOT);
      if (!validEmail(email)) invalid.add(item);
      else if (!emails.add(email)) duplicates++;
    }
    return new Parsed(List.copyOf(emails), List.copyOf(invalid), duplicates);
  }

  private static boolean validEmail(String email) {
    if (email.length() > 50 || !email.matches("[a-z0-9_+.-]+@[a-z0-9.-]+\\.[a-z]{2,}"))
      return false;
    String local = email.substring(0, email.indexOf('@'));
    if (local.startsWith(".") || local.endsWith(".") || local.contains("..")) return false;
    for (String label : email.substring(email.indexOf('@') + 1).split("\\.", -1))
      if (label.isEmpty() || label.startsWith("-") || label.endsWith("-")) return false;
    return true;
  }
}
