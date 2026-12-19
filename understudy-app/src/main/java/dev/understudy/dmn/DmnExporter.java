package dev.understudy.dmn;

import dev.understudy.domain.Literal;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import org.springframework.stereotype.Component;

/**
 * Writes {@link DecisionRules} as a DMN 1.3 decision table that Camunda 8 can deploy and run.
 *
 * <p>The table uses hit policy FIRST. It starts with one guard rule per input that matches a
 * missing or mistyped value and returns no decision, so the engine abstains exactly where the
 * learned tree abstains. The learned rules follow; they are mutually exclusive, so their order
 * does not change any result. Every rule returns {@code decision}, {@code confidence} and the
 * {@code rule} id, which makes each automated decision traceable to one readable rule.
 */
@Component
public class DmnExporter {

  public static final String OUTPUT_DECISION = "decision";
  public static final String OUTPUT_CONFIDENCE = "confidence";
  public static final String OUTPUT_RULE = "rule";

  private static final String DMN_NS = "https://www.omg.org/spec/DMN/20191111/MODEL/";
  private static final String DMNDI_NS = "https://www.omg.org/spec/DMN/20191111/DMNDI/";
  private static final String DC_NS = "http://www.omg.org/spec/DMN/20180521/DC/";
  private static final String MODELER_NS = "http://camunda.org/schema/modeler/1.0";

  private final XMLOutputFactory factory = XMLOutputFactory.newFactory();

  /**
   * @throws IllegalArgumentException when a learned value is a string with control characters,
   *     which a DMN table cannot express (the challenger then cannot graduate)
   */
  public String export(DecisionRules rules, String decisionId, String decisionName) {
    StringWriter out = new StringWriter();
    try {
      XMLStreamWriter xml = factory.createXMLStreamWriter(out);
      xml.writeStartDocument("UTF-8", "1.0");
      xml.writeStartElement("definitions");
      xml.writeDefaultNamespace(DMN_NS);
      xml.writeNamespace("dmndi", DMNDI_NS);
      xml.writeNamespace("dc", DC_NS);
      xml.writeNamespace("modeler", MODELER_NS);
      xml.writeAttribute("id", "Definitions_" + decisionId);
      xml.writeAttribute("name", decisionName);
      xml.writeAttribute("namespace", "https://understudy.dev/dmn");
      xml.writeAttribute("exporter", "Understudy");
      xml.writeAttribute("modeler", MODELER_NS, "executionPlatform", "Camunda Cloud");
      xml.writeAttribute("modeler", MODELER_NS, "executionPlatformVersion", "8.10.0");

      xml.writeStartElement("decision");
      xml.writeAttribute("id", decisionId);
      xml.writeAttribute("name", decisionName);
      xml.writeStartElement("decisionTable");
      xml.writeAttribute("id", decisionId + "_table");
      xml.writeAttribute("hitPolicy", "FIRST");
      writeColumns(xml, rules);
      writeGuardRules(xml, rules);
      for (DecisionRules.Rule rule : rules.rules()) {
        String description = "Learned from %d past decisions; confidence %s".formatted(rule.support(), decimal(rule.confidence()));
        writeRule(xml, rule.id(), description, rule.tests(), rule.outcome(), decimal(rule.confidence()), Literal.of(rule.id()).orElseThrow());
      }
      xml.writeEndElement(); // decisionTable
      xml.writeEndElement(); // decision

      writeDiagram(xml, decisionId);
      xml.writeEndElement(); // definitions
      xml.writeEndDocument();
      xml.close();
    } catch (XMLStreamException e) {
      throw new IllegalStateException("Could not write DMN for " + decisionId, e);
    }
    return out.toString();
  }

  private static void writeColumns(XMLStreamWriter xml, DecisionRules rules) throws XMLStreamException {
    for (int i = 0; i < rules.inputs().size(); i++) {
      DecisionRules.Input input = rules.inputs().get(i);
      xml.writeStartElement("input");
      xml.writeAttribute("id", "Input_" + (i + 1));
      xml.writeAttribute("label", input.name());
      xml.writeStartElement("inputExpression");
      xml.writeAttribute("id", "InputExpression_" + (i + 1));
      xml.writeAttribute("typeRef", input.feelType());
      text(xml, input.expression());
      xml.writeEndElement();
      xml.writeEndElement();
    }
    output(xml, OUTPUT_DECISION, rules.outputType());
    output(xml, OUTPUT_CONFIDENCE, "number");
    output(xml, OUTPUT_RULE, "string");
  }

