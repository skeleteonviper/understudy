package dev.understudy.graduation;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Parses and writes XML that came from outside: BPMN files are uploaded by users, so the parser
 * refuses DOCTYPEs, external entities, external DTDs and schemas, and XInclude (XXE and
 * entity-expansion attacks). Factories are created per call because JAXP factories are not
 * guaranteed to be thread-safe and graduation is far too rare for that to cost anything.
 */
final class SecureXml {

  private static final String XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";

  private SecureXml() {}

  /**
   * Parses namespace-aware.
   *
   * @throws IllegalArgumentException when the text is not well-formed or uses a forbidden feature
   */
  static Document parse(String xml) {
    try {
      DocumentBuilder builder = documentBuilderFactory().newDocumentBuilder();
      builder.setErrorHandler(RethrowingErrorHandler.INSTANCE);
      return builder.parse(new InputSource(new StringReader(xml)));
    } catch (SAXException | IOException e) {
      throw new IllegalArgumentException("Not a well-formed XML document: " + e.getMessage(), e);
    } catch (ParserConfigurationException e) {
      throw new IllegalStateException("The XML parser does not support secure processing", e);
    }
  }

  /** Writes the document as UTF-8 text, keeping its whitespace, comments and namespace prefixes. */
  static String serialize(Document document) {
    try {
      TransformerFactory factory = TransformerFactory.newInstance();
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
      Transformer transformer = factory.newTransformer();
      // The JDK writes no line break after its own declaration, so it is written here instead.
      transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
      transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
      StringWriter out = new StringWriter().append(XML_DECLARATION);
      transformer.transform(new DOMSource(document), new StreamResult(out));
      return out.append('\n').toString();
    } catch (TransformerException e) {
      throw new IllegalStateException("Could not write XML", e);
    }
  }

  private static DocumentBuilderFactory documentBuilderFactory() throws ParserConfigurationException {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware(true);
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
    factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
    factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
    factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
    factory.setXIncludeAware(false);
    factory.setExpandEntityReferences(false);
    return factory;
  }

  /** The JDK default prints parse errors to stderr; here they become the exception instead. */
  private enum RethrowingErrorHandler implements ErrorHandler {
    INSTANCE;

    @Override
    public void warning(SAXParseException exception) {
      // Warnings do not make a document unusable.
    }

    @Override
    public void error(SAXParseException exception) throws SAXException {
      throw exception;
    }

    @Override
    public void fatalError(SAXParseException exception) throws SAXException {
      throw exception;
    }
  }
}
