package org.joget.apps.datalist.table;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.lang.StringEscapeUtils;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;

/**
 * The HTML of an export header or footer (List Builder, Export, Edit Header &amp; Footer).
 * <ul>
 * <li>{@link #sanitize(String)} keeps a small set of formatting tags and styles, so the text cannot
 * load anything from another server or run script, whatever a hash variable put in it.</li>
 * <li>{@link #toBlocks(String)} reads it as lines (blocks) of styled text runs, for the exports that
 * have their own styling (Excel, the table PDF).</li>
 * <li>{@link #toPlainText(String)} reads it as plain lines, for CSV and XML.</li>
 * </ul>
 */
public final class DataListExportHtml {

    /** The longest header or footer HTML kept (characters), images included. */
    public static final int MAX_HTML_LENGTH = 1024 * 1024;

    /** The longest list HTML kept for a template PDF (characters); the row limit keeps it far below. */
    public static final int MAX_BODY_LENGTH = 64 * 1024 * 1024;

    private static final Set<String> HTML_TAGS = new HashSet<String>(Arrays.asList(
            "p", "div", "span", "br", "b", "strong", "i", "em", "u", "s", "strike", "sub", "sup", "small",
            "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "blockquote", "pre", "hr",
            "table", "thead", "tbody", "tfoot", "tr", "td", "th", "img", "font", "a", "section", "article", "center",
            // the rest of what hash variable values may carry (StringUtil.stripHtmlRelaxed)
            "caption", "cite", "code", "col", "colgroup", "dd", "dl", "dt", "q"));

    private static final Set<String> STYLE_PROPERTIES = new HashSet<String>(Arrays.asList(
            "text-align", "font-size", "font-weight", "font-style", "text-decoration", "color",
            "background-color", "width", "height", "max-width", "max-height", "margin", "margin-top",
            "margin-bottom", "margin-left", "margin-right", "padding", "padding-top", "padding-bottom",
            "padding-left", "padding-right", "line-height", "vertical-align", "border", "border-top",
            "border-bottom", "border-left", "border-right", "border-collapse", "font-family"));

    private static final Set<String> BLOCK_TAGS = new HashSet<String>(Arrays.asList(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "tr", "table", "ul", "ol", "hr", "blockquote", "pre",
            "dl", "dt", "dd", "caption"));

    private static final Pattern IMAGE_DATA_URI = Pattern.compile("^data:image/(png|jpe?g|gif|bmp);base64,[A-Za-z0-9+/=\\s]+$", Pattern.CASE_INSENSITIVE);
    /** What the header, footer and template PDF HTML may keep: formatting only. */
    private static final Safelist SAFELIST = new Safelist()
            .addTags("p", "div", "span", "br", "b", "strong", "i", "em", "u", "s", "strike", "sub", "sup", "small",
                    "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "blockquote", "pre", "hr",
                    "table", "thead", "tbody", "tfoot", "tr", "td", "th", "img", "font", "dl", "dt", "dd", "caption")
            .addAttributes(":all", "style", "align", "class", "dir")
            .addAttributes("td", "colspan", "rowspan", "width")
            .addAttributes("th", "colspan", "rowspan", "width")
            .addAttributes("table", "width", "border", "cellpadding", "cellspacing")
            .addAttributes("img", "src", "alt", "width", "height")
            .addAttributes("font", "color", "size")
            // checked again in sanitize: only data:image URIs and paths on this server are kept
            .addProtocols("img", "src", "data", "http", "https")
            .preserveRelativeLinks(true);
    private static final Pattern TAG = Pattern.compile("</?([a-zA-Z][a-zA-Z0-9]*)(\\s[^<>]*)?/?>");
    private static final Pattern SAFE_PATH = Pattern.compile("[A-Za-z0-9_./%~+=:@!$*,;-]+");
    private static final Pattern CSS_IMPORT = Pattern.compile("(?i)@import[^;{}]*;?");
    private static final Pattern CSS_FONT_FACE = Pattern.compile("(?i)@font-face\\s*\\{[^}]*\\}?");
    private static final Pattern CSS_AT_RULE = Pattern.compile("(?i)@import|@font-face");
    private static final Pattern CSS_URL = Pattern.compile("(?i)url\\s*\\(");
    private static final Pattern CSS_EXPRESSION = Pattern.compile("(?i)expression\\s*\\(");
    private static final Pattern CSS_BEHAVIOR = Pattern.compile("(?i)behavior\\s*:");
    private static final Pattern HEX6 = Pattern.compile("#[0-9a-f]{6}");
    private static final Pattern HEX3 = Pattern.compile("#[0-9a-f]{3}");
    private static final Pattern RGB = Pattern.compile("rgba?\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})");

