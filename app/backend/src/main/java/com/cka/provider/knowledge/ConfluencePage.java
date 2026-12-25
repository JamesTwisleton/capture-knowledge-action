package com.cka.provider.knowledge;

import com.cka.core.CapturedContent;
import com.cka.core.Summary;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.CDataNode;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.springframework.web.util.HtmlUtils;

/**
 * A page's body, in Confluence's storage format, which is XHTML with its own macros: written from a meeting
 * and its summary, and read back as Markdown.
 *
 * @param includeTranscript whether everything that was said goes on the page, with the platform's own summary.
 *                          Everybody who can open the space can read and search it
 */
record ConfluencePage(boolean includeTranscript) {

    private static final Parser MARKDOWN = Parser.builder().build();

    /** What a model writes is text: its HTML is escaped, and only web and mail addresses become links. */
    private static final HtmlRenderer STORAGE =
            HtmlRenderer.builder().escapeHtml(true).sanitizeUrls(true).build();

    private static final Set<String> BLOCKS = Set.of(
            "h1",
            "h2",
            "h3",
            "h4",
            "h5",
            "h6",
            "p",
            "div",
            "ul",
            "ol",
            "li",
            "blockquote",
            "pre",
            "hr",
            "table",
            "tbody",
            "tr",
            "th",
            "td",
            "ac:structured-macro",
            "ac:rich-text-body",
            "ac:plain-text-body");

    /** The page's properties, as Confluence calls them. The page does not show them. */
    private static final String PROPERTIES = """
            <ac:structured-macro ac:name="details"><ac:parameter ac:name="hidden">true</ac:parameter>\
            <ac:rich-text-body><table><tbody><tr><th>cka-pipeline</th><td>%s</td></tr></tbody></table>\
            </ac:rich-text-body></ac:structured-macro>""";

    String write(String pipelineId, CapturedContent content, Summary summary) {
        var producedBy = summary.producedBy();
        var body = new StringBuilder()
                .append("<p>")
                .append(
                        CapturedContent.UNKNOWN_CONTENT_TYPE.equals(content.contentType())
                                ? "Capture type: unknown, used default summary prompt"
                                : "Capture type: " + text(content.contentType()))
                .append(" · ")
                .append(source(content.sourceUri()))
                .append("</p><p>Summarised by ")
                .append(text(producedBy.provider() + "/" + producedBy.model()))
                .append(", prompt v")
                .append(summary.promptVersion())
                .append("</p>")
                .append(section("Summary", summary.text()));
        if (includeTranscript) {
            if (content.platformSummary() != null) {
                body.append(section("The platform's own summary", content.platformSummary()));
            }
            body.append("<h1>Transcript</h1>");
            content.transcript()
                    .lines()
                    .filter(line -> !line.isBlank())
                    .forEach(line -> body.append("<p>").append(text(line)).append("</p>"));
        }
        return body.append(PROPERTIES.formatted(text(pipelineId))).toString();
    }

    private static String section(String heading, String markdown) {
        var parsed = MARKDOWN.parse(printable(MarkdownVaultKnowledgeProvider.demoted(markdown)));
        parsed.accept(new AbstractVisitor() {
            /** A link instead, because opening the page would tell the image's server so, and who did. */
            @Override
            public void visit(Image image) {
                visitChildren(image);
                var link = new Link(image.getDestination(), image.getTitle());
                while (image.getFirstChild() != null) {
                    link.appendChild(image.getFirstChild());
                }
                image.insertAfter(link);
                image.unlink();
            }
        });
        return "<h1>" + text(heading) + "</h1>" + STORAGE.render(parsed);
    }

    /** Of a file dropped into a folder only the name, because its address means nothing to whoever reads the page. */
    private static String source(String uri) {
        return uri.startsWith("https://")
                ? "<a href=\"" + text(uri) + "\">Recording</a>"
                : "From " + text(MarkdownVaultKnowledgeProvider.fileName(uri));
    }

    private static String text(String text) {
        return HtmlUtils.htmlEscape(printable(text), "UTF-8");
    }