  private static void output(XMLStreamWriter xml, String name, String typeRef) throws XMLStreamException {
    xml.writeEmptyElement("output");
    xml.writeAttribute("id", "Output_" + name);
    xml.writeAttribute("label", name);
    xml.writeAttribute("name", name);
    if (typeRef != null) {
      xml.writeAttribute("typeRef", typeRef);
    }
  }

  private static void writeGuardRules(XMLStreamWriter xml, DecisionRules rules) throws XMLStreamException {
    for (int i = 0; i < rules.inputs().size(); i++) {
      DecisionRules.Input input = rules.inputs().get(i);
      List<String> tests = new ArrayList<>(Collections.nCopies(rules.inputs().size(), DecisionRules.ANY));
      tests.set(i, input.missingTest());
      writeRule(
          xml,
          "Guard_" + (i + 1),
          "'" + input.name() + "' is missing, has an unexpected type or an unfamiliar value: a person decides",
          tests,
          "null",
          "0",
          Literal.of("missing or unfamiliar input: " + input.name()).orElseThrow());
    }
  }

  private static void writeRule(
      XMLStreamWriter xml, String id, String description, List<String> tests, String decision, String confidence, String rule)
      throws XMLStreamException {
    xml.writeStartElement("rule");
    xml.writeAttribute("id", id);
    xml.writeStartElement("description");
    xml.writeCharacters(description);
    xml.writeEndElement();
    for (int i = 0; i < tests.size(); i++) {
      entry(xml, "inputEntry", id + "_in_" + (i + 1), tests.get(i));
    }
    entry(xml, "outputEntry", id + "_out_decision", decision);
    entry(xml, "outputEntry", id + "_out_confidence", confidence);
    entry(xml, "outputEntry", id + "_out_rule", rule);
    xml.writeEndElement();
  }

  private static void entry(XMLStreamWriter xml, String element, String id, String feel) throws XMLStreamException {
    xml.writeStartElement(element);
    xml.writeAttribute("id", id);
    text(xml, requireFeelEscapesOnly(feel));
    xml.writeEndElement();
  }

  /**
   * Literals are JSON, whose escapes FEEL shares except the backslash-u escape that JSON uses for
   * control characters: FEEL reads it as six plain characters, and XML 1.0 cannot carry most control
   * characters raw. Such a value cannot be written without changing what the table decides, so the
   * export is refused rather than producing a table that disagrees with the tree.
   */
  private static String requireFeelEscapesOnly(String feel) {
    for (int i = 0; i < feel.length() - 1; i++) {
      if (feel.charAt(i) == '\\' && feel.charAt(++i) == 'u') {
        throw new IllegalArgumentException(
            "Cannot write " + feel + " as DMN: FEEL strings cannot contain control characters");
      }
    }
    return feel;
  }

  private static void text(XMLStreamWriter xml, String content) throws XMLStreamException {
    xml.writeStartElement("text");
    xml.writeCharacters(content);
    xml.writeEndElement();
  }

  private static void writeDiagram(XMLStreamWriter xml, String decisionId) throws XMLStreamException {
    xml.writeStartElement("dmndi", "DMNDI", DMNDI_NS);
    xml.writeStartElement("dmndi", "DMNDiagram", DMNDI_NS);
    xml.writeAttribute("id", "DMNDiagram_" + decisionId);
    xml.writeStartElement("dmndi", "DMNShape", DMNDI_NS);
    xml.writeAttribute("id", "DMNShape_" + decisionId);
    xml.writeAttribute("dmnElementRef", decisionId);
    xml.writeEmptyElement("dc", "Bounds", DC_NS);
    xml.writeAttribute("height", "80");
    xml.writeAttribute("width", "180");
    xml.writeAttribute("x", "160");
    xml.writeAttribute("y", "100");
    xml.writeEndElement();
    xml.writeEndElement();
    xml.writeEndElement();
  }

  private static String decimal(double value) {
    return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
  }
}