    private DataListExportHtml() {
    }

    /**
     * @param value a header or footer value: HTML, or plain text with line breaks
     * @return true when the value is HTML
     */
    public static boolean isHtml(String value) {
        if (value == null) {
            return false;
        }
        // only known formatting tags count, so text such as "Report <draft>" stays text
        Matcher m = TAG.matcher(value);
        while (m.find()) {
            if (HTML_TAGS.contains(m.group(1).toLowerCase(Locale.ENGLISH))) {
                return true;
            }
        }
        return false;
    }

    /**
     * A header or footer value as HTML: HTML as it is; plain text (a value from before the editor,
     * or set by other code) with its line breaks as {@code <br>} and {@code <} escaped, so text such
     * as "Report <draft>" stays text. {@code &} is not escaped: its hash variable values are already
     * cleaned of unsafe HTML by the hash variable processing.
     */
    public static String toHtml(String value) {
        if (value == null) {
            return "";
        }
        if (isHtml(value)) {
            return value;
        }
        // "<" is escaped so text such as "Report <draft>" stays text; "&" is left alone so values
        // that are already entity-encoded are not encoded twice
        return value.replace("<", "&lt;").replace("\r\n", "\n").replace('\r', '\n').replace("\n", "<br/>");
    }

    /**
     * Plain text as HTML: always escaped (even when it looks like markup), line breaks as {@code <br>}.
     */
    public static String textToHtml(String text) {
        if (text == null) {
            return "";
        }
        return StringEscapeUtils.escapeHtml(text.replace("\r\n", "\n").replace('\r', '\n')).replace("\n", "<br/>");
    }

    /**
     * Keeps formatting tags (paragraphs, headings, line breaks, bold, italic, underline, lists, simple
     * tables, images) and the style properties that format text, and drops everything else: scripts,
     * event attributes, links, forms, frames, style sheets, and any {@code url()} or expression in a
     * style. An image source must be a {@code data:image/...} URI or a path on this server
     * (starting with a single "/").
     * @param html the HTML, may be null
     * @return the safe HTML (body content), empty for none
     */
    public static String sanitize(String html) {
        return sanitize(html, MAX_HTML_LENGTH);
    }

    /**
     * Like {@link #sanitize(String)}, with another length limit (e.g. for a whole list).
     */
    public static String sanitize(String html, int maxLength) {
        if (html == null || html.trim().isEmpty()) {
            return "";
        }
        if (html.length() > maxLength) {
            html = html.substring(0, maxLength);
        }
        Document result = new Cleaner(SAFELIST).clean(Jsoup.parseBodyFragment(html, "http://localhost.invalid/"));
        for (Element element : result.body().getAllElements()) {
            if (element.hasAttr("style")) {
                String style = cleanStyle(element.attr("style"));
                if (style.isEmpty()) {
                    element.removeAttr("style");
                } else {
                    element.attr("style", style);
                }
            }
        }
        for (Element img : result.body().getElementsByTag("img")) {
            String src = img.attr("src").trim();
            if (!isSafeImageSource(src)) {
                img.remove();
            } else {
                img.attr("src", src);
            }
        }
        result.outputSettings().prettyPrint(false);
        return result.body().html();
    }

    /**
     * @param src an image source
     * @return true for a data URI of a common image type, or a path on this server
     */
    public static boolean isSafeImageSource(String src) {
        if (src == null) {
            return false;
        }
        if (IMAGE_DATA_URI.matcher(src).matches()) {
            return true;
        }
        // a path on this server: "/..." but not "//host"; no scheme, no backslash tricks
        // a path only: no query or fragment (the PDF renderer treats some paths specially)
        return src.startsWith("/") && !src.startsWith("//") && src.indexOf('\\') < 0 && !src.contains("..")
                && SAFE_PATH.matcher(src).matches();
    }

