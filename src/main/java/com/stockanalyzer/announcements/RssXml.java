package com.stockanalyzer.announcements;

import com.stockanalyzer.markets.MarketDataException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.Locale;

/** What the exchanges' announcement feeds share: RSS read safely, their way of writing a time, and a key for an item. */
final class RssXml {

    /** Both exchanges write "04-Dec-2026 09:56:27", in the exchange's time. */
    private static final DateTimeFormatter EXCHANGE_TIME = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss",
            Locale.ENGLISH);

    private RssXml() {
    }

    /**
     * The feed as a document, with its {@code channel} checked for.
     *
     * @param feed the feed's name for the messages, such as "NSE's announcements feed"
     */
    static Document document(String xml, String feed) {
        // A byte-order mark before the declaration, as BSE's file starts with, is not content.
        String body = xml.startsWith("﻿") ? xml.substring(1) : xml;
        Document document;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // A feed has no business declaring a DTD: refuse one, and with it any entity reaching outside the file.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(body)));
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new MarketDataException(feed + " was not RSS: " + e.getMessage(), e);
        }
        if (document.getElementsByTagName("channel").getLength() == 0) {
            throw new MarketDataException(feed + " came back without a channel", null);
        }
        return document;
    }

    /** An exchange's time in its own zone, or an RSS-standard date should it switch to one; null when neither. */
    static Long time(String value, ZoneId zone) {
        try {
            return LocalDateTime.parse(value, EXCHANGE_TIME).atZone(zone).toEpochSecond();
        } catch (DateTimeParseException e) {
            try {
                return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond();
            } catch (DateTimeParseException again) {
                return null;
            }
        }
    }

    /** A digest of the parts, one per line: the same on every read of an item the feed numbers no other way. */
    static String id(String... parts) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha.digest(String.join("\n", java.util.Arrays.stream(parts)
                    .map(p -> p == null ? "" : p).toList()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every JDK", e);
        }
    }

    /** The child element's text, trimmed; null when it is missing or blank. */
    static String text(Element item, String tag) {
        NodeList found = item.getElementsByTagName(tag);
        if (found.getLength() == 0) {
            return null;
        }
        String text = found.item(0).getTextContent();
        if (text == null) {
            return null;
        }
        text = text.strip();
        return text.isEmpty() ? null : text;
    }
}
