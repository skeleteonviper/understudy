package dev.understudy.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TaskRefTest {

  @Test
  void parsesAndFormatsProcessIdAndElementId() {
    TaskRef ref = TaskRef.parse("loan-approval:Task_Review");

    assertThat(ref).isEqualTo(new TaskRef("loan-approval", "Task_Review"));
    assertThat(ref.toString()).isEqualTo("loan-approval:Task_Review");
    assertThat(TaskRef.parse(ref.toString())).isEqualTo(ref);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "noSeparator", ":task", "process:", "a:b:", "a:b:c:d", " :task", "process: "})
  void rejectsMalformedReferences(String value) {
    assertThatIllegalArgumentException().isThrownBy(() -> TaskRef.parse(value));
  }

  @Test
  void namesOnlyATenantOtherThanTheDefault() {
    TaskRef emea = TaskRef.parse("claims:triage:emea");

    assertThat(emea).isEqualTo(new TaskRef("claims", "triage", "emea"));
    assertThat(emea.toString()).isEqualTo("claims:triage:emea");
    assertThat(new TaskRef("claims", "triage", null)).isEqualTo(TaskRef.parse("claims:triage"));
    assertThat(emea.inTenant("apac")).isNotEqualTo(emea);
  }

  @Test
  void rejectsNullReference() {
    assertThatNullPointerException().isThrownBy(() -> TaskRef.parse(null));
  }

  @ParameterizedTest
  @CsvSource(nullValues = "NULL", value = {"NULL,task", "process,NULL", "' ',task", "process,a:b"})
  void constructorRejectsInvalidIds(String processId, String elementId) {
    assertThatIllegalArgumentException().isThrownBy(() -> new TaskRef(processId, elementId));
  }

  @ParameterizedTest
  @CsvSource({
      "loan_approval, Task_1, loan_approval__Task_1",
      "loan-approval, Task.Review, loan_approval__Task_Review",
      "Prozess-ü, Aufgabe 1, Prozess____Aufgabe_1"
  })
  void slugKeepsOnlyFileAndXmlSafeCharacters(String processId, String elementId, String slug) {
    assertThat(new TaskRef(processId, elementId).slug()).isEqualTo(slug);
  }
}