    /** XML has no way to write any other control character, or half of a pair. */
    static String printable(String text) {
        return text.replaceAll("[\\p{Cc}\\p{Cs}\\uFFFE\\uFFFF&&[^\\n\\t]]", " ");
    }

    /**
     * Whatever people have made of the page since, as Markdown, and without its properties.
     *
     * @return empty if the page does not say that it is this pipeline's
     */
    static Optional<String> read(String pipelineId, String storage) {
        var page = Jsoup.parse(storage, org.jsoup.parser.Parser.xmlParser());
        page.outputSettings().prettyPrint(false);
        var isThisPipelines = false;
        for (var name : page.select("th")) {
            if (name.text().strip().equals("cka-pipeline")) {
                isThisPipelines |= name.nextElementSibling() != null
                        && name.nextElementSibling().text().strip().equals(pipelineId);
                Optional.ofNullable(name.closest("ac|structured-macro")).ifPresent(Node::remove);
            }
        }
        return isThisPipelines
                ? Optional.of(blocks(page)
                                .replaceAll(" +\n", "\n")
                                .replaceAll("\n{3,}", "\n\n")
                                .strip() + "\n")
                : Optional.empty();
    }

    private static String blocks(Node parent) {
        return parent.childNodes().stream().map(ConfluencePage::markdown).collect(Collectors.joining());
    }

    private static String markdown(Node node) {
        return switch (node) {
            case CDataNode text -> text.getWholeText();
            case TextNode text
            when text.isBlank() && (isBlock(text.previousSibling()) || isBlock(text.nextSibling())) -> "";
            // A line break in the source is only layout.
            case TextNode text -> text.getWholeText().replaceAll("[\\s\\u00A0]+", " ");
            case Element element -> markdown(element);
            default -> "";
        };
    }

    private static String markdown(Element element) {
        var name = element.normalName();
        return switch (name) {
            case "h1", "h2", "h3", "h4", "h5", "h6" ->
                "\n\n" + "#".repeat(name.charAt(1) - '0') + " "
                        + blocks(element).strip() + "\n\n";
            case "p", "div", "table" -> "\n\n" + blocks(element).strip() + "\n\n";
            case "tr" -> blocks(element).strip() + "\n";
            case "th", "td" -> blocks(element).strip() + " ";
            case "ul", "ol" -> "\n" + items(element) + (isNested(element) ? "" : "\n");
            case "blockquote" -> "\n\n" + indented(blocks(element).strip(), "> ", "> ") + "\n\n";
            case "strong", "b" -> marked(element, "**");
            case "em", "i" -> marked(element, "*");
            case "code" -> marked(element, "`");
            case "pre", "ac:plain-text-body" ->
                "\n\n```\n" + element.wholeText().strip() + "\n```\n\n";
            case "a" -> "[" + blocks(element) + "](" + element.attr("href") + ")";
            case "br" -> "\\\n";
            case "hr" -> "\n\n---\n\n";
            // A macro's settings are not on the page.
            case "ac:parameter" -> "";
            default -> blocks(element);
        };
    }

    private static boolean isBlock(Node node) {
        return node instanceof Element element && BLOCKS.contains(element.normalName());
    }

    private static boolean isNested(Element list) {
        return list.parent() != null && list.parent().normalName().equals("li");
    }

    private static String items(Element list) {
        var items = new StringBuilder();
        var number = 1;
        for (var item : list.children()) {
            var bullet = list.normalName().equals("ol") ? number++ + ". " : "- ";
            items.append(indented(blocks(item).strip(), bullet, " ".repeat(bullet.length())))
                    .append('\n');
        }
        return items.toString();
    }

    private static String indented(String text, String first, String others) {
        return first + text.replace("\n", "\n" + others);
    }

    /** Markdown does not take a space just inside its marks. */
    private static String marked(Element element, String mark) {
        var text = blocks(element);
        return text.isBlank()
                ? text
                : text.replaceFirst("^(\\s*)", "$1" + Matcher.quoteReplacement(mark))
                        .replaceFirst("(\\s*)$", Matcher.quoteReplacement(mark) + "$1");
    }
}
