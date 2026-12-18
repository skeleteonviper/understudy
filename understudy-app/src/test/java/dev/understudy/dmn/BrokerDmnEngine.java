package dev.understudy.dmn;

import io.camunda.zeebe.dmn.DecisionEngine;
import io.camunda.zeebe.dmn.DecisionEngineFactory;
import io.camunda.zeebe.dmn.DecisionEvaluationResult;
import io.camunda.zeebe.dmn.ParsedDecisionRequirementsGraph;
import io.camunda.zeebe.msgpack.spec.MsgPackReader;
import io.camunda.zeebe.msgpack.spec.MsgPackToken;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.agrona.DirectBuffer;

/**
 * The DMN engine embedded in the Zeebe broker (dmn-scala + FEEL, exactly as Camunda 8 runs it),
 * wrapped for tests: parse a generated DMN, evaluate it, and read the MessagePack result back as
 * plain Java values.
 */
final class BrokerDmnEngine {

  private static final DecisionEngine ENGINE = DecisionEngineFactory.createDecisionEngine();

  private final ParsedDecisionRequirementsGraph drg;

  private BrokerDmnEngine(ParsedDecisionRequirementsGraph drg) {
    this.drg = drg;
  }

  /** Parses the DMN the way the broker does on deployment; fails if the broker would reject it. */
  static BrokerDmnEngine deploy(String dmnXml) {
    ParsedDecisionRequirementsGraph drg =
        ENGINE.parse(new ByteArrayInputStream(dmnXml.getBytes(StandardCharsets.UTF_8)));
    if (!drg.isValid()) {
      throw new AssertionError("Broker rejected the DMN: " + drg.getFailureMessage() + "\n" + dmnXml);
    }
    return new BrokerDmnEngine(drg);
  }

  /**
   * Evaluates a decision with the given process variables (a missing key is an absent variable).
   *
   * @return the decision's output context, e.g. {@code {decision=..., confidence=..., rule=...}};
   *     null when no rule matched
   */
  @SuppressWarnings("unchecked")
  Map<String, Object> evaluate(String decisionId, Map<String, Object> variables) {
    Map<String, Object> context = new HashMap<>(variables);
    DecisionEvaluationResult result = ENGINE.evaluateDecisionById(drg, decisionId, () -> context);
    if (result.isFailure()) {
      throw new AssertionError("Evaluation failed for " + variables + ": " + result.getFailureMessage());
    }
    return (Map<String, Object>) read(result.getOutput());
  }

  private static Object read(DirectBuffer buffer) {
    MsgPackReader reader = new MsgPackReader();
    reader.wrap(buffer, 0, buffer.capacity());
    return readValue(reader);
  }

  private static Object readValue(MsgPackReader reader) {
    MsgPackToken token = reader.readToken();
    return switch (token.getType()) {
      case NIL -> null;
      case BOOLEAN -> token.getBooleanValue();
      case INTEGER -> token.getIntegerValue();
      case FLOAT -> token.getFloatValue();
      case STRING -> {
        DirectBuffer text = token.getValueBuffer();
        yield text.getStringWithoutLengthUtf8(0, text.capacity());
      }
      case MAP -> {
        int size = token.getSize();
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
          String key = (String) readValue(reader);
          map.put(key, readValue(reader));
        }
        yield map;
      }
      case ARRAY -> {
        int size = token.getSize();
        List<Object> list = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
          list.add(readValue(reader));
        }
        yield list;
      }
      default -> throw new IllegalStateException("Unexpected MessagePack type " + token.getType());
    };
  }
}
