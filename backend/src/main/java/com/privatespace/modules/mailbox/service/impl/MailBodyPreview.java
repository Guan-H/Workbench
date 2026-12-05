package com.privatespace.modules.mailbox.service.impl;

import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeMessage;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

/** Reconstructs a passive HTML preview from saved MIME bytes. */
final class MailBodyPreview {
    private static final int MAX_PREVIEW_CHARS = 500_000;
    private static final Session SESSION = Session.getInstance(new Properties());
    private static final Cleaner CLEANER = new Cleaner(Safelist.none()
            .addTags("div", "section", "article", "p", "br", "hr", "span", "a", "h1", "h2", "h3", "h4", "h5", "h6",
                    "b", "strong", "i", "em", "u", "s", "del", "sub", "sup", "small", "mark", "blockquote", "pre", "code",
                    "ul", "ol", "li", "dl", "dt", "dd", "table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td")
            .addAttributes(":all", "lang", "dir")
            .addAttributes("th", "colspan", "rowspan", "scope", "align", "valign")
            .addAttributes("td", "colspan", "rowspan", "align", "valign")
            .addAttributes("ol", "start", "type", "reversed").addAttributes("li", "value"));

    private MailBodyPreview() {}

    static String html(byte[] raw) throws MessagingException, IOException {
        List<BodyPart> parts = read(new MimeMessage(SESSION, new ByteArrayInputStream(raw)), 0);
        if (parts.stream().noneMatch(BodyPart::html)) return null;
        StringBuilder preview = new StringBuilder();
        for (BodyPart part : parts) {
            preview.append(part.html() ? part.content() : new Element("pre").text(part.content()).outerHtml()).append('\n');
            if (preview.length() > MAX_PREVIEW_CHARS) return null;
        }
        return preview.toString();
    }

    private record BodyPart(String content, boolean html) {}

    private static List<BodyPart> read(Part part, int depth) throws MessagingException, IOException {
        if (depth > 20 || Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) || part.getFileName() != null) return List.of();
        if (part.isMimeType("multipart/*") && part.getContent() instanceof Multipart children) {
            if (part.isMimeType("multipart/related")) {
                Part root = relatedRoot(part, children);
                return root == null ? List.of() : read(root, depth + 1);
            }
            if (part.isMimeType("multipart/alternative")) {
                List<BodyPart> fallback = List.of();
                for (int index = children.getCount() - 1; index >= 0; index--) {
                    var option = read(children.getBodyPart(index), depth + 1);
                    if (option.stream().anyMatch(BodyPart::html)) return option;
                    if (fallback.isEmpty()) fallback = option;
                }
                return fallback;
            }
            List<BodyPart> result = new ArrayList<>();
            for (int index = 0; index < children.getCount(); index++) result.addAll(read(children.getBodyPart(index), depth + 1));
            return result;
        }
        if (part.isMimeType("text/html") && part.getContent() instanceof String source) {
            var document = Jsoup.parse(source);
            document.select("script,style,template,noscript,svg,math,iframe,object,embed,form,video,audio,source").remove();
            document.select("img").forEach(image -> {
                if (image.attr("alt").isBlank()) image.remove();
                else image.replaceWith(new Element("span").text(image.attr("alt")));
            });
            document.select("center").forEach(center -> center.tagName("div"));
            normalizeTables(document.body());
            var clean = CLEANER.clean(document);
            clean.outputSettings().prettyPrint(false);
            return clean.body().hasText() ? List.of(new BodyPart(clean.body().html(), true)) : List.of();
        }
        if (part.isMimeType("text/plain") && part.getContent() instanceof String text && !text.isBlank()) {
            return List.of(new BodyPart(text, false));
        }
        return List.of();
    }

    private static void normalizeTables(Element body) {
        var tables = body.select("table");
        // Process nested tables first so a layout wrapper can keep a real table inside it.
        for (int index = tables.size() - 1; index >= 0; index--) {
            Element table = tables.get(index);
            var captions = table.children().stream().filter(child -> child.normalName().equals("caption")).toList();
            var rows = table.children().stream()
                    .flatMap(child -> child.is("thead, tbody, tfoot") ? child.children().stream() : Stream.of(child))
                    .filter(row -> row.normalName().equals("tr")).map(row -> row.children().stream()
                            .filter(cell -> cell.is("td, th")).toList()).toList();
            if (isDataTable(table, captions, rows)) continue;
            for (Element caption : captions) appendLayoutContent(table, caption);
            for (var row : rows) {
                for (Element cell : row) appendLayoutContent(table, cell);
            }
            table.remove();
        }
    }

    private static boolean isDataTable(Element table, List<Element> captions, List<List<Element>> rows) {
        String role = table.attr("role").strip();
        if ("presentation".equalsIgnoreCase(role) || "none".equalsIgnoreCase(role)) return false;
        if ("table".equalsIgnoreCase(role) || "grid".equalsIgnoreCase(role) || captions.stream().anyMatch(MailBodyPreview::hasText)) return true;
        if (rows.stream().flatMap(List::stream).anyMatch(cell -> cell.normalName().equals("th") && hasText(cell))) return true;
        // Unmarked tables can still carry data when multiple rows contain independent values in multiple columns.
        return rows.stream().filter(row -> row.stream()
                .filter(cell -> cell.selectFirst("table") == null && hasText(cell)).limit(2).count() == 2).limit(2).count() == 2;
    }

    private static void appendLayoutContent(Element table, Element cell) {
        if (!hasText(cell) && cell.selectFirst("table, hr") == null) return;
        String tag = cell.children().stream().anyMatch(Element::isBlock) ? "div" : "p";
        Element block = new Element(tag);
        if (cell.hasAttr("lang")) block.attr("lang", cell.attr("lang"));
        if (cell.hasAttr("dir")) block.attr("dir", cell.attr("dir"));
        table.before(block.appendChildren(new ArrayList<>(cell.childNodes())));
    }

    private static boolean hasText(Element element) {
        return element.text().codePoints().anyMatch(cp -> !Character.isWhitespace(cp) && !Character.isSpaceChar(cp)
                && Character.getType(cp) != Character.FORMAT);
    }

    private static Part relatedRoot(Part container, Multipart children) throws MessagingException {
        String start = new ContentType(container.getContentType()).getParameter("start");
        if (start != null) {
            for (int index = 0; index < children.getCount(); index++) {
                Part child = children.getBodyPart(index);
                String[] ids = child.getHeader("Content-ID");
                if (ids != null && ids.length > 0 && start.equals(ids[0].strip())) return child;
            }
        }
        return children.getCount() == 0 ? null : children.getBodyPart(0);
    }
}
