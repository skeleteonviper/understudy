package dev.understudy.reader;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * A question a language model answers about a free-text variable. The answer becomes an ordinary input: the model only
 * reads, the decision itself stays in rules people can check.
 *
 * @param from the variable that holds the text
 * @param question what to find out, in plain words
 * @param answers the only answers allowed; anything else counts as "not answered" and a person decides
 */
public record Reading(
    @NotBlank String from, @NotBlank String question, @Size(min = 2, max = 20) List<@NotBlank String> answers) {

  public Reading {
    answers = answers == null ? List.of() : List.copyOf(answers);
  }
}
