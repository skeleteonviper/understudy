package dev.understudy.domain;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes values from processes and people into Markdown that others sign off, so that no value can add a link, a
 * mention, a heading or a table cell of its own.
 */
public final class Markdown {

  private static final Pattern BACKTICKS = Pattern.compile("`+");
  private static final Pattern SPECIAL = Pattern.compile("[\\\\`*_\\[\\]<>|#!~&]");
  private static final Pattern LINE_BREAKS = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]+");

  private Markdown() {}

  /** An inline code span, also inside a table: its fence is longer than any run of backticks in the text. */
  public static String code(String text) {
    String line = LINE_BREAKS.matcher(text).replaceAll(" ").replace("|", "\\|");
    int longest = 0;
    for (Matcher run = BACKTICKS.matcher(line); run.find(); ) {
      longest = Math.max(longest, run.end() - run.start());
    }
    String fence = "`".repeat(longest + 1);
    String space = longest == 0 ? "" : " ";
    return fence + space + line + space + fence;
  }

  /** Plain text on one line, also inside a table. */
  public static String text(String text) {
    return SPECIAL.matcher(LINE_BREAKS.matcher(text).replaceAll(" ")).replaceAll("\\\\$0");
  }
}
