package com.domesly.supplierwebhook.service.enrichment;

import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;

@Component
public class LogisticsXmlParser {

    public LogisticsShipmentInfo parseShipmentXml(String rawXml) {
        if (rawXml == null || rawXml.isBlank()) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.INVALID_XML,
                    "Logistics API returned empty XML response");
        }

        Document document = parseSecureDocument(rawXml);
        Element root = document.getDocumentElement();
        if (root == null || !"shipment".equals(root.getTagName())) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.INVALID_XML,
                    "Logistics XML root element must be <shipment>");
        }

        String shipmentId = requiredText(root, "shipmentId");
        String trackingNumber = requiredText(root, "trackingNumber");
        String carrier = requiredText(root, "carrier");
        String status = requiredText(root, "status");
        String origin = optionalText(root, "origin");
        String destination = optionalText(root, "destination");
        String estimatedDelivery = optionalText(root, "estimatedDelivery");

        return new LogisticsShipmentInfo(
                shipmentId,
                trackingNumber,
                carrier,
                status,
                origin,
                destination,
                estimatedDelivery
        );
    }

    public Document parseSecureDocument(String rawXml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");

            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new InputSource(new StringReader(rawXml)));
        } catch (ParserConfigurationException | SAXException | IOException ex) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.INVALID_XML,
                    "Invalid or unsafe XML payload", ex);
        }
    }

    public static String optionalText(Element root, String tagName) {
        NodeList nodes = root.getElementsByTagName(tagName);
        if (nodes.getLength() == 0) {
            return null;
        }
        String text = nodes.item(0).getTextContent();
        return (text == null || text.isBlank()) ? null : text.trim();
    }

    private String requiredText(Element root, String tagName) {
        String value = optionalText(root, tagName);
        if (value == null) {
            throw new LogisticsApiException(
                    LogisticsApiException.ErrorType.INVALID_XML,
                    "Logistics XML is missing required element <" + tagName + ">");
        }
        return value;
    }
}
