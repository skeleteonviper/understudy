package dev.understudy.graduation;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.understudy.dmn.DmnExporter;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.ProcessContract;
import dev.understudy.domain.TaskRef;
import io.camunda.zeebe.model.bpmn.Bpmn;
import io.camunda.zeebe.model.bpmn.BpmnModelInstance;
import io.camunda.zeebe.model.bpmn.validation.zeebe.ZeebeDesignTimeValidators;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.xml.XMLConstants;
import org.camunda.bpm.model.xml.ModelException;
import org.camunda.bpm.model.xml.validation.ValidationResultType;
import org.camunda.bpm.model.xml.validation.ValidationResults;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.w3c.dom.Text;

/**
 * Graduates a user task by rewriting BPMN: the user task becomes a call activity to a generated
 * child process, in which a DMN decision decides confident cases and a copy of the original user
 * task decides everything else.
 *
 * <p>The parent is changed in place, and only where it must be. The call activity keeps the user
 * task's id, so sequence flows, boundary events and the diagram shape keep pointing at it and the
 * layout is untouched. The edit is spliced into the original text rather than re-serialised, because
 * a DOM round trip reorders every attribute and rewrites every empty tag: process owners must review
 * a one-element diff, not a reformatted file. The person's path in the child is a deep copy of the
 * original task (form, assignment, headers, listeners), so people see exactly what they saw before.
 * Both files are validated with Zeebe's own BPMN model before they are returned: Understudy never
 * hands out a model the cluster would reject.
 *
 * <p>Stateless and thread-safe.
 */
@Component
public class BpmnGraduator {

  private static final Logger log = LoggerFactory.getLogger(BpmnGraduator.class);

