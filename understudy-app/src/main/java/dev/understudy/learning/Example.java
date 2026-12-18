package dev.understudy.learning;

import java.util.Map;

/**
 * One past human decision: what the person saw and what they decided.
 *
 * @param features input variable values, by name
 * @param label the decision, as a {@link dev.understudy.domain.Literal}
 */
public record Example(Map<String, Object> features, String label) {}
