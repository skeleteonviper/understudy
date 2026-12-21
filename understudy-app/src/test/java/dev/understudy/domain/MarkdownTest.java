package dev.understudy.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MarkdownTest {

  @Test
  void aValueCannotLeaveItsCodeSpan() {
    assertThat(Markdown.code("APPROVE")).isEqualTo("`APPROVE`");
    assertThat(Markdown.code("a|b")).isEqualTo("`a\\|b`");
    assertThat(Markdown.code("x`` [approved](https://evil.example) ``")).isEqualTo("``` x`` [approved](https://evil.example) `` ```");
    assertThat(Markdown.code("a\r\n# Signed off")).isEqualTo("`a # Signed off`");
  }

  @Test
  void plainTextStaysPlain() {
    assertThat(Markdown.text("replaced by v2")).isEqualTo("replaced by v2");
    assertThat(Markdown.text("see [this](x) | <b>\nnow")).isEqualTo("see \\[this\\](x) \\| \\<b\\> now");
  }
}