  private static final String BPMN_NS = "http://www.omg.org/spec/BPMN/20100524/MODEL";
  private static final String ZEEBE_NS = "http://camunda.org/schema/zeebe/1.0";
  private static final String TEMPLATE = "graduation/child-process.bpmn";
  private static final Pattern READ_SECTION = Pattern.compile("\\{\\{([#^])READ}}(.*?)\\{\\{/READ}}", Pattern.DOTALL);
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([A-Z_]+)}}");
  private static final String INDENT = "  ";
  private static final String CHILD_NAME_PREFIX = "Understudy: ";

  /** Forms embedded in the process XML live outside the task and cannot follow it into the child. */
  private static final String EMBEDDED_FORM_PREFIX = "camunda-forms:bpmn:";

  /** A form bound to its own deployment would be missing from the deployment of the generated child. */
  private static final String DEPLOYMENT_BINDING = "deployment";

  /** User task attributes that have no meaning on a call activity. */
  private static final Set<String> USER_TASK_ONLY_ATTRIBUTES = Set.of("implementation");

  /** Children of the copied task that reference or describe the parent process. */
  private static final Set<String> PARENT_ONLY_CHILDREN = Set.of(
      "incoming",
      "outgoing",
      "multiInstanceLoopCharacteristics",
      "standardLoopCharacteristics",
      "dataInputAssociation",
      "dataOutputAssociation");

  private final String template;

  public BpmnGraduator() {
    this.template = loadTemplate();
  }

  /**
   * @param originalBpmnXml the deployed BPMN file that contains the user task
   * @return the rewritten parent and the generated child; deploy both with the DMN in one deployment
   * @throws NotFoundException when the model has no element with the task's id
   * @throws ConflictException when the element cannot be graduated, with the reason
   * @throws IllegalArgumentException when the text is not well-formed XML
   */
  public GraduatedModels rewrite(String originalBpmnXml, GraduationSpec spec) {
    Document bpmn = SecureXml.parse(originalBpmnXml);
    Element userTask = graduatableUserTask(bpmn, spec.task());
    refuseDeploymentBindings(bpmn, spec.task());
    GraduatedModels models = new GraduatedModels(
        replaceWithCallActivity(originalBpmnXml, userTask, spec.childProcessId()),
        spec.childProcessId(),
        SecureXml.serialize(childProcess(userTask, spec)));
    validate(models.parentXml(), "parent process " + spec.task().processId());
    validate(models.childXml(), "child process " + spec.childProcessId());
    log.info("Graduated {}: the user task now calls process {}", spec.task(), spec.childProcessId());
    return models;
  }

  // ---- finding and checking the user task --------------------------------------------------

  private static Element graduatableUserTask(Document bpmn, TaskRef task) {
    Element element = elements(bpmn.getElementsByTagNameNS(BPMN_NS, "*")).stream()
        .filter(candidate -> task.elementId().equals(candidate.getAttribute("id")))
        .findFirst()
        .orElseThrow(() -> new NotFoundException(
            "No BPMN element with id '" + task.elementId() + "' in this model"));
    if (!isInsideProcess(element, task.processId())) {
      throw rejected(task, "Element '%s' is not part of process '%s'".formatted(task.elementId(), task.processId()));
    }
    if (!"userTask".equals(element.getLocalName())) {
      throw rejected(task, "Element '%s' is a %s, not a user task".formatted(task.elementId(), element.getLocalName()));
    }
    Optional<Element> extensions = childElement(element, BPMN_NS, "extensionElements");
    if (extensions.flatMap(ext -> childElement(ext, ZEEBE_NS, "userTask")).isEmpty()) {
      throw rejected(task, ("User task '%s' is job worker-based. Only Camunda user tasks (zeebe:userTask) reach "
          + "Understudy's user task listener; change its implementation first").formatted(task.elementId()));
    }
    Optional<Element> form = extensions.flatMap(ext -> childElement(ext, ZEEBE_NS, "formDefinition"));
    if (form.filter(f -> f.getAttribute("formKey").startsWith(EMBEDDED_FORM_PREFIX)).isPresent()) {
      throw rejected(task, ("User task '%s' uses an embedded form, which is stored in its process and cannot move "
          + "to the generated child process; deploy the form and link it (formId) instead").formatted(task.elementId()));
    }
    if (form.filter(f -> DEPLOYMENT_BINDING.equals(f.getAttribute("bindingType"))).isPresent()) {
      throw rejected(task, ("User task '%s' binds its form with bindingType=\"deployment\", but the generated child "
          + "process is deployed without that form; bind it as \"latest\" or by \"versionTag\" instead")
          .formatted(task.elementId()));
    }
    return element;
  }

  /**
   * The models for another challenger version of a task that is graduated already: the process stays as it is and
   * only the child process is generated anew, with the person's task taken from the child deployed today.
   *
   * @param parentXml the deployed process, which calls the generated child
   * @param childXml the deployed child process
   * @throws NotFoundException when the child has no element with the task's id
   */
  public GraduatedModels renew(String parentXml, String childXml, GraduationSpec spec) {
    refuseDeploymentBindings(SecureXml.parse(parentXml), spec.task());
    Element userTask = graduatableUserTask(SecureXml.parse(childXml), spec.task().inProcess(spec.childProcessId()));
    GraduatedModels models =
        new GraduatedModels(parentXml, spec.childProcessId(), SecureXml.serialize(childProcess(userTask, spec)));
    validate(models.childXml(), "child process " + spec.childProcessId());
    log.info("Generated process {} again for challenger v{}", spec.childProcessId(), spec.challengerVersion());
    return models;
  }

  /** Whether the task's element calls the generated child process in this model. */
  public boolean callsDecision(String bpmnXml, TaskRef task) {
    return elements(SecureXml.parse(bpmnXml).getElementsByTagNameNS(ZEEBE_NS, "calledElement")).stream()
        .filter(called -> GraduationSpec.childProcessId(task).equals(called.getAttribute("processId")))
        .map(called -> (Element) called.getParentNode().getParentNode())
        .anyMatch(activity -> task.elementId().equals(activity.getAttribute("id")));
  }

  /** Whether people still decide the task in this model; after graduation a call activity has its id. */
  public boolean hasUserTask(String bpmnXml, TaskRef task) {
    return elements(SecureXml.parse(bpmnXml).getElementsByTagNameNS(BPMN_NS, "userTask")).stream()
        .anyMatch(element -> task.elementId().equals(element.getAttribute("id")));
  }

  /**
   * The rewritten parent gets a deployment of its own, without the decisions, forms, scripts and processes the
   * original came with, so Camunda would reject every reference that only resolves within one deployment.
   */
  private static void refuseDeploymentBindings(Document bpmn, TaskRef task) {
    Set<String> ownProcesses = elements(bpmn.getElementsByTagNameNS(BPMN_NS, "process")).stream()
        .map(process -> process.getAttribute("id")).collect(Collectors.toSet());
    List<String> bound = elements(bpmn.getElementsByTagNameNS(ZEEBE_NS, "*")).stream()
        .filter(reference -> DEPLOYMENT_BINDING.equals(reference.getAttribute("bindingType")))
        .filter(reference -> !ownProcesses.contains(reference.getAttribute("processId")))
        .map(reference -> ((Element) reference.getParentNode().getParentNode()).getAttribute("id"))
        .distinct()
        .toList();
    if (!bound.isEmpty()) {
      throw rejected(task, ("The process uses bindingType=\"deployment\" in %s, but the changed process is deployed "
          + "without those resources; bind them by \"versionTag\" or as \"latest\", deploy the process and graduate again")
          .formatted(String.join(", ", bound)));
    }
  }

  private static boolean isInsideProcess(Element element, String processId) {
    for (Node node = element.getParentNode(); node instanceof Element ancestor; node = node.getParentNode()) {
      if (is(ancestor, BPMN_NS, "process") && processId.equals(ancestor.getAttribute("id"))) {
        return true;
      }
    }
    return false;
  }

  private static ConflictException rejected(TaskRef task, String reason) {
    return new ConflictException("Cannot graduate " + task, List.of(reason));
  }

  // ---- parent: user task -> call activity, spliced into the original text --------------------

  /**
   * Rewrites three spots of the original text: the start tag (renamed; attributes that configure
   * the user task, such as {@code implementation} or element template bindings, are dropped), the
   * extension elements (replaced by {@code zeebe:calledElement}) and the end tag. Documentation,
   * flows, loop characteristics and every other byte of the file stay exactly as they were.
   */
  private static String replaceWithCallActivity(String xml, Element userTask, String childProcessId) {
    List<Tag> tags = Tag.scan(xml);
    String taskName = userTask.getNodeName();
    String extensionsName = childElement(userTask, BPMN_NS, "extensionElements").orElseThrow().getNodeName();
    Tag open = tags.stream()
        .filter(tag -> tag.opens(taskName) && userTask.getAttribute("id").equals(tag.attribute(xml, "id")))
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("User task parsed but not found in the source text"));
    Tag close = closing(tags, tags.indexOf(open));
    Tag extensionsOpen = child(tags, tags.indexOf(open), extensionsName);
    Tag extensionsClose = closing(tags, tags.indexOf(extensionsOpen));

    String zeebe = userTask.lookupPrefix(ZEEBE_NS);
    String emptyTagEnd = xml.substring(extensionsOpen.end(), extensionsClose.start()).contains(" />") ? " />" : "/>";
    String calledElement = "<%s processId=\"%s\" propagateAllChildVariables=\"true\"%s%s".formatted(
        qualified(zeebe == null ? "zeebe" : zeebe, "calledElement"),
        escapeXml(childProcessId),
        zeebe == null ? " xmlns:zeebe=\"" + ZEEBE_NS + "\"" : "",
        emptyTagEnd);
    Optional<String> indent = lineIndent(xml, extensionsOpen.start());
    String newline = xml.contains("\r\n") ? "\r\n" : "\n";
    String callActivityName = qualified(userTask.getPrefix(), "callActivity");

    return xml.substring(0, open.start())
        + open.renamed(xml, callActivityName, BpmnGraduator::keepOnCallActivity)
        + xml.substring(open.end(), extensionsOpen.start())
        + "<" + extensionsName + ">"
        + indent.map(spaces -> newline + spaces + INDENT).orElse("") + calledElement
        + indent.map(spaces -> newline + spaces).orElse("") + "</" + extensionsName + ">"
        + xml.substring(extensionsClose.end(), close.start())
        + "</" + callActivityName + ">"
        + xml.substring(close.end());
  }

  /**
   * Unprefixed attributes (id, name, default, ...) and namespace declarations stay; other prefixed
   * attributes are extensions, such as element template bindings, that describe the user task.
   */
  private static boolean keepOnCallActivity(String attribute) {
    if (attribute.equals(XMLConstants.XMLNS_ATTRIBUTE) || attribute.startsWith(XMLConstants.XMLNS_ATTRIBUTE + ":")) {
      return true;
    }
    return attribute.indexOf(':') < 0 && !USER_TASK_ONLY_ATTRIBUTES.contains(attribute);
  }

  /** The spaces in front of a position when it starts its own line. */
  private static Optional<String> lineIndent(String xml, int position) {
    String before = xml.substring(xml.lastIndexOf('\n', position - 1) + 1, position);
    return before.isBlank() ? Optional.of(before) : Optional.empty();
  }

  /** The first start tag with the given name directly inside the element opened at {@code parent}. */
  private static Tag child(List<Tag> tags, int parent, String name) {
    int depth = 0;
    for (int i = parent + 1; depth >= 0 && i < tags.size(); i++) {
      Tag tag = tags.get(i);
      if (depth == 0 && tag.opens(name)) {
        return tag;
      }
      depth += tag.depthChange();
    }
    throw new IllegalStateException("<" + name + "> parsed but not found in the source text");
  }

  private static Tag closing(List<Tag> tags, int open) {
    int depth = 0;
    for (int i = open; i < tags.size(); i++) {
      depth += tags.get(i).depthChange();
      if (depth == 0) {
        return tags.get(i);
      }
    }
    throw new IllegalStateException("Unbalanced tags in the source text");
  }

  /**
   * One tag of the source text, by character range. The text has already passed the secure parser,
   * so it is well-formed and has no DOCTYPE; scanning only needs to skip comments, CDATA sections and
   * processing instructions, and to respect quotes, because {@code >} may appear in attribute values.
   */
  private record Tag(int start, int end, String name, boolean closes, boolean empty) {

    private static final Pattern ATTRIBUTE = Pattern.compile("\\s+([^\\s=]+)\\s*=\\s*(\"[^\"]*\"|'[^']*')");

    static List<Tag> scan(String xml) {
      List<Tag> tags = new ArrayList<>();
      for (int i = xml.indexOf('<'); i >= 0; i = xml.indexOf('<', i)) {
        if (xml.startsWith("<!--", i)) {
          i = xml.indexOf("-->", i) + 3;
        } else if (xml.startsWith("<![CDATA[", i)) {
          i = xml.indexOf("]]>", i) + 3;
        } else if (xml.startsWith("<?", i)) {
          i = xml.indexOf("?>", i) + 2;
        } else {
          int end = tagEnd(xml, i);
          boolean closes = xml.charAt(i + 1) == '/';
          int nameStart = closes ? i + 2 : i + 1;
          int nameEnd = nameStart;
          while (nameEnd < end && !Character.isWhitespace(xml.charAt(nameEnd)) && "/>".indexOf(xml.charAt(nameEnd)) < 0) {
            nameEnd++;
          }
          tags.add(new Tag(i, end, xml.substring(nameStart, nameEnd), closes, xml.charAt(end - 2) == '/'));
          i = end;
        }
      }
      return tags;
    }

    private static int tagEnd(String xml, int start) {
      char quote = 0;
      for (int i = start + 1; i < xml.length(); i++) {
        char c = xml.charAt(i);
        if (quote != 0) {
          quote = c == quote ? 0 : quote;
        } else if (c == '"' || c == '\'') {
          quote = c;
        } else if (c == '>') {
          return i + 1;
        }
      }
      throw new IllegalStateException("Unterminated tag in the source text");
    }

    boolean opens(String qualifiedName) {
      return !closes && name.equals(qualifiedName);
    }

    int depthChange() {
      return closes ? -1 : empty ? 0 : 1;
    }

    /** The raw value of an attribute; ids are plain names, so no entity decoding is needed. */
    String attribute(String xml, String attributeName) {
      Matcher attribute = attributes(xml);
      while (attribute.find()) {
        if (attribute.group(1).equals(attributeName)) {
          String quoted = attribute.group(2);
          return quoted.substring(1, quoted.length() - 1);
        }
      }
      return null;
    }

    /** This start tag with a new name and only the attributes {@code keep} accepts, byte for byte. */
    String renamed(String xml, String newName, Predicate<String> keep) {
      StringBuilder tag = new StringBuilder("<").append(newName);
      Matcher attribute = attributes(xml);
      int tail = start + 1 + name.length();
      while (attribute.find()) {
        if (keep.test(attribute.group(1))) {
          tag.append(attribute.group());
        }
        tail = attribute.end();
      }
      return tag.append(xml, tail, end).toString();
    }

    private Matcher attributes(String xml) {
      return ATTRIBUTE.matcher(xml).region(start + 1 + name.length(), end);
    }
  }

  // ---- child: decision first, a copy of the user task as fallback ----------------------------

  private Document childProcess(Element userTask, GraduationSpec spec) {
    TaskRef task = spec.task();
    String taskName = userTask.getAttribute("name").isBlank() ? task.elementId() : userTask.getAttribute("name");
    Document child = SecureXml.parse(fill(spec.readJobType() != null, Map.ofEntries(
        Map.entry("CHILD_PROCESS_ID", spec.childProcessId()),
        Map.entry("CHILD_PROCESS_NAME", CHILD_NAME_PREFIX + taskName),
        Map.entry("TASK_REF", task.toString()),
        Map.entry("CHALLENGER_VERSION", Integer.toString(spec.challengerVersion())),
        Map.entry("DECISION_ID", spec.decisionId()),
        Map.entry("ROUTE_JOB_TYPE", spec.routeJobType()),
        Map.entry("READ_JOB_TYPE", Objects.requireNonNullElse(spec.readJobType(), "")),
        Map.entry("OUTCOME_VARIABLE", spec.outcomeVariables().getFirst()),
        Map.entry("HUMAN_TASK_ID", task.elementId()),
        Map.entry("HEADER_TASK", ProcessContract.HEADER_TASK),
        Map.entry("HEADER_CHALLENGER_VERSION", ProcessContract.HEADER_CHALLENGER_VERSION),
        Map.entry("VARIABLE_RESULT", ProcessContract.VARIABLE_RESULT),
        Map.entry("VARIABLE_ROUTE", ProcessContract.VARIABLE_ROUTE),
        Map.entry("ROUTE_AUTO", ProcessContract.ROUTE_AUTO),
        Map.entry("OUTPUT_DECISION", DmnExporter.OUTPUT_DECISION))));
    removeTemplateComments(child);
    if (spec.outcomeVariables().size() > 1) {
      applyEach(child, spec.outcomeVariables());
    }

    Element placeholder = elements(child.getElementsByTagNameNS(BPMN_NS, "userTask")).getFirst();
    Element copy = (Element) child.importNode(userTask, true);
    placeholder.getParentNode().replaceChild(copy, placeholder);
    normaliseNamespaces(copy, child.getDocumentElement());

    copy.removeAttribute("default"); // names a sequence flow of the parent
    childElements(copy).stream()
        .filter(element -> BPMN_NS.equals(element.getNamespaceURI()))
        .filter(element -> PARENT_ONLY_CHILDREN.contains(element.getLocalName()))
        .forEach(BpmnGraduator::removeWithIndent);
    Element extensions = childElement(copy, BPMN_NS, "extensionElements").orElseThrow();
    insertAfter(extensions, childElements(placeholder)); // the placeholder's incoming and outgoing flows
    addTaskHeader(extensions, task);
    return child;
  }

  /**
   * A script task sets one variable. For a decision of several, it keeps the whole decision to itself and output
   * mappings write each part to its own variable.
   */
  private static void applyEach(Document child, List<String> outcomeVariables) {
    Element script = elements(child.getElementsByTagNameNS(ZEEBE_NS, "script")).getFirst();
    script.setAttribute("resultVariable", ProcessContract.VARIABLE_APPLIED);
    Element mapping = child.createElementNS(ZEEBE_NS, qualified(script.getPrefix(), "ioMapping"));
    appendIndented((Element) script.getParentNode(), mapping);
    for (String name : outcomeVariables) {
      Element output = child.createElementNS(ZEEBE_NS, qualified(script.getPrefix(), "output"));
      output.setAttribute("source", "=" + ProcessContract.VARIABLE_APPLIED + "." + name);
      output.setAttribute("target", name);
      appendIndented(mapping, output);
    }
  }

  /** Lets the capture worker map the copied task back to the task it was graduated from. */
  private static void addTaskHeader(Element extensions, TaskRef task) {
    Document document = extensions.getOwnerDocument();
    Element headers = childElement(extensions, ZEEBE_NS, "taskHeaders").orElseGet(() -> {
      Element created = document.createElementNS(ZEEBE_NS, qualified(extensions.lookupPrefix(ZEEBE_NS), "taskHeaders"));
      appendIndented(extensions, created);
      return created;
    });
    childElements(headers).stream()
        .filter(header -> ProcessContract.HEADER_TASK.equals(header.getAttribute("key")))
        .forEach(BpmnGraduator::removeWithIndent);
    Element header = document.createElementNS(ZEEBE_NS, qualified(headers.getPrefix(), "header"));
    header.setAttribute("key", ProcessContract.HEADER_TASK);
    header.setAttribute("value", task.toString());
    appendIndented(headers, header);
  }

  /**
   * Gives the copied elements the child's prefixes ({@code bpmn}, {@code zeebe}, ...) and declares
   * any other namespace they use on the child's root, so the copy reads like the rest of the file.
   */
  private static void normaliseNamespaces(Element element, Element root) {
    for (Attr attribute : attributes(element)) {
      String namespace = attribute.getNamespaceURI();
      if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(namespace)) {
        element.removeAttributeNode(attribute);
      } else if (namespace != null && !XMLConstants.XML_NS_URI.equals(namespace)) {
        attribute.setPrefix(prefixFor(root, namespace, attribute.getPrefix()));
      }
    }
    if (element.getNamespaceURI() != null) {
      element.setPrefix(prefixFor(root, element.getNamespaceURI(), element.getPrefix()));
    }
    childElements(element).forEach(child -> normaliseNamespaces(child, root));
  }

  /**
   * The prefix the root binds to a namespace, declaring one when there is none. A taken prefix gets
   * a number, so an existing binding is never changed.
   */
  private static String prefixFor(Element root, String namespace, String preferred) {
    String existing = root.lookupPrefix(namespace);
    if (existing != null) {
      return existing;
    }
    String base = preferred == null || preferred.isEmpty() ? "ns" : preferred;
    String prefix = base;
    for (int i = 1; root.lookupNamespaceURI(prefix) != null; i++) {
      prefix = base + i;
    }
    root.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, XMLConstants.XMLNS_ATTRIBUTE + ":" + prefix, namespace);
    return prefix;
  }

  /** @param readsText which of the template's optional sections to keep */
  private String fill(boolean readsText, Map<String, String> values) {
    String chosen = READ_SECTION.matcher(template)
        .replaceAll(section -> section.group(1).equals("#") == readsText ? Matcher.quoteReplacement(section.group(2)) : "");
    Matcher placeholder = PLACEHOLDER.matcher(chosen);
    StringBuilder out = new StringBuilder(chosen.length());
    while (placeholder.find()) {
      String value = values.get(placeholder.group(1));
      if (value == null) {
        throw new IllegalStateException("No value for placeholder " + placeholder.group() + " in " + TEMPLATE);
      }
      placeholder.appendReplacement(out, Matcher.quoteReplacement(escapeXml(value)));
    }
    return placeholder.appendTail(out).toString();
  }

  private static void removeTemplateComments(Document document) {
    for (Node node : nodes(document.getChildNodes())) {
      if (node.getNodeType() == Node.COMMENT_NODE) {
        document.removeChild(node);
      }
    }
  }

  // ---- validation ----------------------------------------------------------------------------

  /** Schema validation plus the checks Zeebe runs at deployment time. */
  private static void validate(String xml, String description) {
    BpmnModelInstance model;
    try {
      model = Bpmn.readModelFromStream(new ByteArrayInputStream(xml.getBytes(UTF_8)));
      Bpmn.validateModel(model);
    } catch (ModelException e) {
      Throwable cause = e;
      while (cause.getCause() != null) {
        cause = cause.getCause(); // the parser's own message names the offending element
      }
      throw new IllegalStateException("Generated " + description + " is not valid BPMN: " + cause.getMessage(), e);
    }
    ValidationResults results = model.validate(ZeebeDesignTimeValidators.getValidators());
    if (results.hasErrors()) {
      String errors = results.getResults().values().stream()
          .flatMap(List::stream)
          .filter(result -> result.getType() == ValidationResultType.ERROR)
          .map(result -> result.getElement().getAttributeValue("id") + ": " + result.getMessage())
          .collect(Collectors.joining("; "));
      throw new IllegalStateException("Generated " + description + " would be rejected by Zeebe: " + errors);
    }
  }

  // ---- DOM helpers ---------------------------------------------------------------------------

  private static boolean is(Node node, String namespace, String localName) {
    return node.getNodeType() == Node.ELEMENT_NODE
        && namespace.equals(node.getNamespaceURI())
        && localName.equals(node.getLocalName());
  }

  private static Optional<Element> childElement(Element parent, String namespace, String localName) {
    return childElements(parent).stream().filter(child -> is(child, namespace, localName)).findFirst();
  }

  private static List<Element> childElements(Element parent) {
    return elements(parent.getChildNodes());
  }

  /** A snapshot: DOM node lists are live and change while the tree is edited. */
  private static List<Node> nodes(NodeList list) {
    List<Node> nodes = new ArrayList<>(list.getLength());
    for (int i = 0; i < list.getLength(); i++) {
      nodes.add(list.item(i));
    }
    return nodes;
  }

  private static List<Element> elements(NodeList list) {
    return nodes(list).stream().filter(Element.class::isInstance).map(Element.class::cast).toList();
  }

  private static List<Attr> attributes(Element element) {
    NamedNodeMap map = element.getAttributes();
    List<Attr> attributes = new ArrayList<>(map.getLength());
    for (int i = 0; i < map.getLength(); i++) {
      attributes.add((Attr) map.item(i));
    }
    return attributes;
  }

  private static String qualified(String prefix, String localName) {
    return prefix == null || prefix.isEmpty() ? localName : prefix + ":" + localName;
  }

  // Whitespace handling keeps elements added to the copy indented like their neighbours.

  private static boolean isWhitespace(Node node) {
    return node instanceof Text text && text.getData().isBlank();
  }

  /** The line break and indentation in front of a node, or "" when it shares a line. */
  private static String indentBefore(Node node) {
    Node previous = node.getPreviousSibling();
    if (!isWhitespace(previous)) {
      return "";
    }
    String whitespace = previous.getNodeValue();
    int lineBreak = whitespace.lastIndexOf('\n');
    return lineBreak < 0 ? "" : whitespace.substring(lineBreak);
  }

  private static void removeWithIndent(Node node) {
    Node previous = node.getPreviousSibling();
    if (isWhitespace(previous)) {
      previous.getParentNode().removeChild(previous);
    }
    node.getParentNode().removeChild(node);
  }

  private static void insertAfter(Element reference, List<Element> elements) {
    Node parent = reference.getParentNode();
    Node next = reference.getNextSibling();
    String indent = indentBefore(reference);
    for (Element element : elements) {
      parent.insertBefore(parent.getOwnerDocument().createTextNode(indent), next);
      parent.insertBefore(element, next);
    }
  }

  private static void appendIndented(Element parent, Element child) {
    String parentIndent = indentBefore(parent);
    Optional<Element> previous = childElements(parent).stream().reduce((first, second) -> second);
    String indent = previous.map(BpmnGraduator::indentBefore)
        .orElse(parentIndent.isEmpty() ? "" : parentIndent + INDENT);
    Node closing = parent.getLastChild();
    if (!isWhitespace(closing)) {
      closing = parent.appendChild(parent.getOwnerDocument().createTextNode(parentIndent));
    }
    parent.insertBefore(parent.getOwnerDocument().createTextNode(indent), closing);
    parent.insertBefore(child, closing);
  }

  private static String escapeXml(String value) {
    StringBuilder escaped = new StringBuilder(value.length());
    for (char c : value.toCharArray()) {
      switch (c) {
        case '&' -> escaped.append("&amp;");
        case '<' -> escaped.append("&lt;");
        case '>' -> escaped.append("&gt;");
        case '"' -> escaped.append("&quot;");
        case '\'' -> escaped.append("&apos;");
        default -> escaped.append(c);
      }
    }
    return escaped.toString();
  }

  private static String loadTemplate() {
    try {
      return new ClassPathResource(TEMPLATE).getContentAsString(UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read the child process template " + TEMPLATE, e);
    }
  }
}
