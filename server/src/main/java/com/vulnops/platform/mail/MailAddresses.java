package com.vulnops.platform.mail;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.util.regex.Pattern;

/** 메일 주소와 헤더 값 검사 */
public final class MailAddresses {

  /** 이름 없는 주소 하나. 헤더를 나누는 문자는 받지 않는다. */
  private static final Pattern ADDRESS =
      Pattern.compile("^[^\\s\\p{Cntrl}@,;:<>()\"\\\\]+@[A-Za-z0-9.-]+$");

  private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\u2028\\u2029]+");

  private MailAddresses() {}

  public static boolean valid(String address) {
    if (address == null || !ADDRESS.matcher(address).matches()) {
      return false;
    }
    try {
      new InternetAddress(address, true);
      return true;
    } catch (AddressException e) {
      return false;
    }
  }

  /** 헤더에 넣을 한 줄. 줄바꿈으로 다른 헤더를 넣을 수 없게 한다. */
  public static String line(String value, int max) {
    String s = value == null ? "" : CONTROL.matcher(value).replaceAll(" ").trim();
    return s.length() <= max ? s : s.substring(0, max);
  }
}