    /**
     * Keeps only the allowed style properties, and drops any value with url(), expression(),
     * an import, a backslash escape or angle brackets.
     */
    static String cleanStyle(String style) {
        StringBuilder out = new StringBuilder();
        for (String declaration : style.split(";")) {
            int colon = declaration.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = declaration.substring(0, colon).trim().toLowerCase(Locale.ENGLISH);
            String value = declaration.substring(colon + 1).trim();
            String lower = value.toLowerCase(Locale.ENGLISH);
            if (!STYLE_PROPERTIES.contains(name) || value.isEmpty() || lower.contains("url") || lower.contains("expression")
                    || lower.contains("@") || value.indexOf('\\') >= 0 || value.indexOf('<') >= 0 || value.indexOf('>') >= 0
                    || lower.contains("javascript") || lower.contains("behavior")) {
                continue;
            }
            if (out.length() > 0) {
                out.append("; ");
            }
            out.append(name).append(": ").append(value);
        }
        return out.toString();
    }

    /** The longest style sheet kept for a PDF (characters). */
    public static final int MAX_CSS_LENGTH = 1024 * 1024;

    /** Nesting deeper than this (e.g. "ururl(l(") is not a style sheet: nothing is kept. */
    static final int MAX_CSS_PASSES = 50;

    /**
     * Keeps a style sheet for the PDF to formatting only: no {@code @import}, no {@code @font-face},
     * no {@code url()} other than a data URI of an image, no expressions.
     * <p>
     * Only characters that stay in the PDF's XHTML are kept (the PDF code drops the others later,
     * which could join pieces up), and no {@code <} or backslash; then whatever could load something
     * is removed until nothing changes. Each pass is linear and the passes are bounded.
     * <p>
     * Not kept, by design: backslash escapes (e.g. {@code content:"\\201C"}), {@code <} in content
     * strings, and data URIs split over several lines.
     * @param css the style sheet, may be null
     * @return the cleaned style sheet, empty when it cannot be cleaned
     */
    public static String sanitizeCss(String css) {
        if (css == null) {
            return "";
        }
        StringBuilder in = new StringBuilder(Math.min(css.length(), MAX_CSS_LENGTH));
        for (int i = 0; i < css.length() && in.length() < MAX_CSS_LENGTH; ) {
            int cp = css.codePointAt(i);
            i += Character.charCount(cp);
            boolean xmlLegal = cp == 0x9 || cp == 0xA || cp == 0xD || (cp >= 0x20 && cp <= 0xD7FF)
                    || (cp >= 0xE000 && cp <= 0xFFFD) || (cp >= 0x10000 && cp <= 0x10FFFF);
            if (!xmlLegal || (cp >= 0x7F && cp <= 0x9F) || cp == '\\' || cp == '<' || cp == DATA_START || cp == DATA_END) {
                continue;
            }
            in.appendCodePoint(cp);
        }
        String clean = in.toString();
        // set the data URIs of images aside, under markers the input cannot hold
        List<String> kept = new ArrayList<String>();
        Matcher matcher = CSS_DATA_URI.matcher(clean);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            kept.add("url(" + matcher.group(1) + ")");
            matcher.appendReplacement(sb, Matcher.quoteReplacement(DATA_START + String.valueOf(kept.size() - 1) + DATA_END));
        }
        matcher.appendTail(sb);
        clean = sb.toString();
        // remove what could load something until nothing changes; every change makes the text shorter
        String before;
        int passes = 0;
        do {
            if (++passes > MAX_CSS_PASSES) {
                return "";
            }
            before = clean;
            clean = CSS_IMPORT.matcher(clean).replaceAll("");
            clean = CSS_FONT_FACE.matcher(clean).replaceAll("");
            clean = CSS_AT_RULE.matcher(clean).replaceAll("");
            clean = CSS_URL.matcher(clean).replaceAll("(");
            clean = CSS_EXPRESSION.matcher(clean).replaceAll("(");
            clean = CSS_BEHAVIOR.matcher(clean).replaceAll("x:")
                    .replace("]]>", "]]");
        } while (!clean.equals(before));
        // a second check: after the loop nothing should match; if anything does, drop the style sheet
        if (UNSAFE_CSS.matcher(clean).find()) {
            return "";
        }
        // put the data URIs back in one pass
        Matcher marker = DATA_MARKER.matcher(clean);
        StringBuffer restored = new StringBuffer(clean.length());
        while (marker.find()) {
            int index = Integer.parseInt(marker.group(1));
            marker.appendReplacement(restored, Matcher.quoteReplacement(index < kept.size() ? kept.get(index) : ""));
        }
        marker.appendTail(restored);
        return restored.toString();
    }

    /** A url() of an image data URI; the base64 class cannot run past the closing parenthesis. */
    private static final Pattern CSS_DATA_URI = Pattern.compile("(?i)url\\(\\s*['\"]?(data:image/(?:png|jpe?g|gif|bmp);base64,[A-Za-z0-9+/=]{1,8000000})['\"]?\\s*\\)");
    private static final Pattern UNSAFE_CSS = Pattern.compile("(?i)url\\s*\\(|@import|@font-face|expression\\s*\\(|behavior\\s*:|]]>");
    private static final Pattern DATA_MARKER = Pattern.compile("\uE000(\\d{1,9})\uE001");
    private static final char DATA_START = '\uE000';
    private static final char DATA_END = '\uE001';

    /** One styled piece of text. */
    public static final class Run {
        public final String text;
        public final boolean bold;
        public final boolean italic;
        public final boolean underline;
        /** Font size in points, 0 for the export's own size. */
        public final float size;
        /** Colour as "#rrggbb", or null. */
        public final String color;

        Run(String text, Style style) {
            this.text = text;
            this.bold = style.bold;
            this.italic = style.italic;
            this.underline = style.underline;
            this.size = style.size;
            this.color = style.color;
        }

        /** @return a key for the style (not the text), to share fonts between runs */
        public String styleKey() {
            return bold + "|" + italic + "|" + underline + "|" + size + "|" + color;
        }
    }

    /** One line: an alignment and either text runs or an image. */
    public static final class Block {
        /** "left", "center" or "right" ("start" and "end" are resolved by the reading direction). */
        public String align;
        /** True for a right-to-left line (its dir attribute, or its first strong character). */
        public boolean rtl;
        private String dir;
        public final List<Run> runs = new ArrayList<Run>();
        /** Image source (see {@link #isSafeImageSource(String)}), or null. */
        public String image;
        public float imageWidth;
        public float imageHeight;

        Block(Style style) {
            this.align = style.align;
            this.dir = style.dir;
        }

        /** Works out the direction and resolves "start" and "end". */
        void finish() {
            if (dir != null) {
                rtl = "rtl".equals(dir);
            } else {
                String text = getText();
                for (int i = 0; i < text.length(); ) {
                    int cp = text.codePointAt(i);
                    byte d = Character.getDirectionality(cp);
                    if (d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) {
                        rtl = true;
                        break;
                    } else if (d == Character.DIRECTIONALITY_LEFT_TO_RIGHT) {
                        break;
                    }
                    i += Character.charCount(cp);
                }
            }
            if ("start".equals(align)) {
                align = rtl ? "right" : "left";
            } else if ("end".equals(align)) {
                align = rtl ? "left" : "right";
            }
        }

        /** @return the text of the line */
        public String getText() {
            StringBuilder sb = new StringBuilder();
            for (Run run : runs) {
                sb.append(run.text);
            }
            return sb.toString();
        }

        public boolean isEmpty() {
            return image == null && getText().trim().isEmpty();
        }
    }

    private static final class Style {
        boolean bold;
        boolean italic;
        boolean underline;
        float size;
        String color;
        String align = "start";
        String dir;

        Style copy() {
            Style s = new Style();
            s.bold = bold;
            s.italic = italic;
            s.underline = underline;
            s.size = size;
            s.color = color;
            s.align = align;
            s.dir = dir;
            return s;
        }
    }

    /**
     * Reads safe HTML as lines. Each paragraph, heading, list item, table row and line break starts
     * a new line; empty lines are kept only between lines with text.
     * @param safeHtml HTML from {@link #sanitize(String)}
     * @return the lines, never null
     */
    public static List<Block> toBlocks(String safeHtml) {
        List<Block> blocks = new ArrayList<Block>();
        if (safeHtml == null || safeHtml.trim().isEmpty()) {
            return blocks;
        }
        Document doc = Jsoup.parseBodyFragment(safeHtml);
        Style root = new Style();
        Block[] current = new Block[]{null};
        walk(doc.body(), root, blocks, current);
        // drop empty lines at the start and the end
        while (!blocks.isEmpty() && blocks.get(0).isEmpty()) {
            blocks.remove(0);
        }
        while (!blocks.isEmpty() && blocks.get(blocks.size() - 1).isEmpty()) {
            blocks.remove(blocks.size() - 1);
        }
        for (Block block : blocks) {
            block.finish();
        }
        return blocks;
    }

    private static void walk(Element element, Style parent, List<Block> blocks, Block[] current) {
        Style style = applyElementStyle(element, parent.copy());
        String tag = element.tagName();
        boolean block = BLOCK_TAGS.contains(tag);
        if (block) {
            current[0] = null;
        }
        if ("br".equals(tag)) {
            if (current[0] == null) {
                current[0] = new Block(style);
                blocks.add(current[0]);
            }
            current[0] = null;
            return;
        }
        if ("img".equals(tag)) {
            Block image = new Block(style);
            image.image = element.attr("src");
            image.imageWidth = parseLength(element.hasAttr("width") ? element.attr("width") : styleValue(element, "width"));
            image.imageHeight = parseLength(element.hasAttr("height") ? element.attr("height") : styleValue(element, "height"));
            blocks.add(image);
            current[0] = null;
            return;
        }
        if ("td".equals(tag) || "th".equals(tag)) {
            // table cells of one row stay on one line, separated by a space
            if (current[0] != null && !current[0].runs.isEmpty()) {
                current[0].runs.add(new Run("  ", style));
            }
        }
        for (Node child : element.childNodes()) {
            if (child instanceof TextNode) {
                String text = ((TextNode) child).text();
                if (!text.isEmpty()) {
                    if (current[0] == null) {
                        if (text.trim().isEmpty()) {
                            continue;
                        }
                        current[0] = new Block(style);
                        blocks.add(current[0]);
                        text = stripLeading(text);
                    }
                    current[0].runs.add(new Run(text, style));
                }
            } else if (child instanceof Element) {
                walk((Element) child, style, blocks, current);
            }
        }
        if (block) {
            current[0] = null;
        }
    }

    private static String stripLeading(String text) {
        int i = 0;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return text.substring(i);
    }

    private static Style applyElementStyle(Element element, Style style) {
        String tag = element.tagName();
        if ("b".equals(tag) || "strong".equals(tag) || "th".equals(tag)) {
            style.bold = true;
        } else if ("i".equals(tag) || "em".equals(tag)) {
            style.italic = true;
        } else if ("u".equals(tag)) {
            style.underline = true;
        } else if (tag.length() == 2 && tag.charAt(0) == 'h' && Character.isDigit(tag.charAt(1))) {
            style.bold = true;
            float[] sizes = {0, 20, 16, 14, 12, 11, 10};
            int level = tag.charAt(1) - '0';
            if (level >= 1 && level <= 6) {
                style.size = sizes[level];
            }
        } else if ("small".equals(tag)) {
            style.size = 8;
        }
        String align = element.attr("align");
        String textAlign = styleValue(element, "text-align");
        if (textAlign != null) {
            align = textAlign;
        }
        if (align != null && !align.isEmpty()) {
            align = align.trim().toLowerCase(Locale.ENGLISH);
            if ("center".equals(align) || "right".equals(align) || "left".equals(align)) {
                style.align = align;
            } else if ("justify".equals(align) || "start".equals(align)) {
                style.align = "start";
            } else if ("end".equals(align)) {
                style.align = "end";
            }
        }
        String dir = element.attr("dir");
        if ("rtl".equalsIgnoreCase(dir) || "ltr".equalsIgnoreCase(dir)) {
            style.dir = dir.toLowerCase(Locale.ENGLISH);
        }
        String weight = styleValue(element, "font-weight");
        if (weight != null) {
            weight = weight.trim().toLowerCase(Locale.ENGLISH);
            style.bold = "bold".equals(weight) || "bolder".equals(weight) || (weight.matches("\\d+") && Integer.parseInt(weight) >= 600);
        }
        String fontStyle = styleValue(element, "font-style");
        if (fontStyle != null) {
            style.italic = fontStyle.toLowerCase(Locale.ENGLISH).contains("italic");
        }
        String decoration = styleValue(element, "text-decoration");
        if (decoration != null) {
            style.underline = decoration.toLowerCase(Locale.ENGLISH).contains("underline");
        }
        String size = styleValue(element, "font-size");
        if (size != null) {
            float points = parseFontSize(size, style.size);
            if (points > 0) {
                style.size = points;
            }
        }
        String color = styleValue(element, "color");
        if (color == null && "font".equals(tag) && element.hasAttr("color")) {
            color = element.attr("color");
        }
        if (color != null) {
            String hex = toHexColor(color);
            if (hex != null) {
                style.color = hex;
            }
        }
        return style;
    }

    private static String styleValue(Element element, String property) {
        String style = element.attr("style");
        if (style == null || style.isEmpty()) {
            return null;
        }
        String value = null;
        for (String declaration : style.split(";")) {
            int colon = declaration.indexOf(':');
            if (colon > 0 && declaration.substring(0, colon).trim().equalsIgnoreCase(property)) {
                value = declaration.substring(colon + 1).trim();
            }
        }
        return value;
    }

    /**
     * @param value a CSS font size: "18pt", "24px", "1.5em", "large"
     * @param current the size it is relative to (for em and %), 0 for the default
     * @return the size in points, 0 when not understood
     */
    static float parseFontSize(String value, float current) {
        String v = value.trim().toLowerCase(Locale.ENGLISH);
        float base = current > 0 ? current : 10;
        try {
            if (v.endsWith("pt")) {
                return clampSize(Float.parseFloat(v.substring(0, v.length() - 2).trim()));
            } else if (v.endsWith("px")) {
                return clampSize(Float.parseFloat(v.substring(0, v.length() - 2).trim()) * 0.75f);
            } else if (v.endsWith("rem") || v.endsWith("em")) {
                return clampSize(Float.parseFloat(v.replace("rem", "").replace("em", "").trim()) * base);
            } else if (v.endsWith("%")) {
                return clampSize(Float.parseFloat(v.substring(0, v.length() - 1).trim()) * base / 100f);
            }
        } catch (NumberFormatException e) {
            return 0;
        }
        switch (v) {
            case "xx-small": return 7;
            case "x-small": return 7.5f;
            case "small": return 10;
            case "medium": return 12;
            case "large": return 13.5f;
            case "x-large": return 18;
            case "xx-large": return 24;
            default: return 0;
        }
    }

    private static float clampSize(float size) {
        return Math.max(4, Math.min(size, 72));
    }

    private static float parseLength(String value) {
        if (value == null) {
            return 0;
        }
        String v = value.trim().toLowerCase(Locale.ENGLISH).replace("px", "").trim();
        try {
            float f = Float.parseFloat(v);
            return f > 0 && f < 5000 ? f : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * @param color "#rgb", "#rrggbb", "rgb(r, g, b)" or a basic colour name
     * @return "#rrggbb", or null when not understood
     */
    static String toHexColor(String color) {
        String c = color.trim().toLowerCase(Locale.ENGLISH);
        if (HEX6.matcher(c).matches()) {
            return c;
        }
        if (HEX3.matcher(c).matches()) {
            return "#" + c.charAt(1) + c.charAt(1) + c.charAt(2) + c.charAt(2) + c.charAt(3) + c.charAt(3);
        }
        Matcher m = RGB.matcher(c);
        if (m.find()) {
            return String.format("#%02x%02x%02x", Math.min(255, Integer.parseInt(m.group(1))), Math.min(255, Integer.parseInt(m.group(2))), Math.min(255, Integer.parseInt(m.group(3))));
        }
        switch (c) {
            case "black": return "#000000";
            case "white": return "#ffffff";
            case "red": return "#ff0000";
            case "green": return "#008000";
            case "blue": return "#0000ff";
            case "gray": case "grey": return "#808080";
            case "orange": return "#ffa500";
            default: return null;
        }
    }

    /**
     * @param safeHtml HTML from {@link #sanitize(String)}
     * @return the text, one line per block; images are left out
     */
    public static String toPlainText(String safeHtml) {
        StringBuilder sb = new StringBuilder();
        for (Block block : toBlocks(safeHtml)) {
            if (block.image != null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(block.getText().replace(' ', ' ').replaceAll("\\s+$", ""));
        }
        return sb.toString();
    }
}
