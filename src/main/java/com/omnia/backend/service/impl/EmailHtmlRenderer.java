package com.omnia.backend.service.impl;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one HTML layout shared by every e-mail Omnia sends.
 *
 * <p>Takes the plain-text body a mail already has and turns it into e-mail-safe HTML: tables for
 * layout, inline styles only, no scripts, no web fonts, and no images except the optional logo
 * in the header (the header still reads "Omnia" when a mail client blocks it). Blank lines become paragraphs,
 * line breaks are kept, bare http/https URLs become links and the main URL becomes the button
 * (with the plain URL repeated under it). Every piece of text is HTML-escaped here, so callers
 * pass raw values.
 */
final class EmailHtmlRenderer {

    /** Brand colour: the site's green ({@code --accent-light} of the "emerald" palette of the web app). */
    static final String PRIMARY = "#047857";

    static final String FOOTER = "Omnia · gjithcka.store";

    private static final String FONT =
            "font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;";

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"']+", Pattern.CASE_INSENSITIVE);

    private static final int PREHEADER_MAX = 150;

    private EmailHtmlRenderer() {
    }

    /**
     * @param subject     used as the document title
     * @param textBody    the plain-text body, exactly as sent in the text part
     * @param mainUrl     the mail's main link, or null; ignored unless it is http/https
     * @param buttonLabel text on the button; ignored without a usable main link
     * @param logoUrl     the logo picture for the header, or null/blank for text only; ignored
     *                    unless it is http/https
     */
    static String render(String subject, String textBody, String mainUrl, String buttonLabel, String logoUrl) {
        String text = textBody == null ? "" : textBody.replace("\r\n", "\n").replace('\r', '\n').strip();
        String button = isSafeUrl(mainUrl) ? mainUrl.strip() : null;
        String label = buttonLabel == null || buttonLabel.isBlank() ? "Hap linkun" : buttonLabel.strip();

        StringBuilder content = new StringBuilder();
        boolean buttonDone = false;
        for (String block : text.split("\n\\s*\n")) {
            StringBuilder paragraph = new StringBuilder();
            for (String line : block.split("\n")) {
                if (button != null && !buttonDone && line.strip().equals(button)) {
                    closeParagraph(content, paragraph);
                    content.append(button(button, label));
                    buttonDone = true;
                    continue;
                }
                if (paragraph.length() > 0) {
                    paragraph.append("<br>\n");
                }
                paragraph.append(linkify(line));
            }
            closeParagraph(content, paragraph);
        }
        if (button != null && !buttonDone) {
            content.append(button(button, label));
        }

        return "<!DOCTYPE html>\n"
                + "<html lang=\"sq\" xmlns=\"http://www.w3.org/1999/xhtml\">\n"
                + "<head>\n"
                + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n"
                + "<meta name=\"color-scheme\" content=\"light\">\n"
                + "<meta name=\"supported-color-schemes\" content=\"light\">\n"
                + "<title>" + escape(subject) + "</title>\n"
                + "</head>\n"
                + "<body style=\"margin:0;padding:0;background-color:#f4f4f7;\">\n"
                + "<div style=\"display:none;max-height:0;max-width:0;overflow:hidden;opacity:0;"
                + "font-size:1px;line-height:1px;color:#f4f4f7;mso-hide:all;\">"
                + escape(preheader(text)) + "</div>\n"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " bgcolor=\"#f4f4f7\" style=\"background-color:#f4f4f7;\">\n"
                + "<tr><td align=\"center\" style=\"padding:24px 12px;\">\n"
                + "<table role=\"presentation\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"width:100%;max-width:600px;\">\n"
                + "<tr><td bgcolor=\"" + PRIMARY + "\" style=\"background-color:" + PRIMARY + ";"
                + "border-radius:12px 12px 0 0;padding:20px 28px;\">\n"
                + "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">\n"
                + "<tr>" + logoCell(logoUrl)
                + "<td valign=\"middle\" style=\"vertical-align:middle;" + FONT
                + "font-size:24px;line-height:1.2;font-weight:bold;letter-spacing:0.5px;color:#ffffff;\">"
                + "Omnia</td></tr>\n"
                + "</table>\n"
                + "</td></tr>\n"
                + "<tr><td bgcolor=\"#ffffff\" style=\"background-color:#ffffff;border:1px solid #e5e7eb;"
                + "border-top:0;border-radius:0 0 12px 12px;padding:28px 28px 12px 28px;" + FONT
                + "font-size:16px;line-height:1.6;color:#1f2937;\">\n"
                + content
                + "</td></tr>\n"
                + "<tr><td align=\"center\" style=\"padding:16px 12px;" + FONT
                + "font-size:12px;line-height:1.5;color:#6b7280;\">" + escape(FOOTER) + "</td></tr>\n"
                + "</table>\n"
                + "</td></tr>\n"
                + "</table>\n"
                + "</body>\n"
                + "</html>\n";
    }

    /** Only absolute http/https URLs without whitespace or control characters may become links. */
    static boolean isSafeUrl(String url) {
        if (url == null) {
            return false;
        }
        String u = url.strip();
        String lower = u.toLowerCase(java.util.Locale.ROOT);
        if (!(lower.startsWith("http://") || lower.startsWith("https://"))) {
            return false;
        }
        return u.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c));
    }

    /**
     * The hidden preview line: the first sentence of the mail. A leading salutation line
     * ("Përshëndetje Ana,") is skipped so the preview says what the mail is about.
     */
    static String preheader(String text) {
        if (text == null) {
            return "";
        }
        String[] blocks = text.strip().split("\n\\s*\n");
        String first = blocks[0];
        if (blocks.length > 1 && first.strip().endsWith(",")) {
            first = blocks[1];
        }
        String flat = first.replaceAll("\\s+", " ").strip();
        Matcher end = Pattern.compile("[.!?](\\s|$)").matcher(flat);
        String sentence = end.find() ? flat.substring(0, end.start() + 1) : flat;
        return sentence.length() > PREHEADER_MAX
                ? sentence.substring(0, PREHEADER_MAX - 1) + "…"
                : sentence;
    }

    static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * The logo in front of the name: 40x40 on white, then a 12px gap. The alt text is empty so a
     * blocked picture leaves nothing behind and the header reads just "Omnia".
     */
    private static String logoCell(String logoUrl) {
        if (!isSafeUrl(logoUrl)) {
            return "";
        }
        return "<td width=\"40\" valign=\"middle\" style=\"vertical-align:middle;padding:0 12px 0 0;\">"
                + "<img src=\"" + escape(logoUrl.strip()) + "\" width=\"40\" height=\"40\" alt=\"\" border=\"0\""
                + " style=\"display:block;width:40px;height:40px;border:0;outline:none;"
                + "background-color:#ffffff;border-radius:8px;\"></td>\n";
    }

    private static void closeParagraph(StringBuilder content, StringBuilder paragraph) {
        if (paragraph.length() > 0) {
            content.append("<p style=\"margin:0 0 16px 0;\">").append(paragraph).append("</p>\n");
            paragraph.setLength(0);
        }
    }

    /** Escapes one line of text; bare http/https URLs in it become links. */
    private static String linkify(String line) {
        StringBuilder out = new StringBuilder();
        Matcher m = URL.matcher(line);
        int from = 0;
        while (m.find()) {
            String url = m.group();
            // Punctuation that ends the sentence is not part of the address.
            int end = url.length();
            while (end > 0 && ".,;:!?)".indexOf(url.charAt(end - 1)) >= 0) {
                end--;
            }
            url = url.substring(0, end);
            if (!isSafeUrl(url)) {
                continue;
            }
            out.append(escape(line.substring(from, m.start())));
            out.append("<a href=\"").append(escape(url)).append("\" target=\"_blank\" rel=\"noopener noreferrer\""
                    + " style=\"color:" + PRIMARY + ";text-decoration:underline;word-break:break-all;\">")
                    .append(escape(url)).append("</a>");
            from = m.start() + end;
        }
        out.append(escape(line.substring(from)));
        return out.toString();
    }

    private static String button(String url, String label) {
        String href = escape(url);
        return "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"margin:4px 0 12px 0;\">\n"
                + "<tr><td align=\"center\" bgcolor=\"" + PRIMARY + "\" style=\"background-color:" + PRIMARY + ";"
                + "border-radius:8px;\">"
                + "<a href=\"" + href + "\" target=\"_blank\" rel=\"noopener noreferrer\" style=\"display:inline-block;"
                + "padding:13px 28px;" + FONT + "font-size:16px;line-height:1.2;font-weight:bold;color:#ffffff;"
                + "text-decoration:none;border-radius:8px;\">" + escape(label) + "</a></td></tr>\n"
                + "</table>\n"
                + "<p style=\"margin:0 0 16px 0;font-size:13px;line-height:1.5;color:#6b7280;word-break:break-all;\">"
                + "<a href=\"" + href + "\" target=\"_blank\" rel=\"noopener noreferrer\" style=\"color:" + PRIMARY + ";"
                + "text-decoration:underline;\">" + href + "</a></p>\n";
    }
}
