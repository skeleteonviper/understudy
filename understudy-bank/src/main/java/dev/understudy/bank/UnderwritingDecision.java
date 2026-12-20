package dev.understudy.bank;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;

/** What an underwriter decides, under their own name. A customer who is refused must be told why. */
public record UnderwritingDecision(
    @NotNull Decision decision,
    @NotBlank @Pattern(regexp = "(?!decision-table$).{1,64}") String underwriter,
    List<String> reasons) {

  public enum Decision { APPROVE, DENY }

  public UnderwritingDecision {
    reasons = reasons == null ? List.of() : List.copyOf(reasons);
  }

  @AssertTrue(message = "a refusal needs at least one reason")
  boolean isExplained() {
    return decision != Decision.DENY || !reasons.isEmpty();
  }
}
