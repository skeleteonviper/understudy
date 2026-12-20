package dev.understudy.graduation;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.w3c.dom.Attr;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.w3c.dom.Text;

/**
 * What a BPMN file makes the engine do, as one hash per element, so two deployed versions can be compared.
 * Layout, labels, documentation, annotations and the order of elements do not count: moving a box in the
 * Modeler is no change, rewiring a flow or editing a condition is.
 *
 * @param elements element id to the hash of everything that element does
 */
record ProcessModel(Map<String, String> elements) {

  private static final String BPMN_NS = "http://www.omg.org/spec/BPMN/20100524/MODEL";
  private static final String BPMN_DI_NS = "http://www.omg.org/spec/BPMN/20100524/DI";
  private static final String MODELER_NS = "http://camunda.org/schema/modeler/1.0";
  private static final String XMLNS_NS = "http://www.w3.org/2000/xmlns/";

  /** Elements without effect on execution. Sequence flows name their own source and target. */
  private static final Set<String> COSMETIC =
      Set.of("documentation", "incoming", "outgoing", "textAnnotation", "group", "laneSet", "versionTag");

  /** The only BPMN elements whose name is more than a label. */
  private static final Set<String> NAMED = Set.of("message", "signal", "error", "escalation");

  /** Their children are elements of the diagram; anything deeper configures such an element. */
  private static final Set<String> CONTAINERS =
      Set.of("definitions", "process", "subProcess", "adHocSubProcess", "transaction", "collaboration");

  /** @throws IllegalArgumentException when the text is not well-formed XML */
  static ProcessModel of(String bpmnXml) {
    Element root = SecureXml.parse(bpmnXml).getDocumentElement();
    Set<String> annotations = new HashSet<>();
    NodeList found = root.getElementsByTagNameNS(BPMN_NS, "textAnnotation");
    for (int i = 0; i < found.getLength(); i++) {
      annotations.add(((Element) found.item(i)).getAttribute("id"));
    }
    Map<String, String> elements = new TreeMap<>();
    collect(root, "", annotations, elements);
    return new ProcessModel(elements);
  }

  /** What changed from this model to another, e.g. "changed assess-property"; empty when both do the same. */
  List<String> changesTo(ProcessModel other) {
    List<String> changes = new ArrayList<>();
    elements.forEach((id, hash) -> {
      if (!other.elements.containsKey(id)) {
        changes.add("removed " + id);
      } else if (!other.elements.get(id).equals(hash)) {
        changes.add("changed " + id);
      }
    });
    new TreeMap<>(other.elements).keySet().stream()
        .filter(id -> !elements.containsKey(id)).map("added "::concat).forEach(changes::add);
    return changes;
  }

  /** @param containerId empty for the file itself, whose id has no meaning */
  private static void collect(Element container, String containerId, Set<String> annotations, Map<String, String> elements) {
    for (Element element : children(container)) {
      String id = element.getAttribute("id");
      if (id.isEmpty() || isCosmetic(element) || annotations.contains(element.getAttribute("sourceRef"))
          || annotations.contains(element.getAttribute("targetRef"))) {
        continue;
      }
      StringBuilder content = new StringBuilder(containerId);
      describe(element, content);
      elements.put(id, hash(content.toString()));
      if (isContainer(element)) {
        collect(element, id, annotations, elements);
      }
    }
  }

  /** Writes the element with sorted attributes and no whitespace; elements of the diagram inside it stand alone. */
  private static void describe(Element element, StringBuilder out) {
    out.append('<').append(element.getNamespaceURI()).append(' ').append(element.getLocalName());
    boolean bpmn = BPMN_NS.equals(element.getNamespaceURI());
    Map<String, String> attributes = new TreeMap<>();
    for (int i = 0; i < element.getAttributes().getLength(); i++) {
      Attr attribute = (Attr) element.getAttributes().item(i);
      String name = attribute.getName();
      boolean irrelevant = XMLNS_NS.equals(attribute.getNamespaceURI())
          || MODELER_NS.equals(attribute.getNamespaceURI())
          || bpmn && name.equals("id") // the key already, or generated for a part such as an event definition
          || bpmn && name.equals("name") && !NAMED.contains(element.getLocalName());
      if (!irrelevant) {
        attributes.put(attribute.getNamespaceURI() + " " + attribute.getLocalName(), attribute.getValue());
      }
    }
    attributes.forEach((name, value) -> out.append(' ').append(name).append("=\"").append(value).append('"'));
    out.append('>');
    for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
      if (node instanceof Text text) {
        out.append(text.getData().strip());
      } else if (node instanceof Element child && !isCosmetic(child)
          && !(isContainer(element) && child.hasAttribute("id"))) {
        describe(child, out);
      }
    }
    out.append("</>");
  }

  private static boolean isContainer(Element element) {
    return BPMN_NS.equals(element.getNamespaceURI()) && CONTAINERS.contains(element.getLocalName());
  }

  private static boolean isCosmetic(Element element) {
    return BPMN_DI_NS.equals(element.getNamespaceURI()) || COSMETIC.contains(element.getLocalName());
  }

  private static List<Element> children(Element parent) {
    List<Element> found = new ArrayList<>();
    for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
      if (node instanceof Element element) {
        found.add(element);
      }
    }
    return found;
  }

  private static String hash(String content) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(content.getBytes(UTF_8));
      return HexFormat.of().formatHex(Arrays.copyOf(digest, 16));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every Java platform has SHA-256", e);
    }
  }
}
