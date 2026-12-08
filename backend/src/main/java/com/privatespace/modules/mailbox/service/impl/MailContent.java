package com.privatespace.modules.mailbox.service.impl;

import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeTraversor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extracts plain text, verification codes, and approved link data for storage. */
public final class MailContent {
    private static final String VERIFICATION_HOST = "services.sheerid.com";
    private static final String SHEERID_DOMAIN = "sheerid.com";
    private static final String[] DELIVERY_HEADERS = {"Delivered-To", "X-Original-To", "X-Envelope-To", "Envelope-To"};
    private static final Pattern URL = Pattern.compile("(?i)(?:(?:[a-z][a-z0-9+.-]*:)?//|www\\.|\\b(?:mailto|tel|sms|urn):)[^\\s<>\\\"'，。！？；、）】]+");
    private static final Pattern CODE = Pattern.compile("(?<![0-9])([0-9]{6})(?![0-9])");
    private static final Pattern STANDALONE_CODE = Pattern.compile("(?<![a-zA-Z0-9_])([0-9]{6})(?![a-zA-Z0-9_])");
    private static final Pattern KEYWORD = Pattern.compile("验证码|验证代码|校验码|动态码|verification[\\s-]+code|security[\\s-]+code|one[\\s-]+time(?:[\\s-]+(?:passcode|password|code))?|\\b(?:otp|passcode)\\b", Pattern.CASE_INSENSITIVE);
    private static final int MAX_BODY_CHARS = 250_000;

    record Decoded(String sender, String subject, List<String> recipients,
                   String body, String code, List<String> verificationLinks, List<String> deliveryRecipients) {}

    private final List<String> plain = new ArrayList<>();
    private final List<String> htmlText = new ArrayList<>();
    private final Set<String> links = new LinkedHashSet<>();

    private MailContent() {}

    /** Matches the mailbox in the From header without depending on its display name. */
    public static boolean isSheerIdSender(String sender) {
        try {
            InternetAddress[] from = InternetAddress.parseHeader(sender, true);
            if (from.length != 1 || from[0].isGroup()) return false;
            String address = from[0].getAddress();
            int separator = address.lastIndexOf('@');
            if (separator <= 0) return false;
            String domain = address.substring(separator + 1).toLowerCase(Locale.ROOT);
            return SHEERID_DOMAIN.equals(domain) || domain.endsWith("." + SHEERID_DOMAIN);
        } catch (AddressException ignored) {
            return false;
        }
    }

    /** Rechecks stored delivery headers for historical mail outside the inbox and spam folders. */
    public static boolean wasDeliveredTo(InputStream raw, String recipient) {
        if (raw == null) return false;
        try {
            return deliveryRecipients(new MimeMessage((Session) null, raw)).contains(recipient);
        } catch (MessagingException ignored) {
            // Unreadable historical source cannot establish delivery to an alias.
            return false;
        }
    }

    static Decoded decode(Session session, byte[] raw, Message envelope, String loginAddress, boolean oversized)
            throws MessagingException, IOException {
        MailContent content = new MailContent();
        Message message = oversized ? envelope : new MimeMessage(session, new ByteArrayInputStream(raw));
        if (!oversized) content.visit(message, 0);
        Set<String> delivered = deliveryRecipients(message);
        Set<String> recipients = new LinkedHashSet<>(delivered);
        addAddresses(recipients, message.getAllRecipients());
        if (recipients.isEmpty()) recipients.add(loginAddress);
        String plainBody = String.join("\n\n", content.plain).strip();
        String htmlBody = String.join("\n\n", content.htmlText).strip();
        String body = plainBody.isBlank() ? htmlBody : plainBody;
        String code = nearestCode(plainBody, false);
        if (code == null) code = nearestCode(htmlBody, false);
        if (code == null) code = nearestCode(body, true);
        return new Decoded(limit(formatAddress(message.getFrom()), 1024),
                limit(message.getSubject(), 1024), List.copyOf(recipients), limit(body, MAX_BODY_CHARS),
                code, content.links.stream().limit(20).toList(), List.copyOf(delivered));
    }

