package dev.understudy.bank;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** An application that waits for an underwriter, with everything they need to decide it. */
public record WorkItem(
    long taskKey, String applicationId, List<String> groups, OffsetDateTime waitingSince, Map<String, Object> facts) {

  static final Set<String> FACTS = Set.of("applicationId", "amount", "income", "debtRatio", "loanToValue", "purpose",
      "occupancy", "firstLien", "creditLine");
}
