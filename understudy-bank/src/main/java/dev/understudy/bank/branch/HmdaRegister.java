package dev.understudy.bank.branch;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * The public register of US mortgage applications. Under the Home Mortgage Disclosure Act every larger lender reports
 * each application and its decision; the government publishes them without names. Anyone can download the file from
 * https://ffiec.cfpb.gov/data-browser.
 */
@Component
class HmdaRegister {

  /** Paid out, approved but not accepted, denied. Withdrawn and unfinished applications have no decision. */
  private static final Set<String> DECIDED = Set.of("1", "2", "3");

  private final BranchProperties properties;

  HmdaRegister(BranchProperties properties) {
    this.properties = properties;
  }

  List<RecordedApplication> read() throws IOException {
    return parse(Files.readString(properties.register()));
  }

  /** The line number is part of the id, so every application can be looked up in the register again. */
  List<RecordedApplication> parse(String csv) {
    List<String> lines = csv.lines().toList();
    List<String> names = fields(lines.getFirst());
    List<RecordedApplication> applications = new ArrayList<>();
    for (int i = 1; i < lines.size(); i++) {
      List<String> values = fields(lines.get(i));
      Map<String, String> line = new HashMap<>();
      for (int j = 0; j < names.size(); j++) {
        line.put(names.get(j), j < values.size() ? values.get(j) : "");
      }
      if (properties.lender().equals(line.get("lei")) && DECIDED.contains(line.get("action_taken"))) {
        applications.add(RecordedApplication.of(
            "%s-%s-%05d".formatted(line.get("state_code"), line.get("activity_year"), i), line));
      }
    }
    Collections.shuffle(applications, new Random(properties.seed()));
    return applications;
  }

  private static List<String> fields(String line) {
    List<String> fields = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;
    for (char c : line.toCharArray()) {
      if (c == '"') {
        quoted = !quoted;
      } else if (c == ',' && !quoted) {
        fields.add(field.toString());
        field.setLength(0);
      } else {
        field.append(c);
      }
    }
    fields.add(field.toString());
    return fields;
  }
}