    private void visit(Part part, int depth) throws MessagingException, IOException {
        if (depth > 20 || Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) || part.getFileName() != null) return;
        if (part.isMimeType("multipart/*") && part.getContent() instanceof Multipart parts) {
            for (int index = 0; index < parts.getCount(); index++) visit(parts.getBodyPart(index), depth + 1);
        } else if (part.isMimeType("text/plain") && part.getContent() instanceof String text) {
            plain.add(text);
            findLinks(text);
        } else if (part.isMimeType("text/html") && part.getContent() instanceof String markup) {
            Document document = Jsoup.parse(markup);
            document.select("script,style,template,noscript,svg,iframe").remove();
            document.select("a[href]").eachAttr("href").forEach(this::addLink);
            StringBuilder text = new StringBuilder();
            NodeTraversor.traverse((node, level) -> {
                if (node instanceof TextNode line) text.append(line.getWholeText());
                else if (node instanceof Element element && (element.isBlock() || element.normalName().equals("br"))) {
                    text.append('\n');
                }
            }, document.body());
            String visible = text.toString().replace('\u00a0', ' ').strip();
            htmlText.add(visible);
            findLinks(visible);
        }
    }

    private void findLinks(String text) {
        Matcher match = URL.matcher(text);
        while (match.find() && links.size() < 20) {
            addLink(match.group());
        }
    }

    private void addLink(String href) {
        if (links.size() >= 20 || href == null || href.length() > 8192) return;
        String original = href.strip();
        try {
            URI uri = new URI(original);
            if ("https".equalsIgnoreCase(uri.getScheme()) && VERIFICATION_HOST.equalsIgnoreCase(uri.getHost())
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                    && uri.getRawPath() != null && uri.getRawPath().startsWith("/verify/")
                    && uri.getRawPath().length() > "/verify/".length()) {
                links.add(original);
            }
        } catch (URISyntaxException ignored) {
            // A malformed URL should remain plain text.
        }
    }

    static String nearestCode(String text, boolean allowFallback) {
        String masked = URL.matcher(text).replaceAll(match -> " ".repeat(match.group().length()));
        Matcher keyword = KEYWORD.matcher(masked);
        List<int[]> positions = new ArrayList<>();
        while (keyword.find()) positions.add(new int[]{keyword.start(), keyword.end()});
        Matcher code = CODE.matcher(masked);
        String closest = null;
        int best = 65;
        int position = 0;
        while (code.find()) {
            while (position + 1 < positions.size() && positions.get(position + 1)[1] <= code.start()) position++;
            for (int index = position; index < positions.size(); index++) {
                int[] cue = positions.get(index);
                if (cue[0] - code.end() >= best) break;
                // Common templates put the code after its description, sometimes after a nearby order number.
                int score = cue[1] <= code.start() ? code.start() - cue[1] : Math.max(0, cue[0] - code.end()) + 6;
                if (score < best) {
                    closest = code.group(1);
                    best = score;
                }
                if (cue[0] >= code.end()) break;
            }
        }
        if (closest != null || !allowFallback) return closest;
        Matcher standalone = STANDALONE_CODE.matcher(masked);
        return standalone.find() ? standalone.group(1) : null;
    }

    private static Set<String> deliveryRecipients(Message message) throws MessagingException {
        Set<String> result = new LinkedHashSet<>();
        for (String header : DELIVERY_HEADERS) {
            String[] values = message.getHeader(header);
            if (values == null) continue;
            for (String value : values) {
                try {
                    addAddresses(result, InternetAddress.parseHeader(value, false));
                } catch (jakarta.mail.internet.AddressException ignored) {
                    // Invalid delivery headers cannot replace addresses from To/Cc/Bcc.
                }
            }
        }
        return result;
    }

    private static void addAddresses(Set<String> result, Address[] addresses) {
        if (addresses == null) return;
        for (Address address : addresses) {
            if (!(address instanceof InternetAddress item) || result.size() >= 100) continue;
            String value = item.getAddress();
            if (value != null && value.length() <= 254 && value.indexOf('@') > 0) {
                result.add(value.strip().toLowerCase(Locale.ROOT));
            }
        }
    }

    private static String formatAddress(Address[] addresses) {
        if (addresses == null) return "";
        return String.join(", ", Arrays.stream(addresses)
                .map(address -> address instanceof InternetAddress item ? item.toUnicodeString() : address.toString())
                .toList());
    }

    private static String limit(String value, int maxChars) {
        if (value == null) return "";
        if (value.length() <= maxChars) return value;
        int end = Character.isHighSurrogate(value.charAt(maxChars - 1)) ? maxChars - 1 : maxChars;
        return value.substring(0, end);
    }
}
