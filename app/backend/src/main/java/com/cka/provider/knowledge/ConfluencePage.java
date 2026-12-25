package com.cka.provider.knowledge;

import com.cka.core.CapturedContent;
import com.cka.core.Summary;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.LinkReferenceDefinition;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.SourceSpan;
import org.commonmark.node.Text;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.InlineParserContext;
import org.commonmark.parser.Parser;
import org.commonmark.parser.beta.LinkInfo;
import org.commonmark.parser.beta.LinkResult;
import org.commonmark.parser.beta.Scanner;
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

    private static final Parser MARKDOWN = Parser.builder()
            .includeSourceSpans(IncludeSourceSpans.BLOCKS)
            .linkProcessor(ConfluencePage::asWritten)
            .build();

    /** "[142]" is a ticket, also where a line "[142]: closed" would make it a link. */
    private static LinkResult asWritten(LinkInfo link, Scanner scanner, InlineParserContext context) {
        var text = link.text(scanner);
        var label = link.label();
        var name = label == null || label.isEmpty() ? text : label;
        return link.destination() != null || context.getDefinition(LinkReferenceDefinition.class, name) == null
                ? LinkResult.none()
                : LinkResult.replaceWith(
                        new Text("[" + text + "]" + (label == null ? "" : "[" + label + "]")), scanner.position());
    }

    /** What a model writes is text: its HTML is escaped. */
    private static final HtmlRenderer STORAGE =
            HtmlRenderer.builder().escapeHtml(true).build();

    /** Stands for a line break in code, whose spaces and empty lines stay as they are. */
    private static final char CODE_LINE = '\uE000';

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
        var written = MarkdownVaultKnowledgeProvider.demoted(markdown);
        var parsed = MARKDOWN.parse(written);
        parsed.accept(new AsWritten(written.lines().toList()));
        // Last, because Markdown can spell any character: "&#1;".
        return "<h1>" + text(heading) + "</h1>" + printable(STORAGE.render(parsed));
    }

    /** Changes what would load something, or would not show what the summary says. */
    @RequiredArgsConstructor
    private static final class AsWritten extends AbstractVisitor {

        private final List<String> lines;

        /** A link instead, because opening the page would tell the picture's server so, and who did. */
        @Override
        public void visit(Image image) {
            var words = wordsOf(image);
            var link = new Link(image.getDestination(), image.getTitle());
            link.appendChild(new Text(words.isBlank() ? image.getDestination() : words));
            image.insertBefore(link);
            image.unlink();
            visit(link);
        }

        /** Confluence takes no link inside another, and nothing else than a web or mail address is worth opening. */
        @Override
        public void visit(Link link) {
            visitChildren(link);
            var isInLink = false;
            for (var parent = link.getParent(); parent != null; parent = parent.getParent()) {
                isInLink |= parent instanceof Link;
            }
            var address = link.getDestination();
            var isUsable = address.matches("(?i)(https?|mailto):.+");
            if (isUsable && !isInLink) {
                return;
            }
            var isShown = isUsable || address.isEmpty() || wordsOf(link).equals(address);
            while (link.getFirstChild() != null) {
                link.insertBefore(link.getFirstChild());
            }
            if (!isShown) {
                link.insertBefore(new Text(" (" + address + ")"));
            }
            link.unlink();
        }

        private static String wordsOf(org.commonmark.node.Node node) {
            var words = new StringBuilder();
            node.accept(new AbstractVisitor() {
                @Override
                public void visit(Text text) {
                    words.append(text.getLiteral());
                }

                @Override
                public void visit(Code code) {
                    words.append(code.getLiteral());
                }

                @Override
                public void visit(SoftLineBreak end) {
                    words.append(' ');
                }

                @Override
                public void visit(HardLineBreak end) {
                    words.append(' ');
                }
            });
            return words.toString();
        }

        /** "[142]: closed" is where a link leads, to Markdown, and would not be shown. */
        @Override
        public void visit(LinkReferenceDefinition definition) {
            var paragraph = new Paragraph();
            for (var span : definition.getSourceSpans()) {
                paragraph.appendChild(new Text(sourceOf(span)));
                paragraph.appendChild(new SoftLineBreak());
            }
            definition.insertAfter(paragraph);
            definition.unlink();
        }

        /** "142." then "149." are tickets, and a list would count on from the first: 142, 143. */
        @Override
        public void visit(OrderedList list) {
            visitChildren(list);
            var numbers = new ArrayList<String>();
            var isCount = true;
            for (var item = list.getFirstChild(); item != null; item = item.getNext()) {
                numbers.add(sourceOf(item.getSourceSpans().getFirst())
                        .stripLeading()
                        .replaceFirst("(?s)^(\\d+[.)]).*", "$1"));
                isCount &= numbers.getLast().matches("0*" + numbers.size() + "\\D");
            }
            if (isCount) {
                return;
            }
            var bullets = new BulletList();
            bullets.setTight(list.isTight());
            for (var number : numbers) {
                var item = list.getFirstChild();
                if (!(item.getFirstChild() instanceof Paragraph)) {
                    item.prependChild(new Paragraph());
                }
                item.getFirstChild().prependChild(new Text(number + " "));
                bullets.appendChild(item);
            }
            list.insertAfter(bullets);
            list.unlink();
        }

        private String sourceOf(SourceSpan span) {
            return lines.get(span.getLineIndex()).substring(span.getColumnIndex());
        }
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
        var page = Jsoup.parse(storage.replace(CODE_LINE, ' '), org.jsoup.parser.Parser.xmlParser());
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
                                .replace(CODE_LINE, '\n')
                                .strip()
                        + "\n")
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
            case "p", "div", "table" -> {
                var text = blocks(element).strip();
                yield text.equals("\\") ? "" : "\n\n" + text + "\n\n";
            }
            case "tr" -> blocks(element).strip() + "\n";
            case "th", "td" -> blocks(element).strip() + " ";
            case "ul", "ol" -> "\n" + items(element) + (isNested(element) ? "" : "\n");
            case "blockquote" -> "\n\n" + indented(blocks(element).strip(), "> ", "> ") + "\n\n";
            case "strong", "b" -> marked(element, "**");
            case "del", "s" -> marked(element, "~~");
            case "em", "i" -> marked(element, "*");
            case "code" -> {
                var gap = element.wholeText().matches("(?s)`.*|.*`") ? " " : "";
                yield fence(element, 1) + gap + blocks(element) + gap + fence(element, 1);
            }
            case "pre", "ac:plain-text-body" -> {
                var code = element.wholeText().replaceFirst("\n$", "").replace('\n', CODE_LINE);
                yield "\n\n" + fence(element, 3) + CODE_LINE + code + CODE_LINE + fence(element, 3) + "\n\n";
            }
            case "a" -> "[" + blocks(element) + "](" + address(element.attr("href")) + ")";
            case "br" -> "\\\n";
            case "hr" -> "\n\n---\n\n";
            case "ac:task-list" -> "\n" + blocks(element) + "\n";
            case "ac:task" -> {
                var isDone = element.select("> ac|task-status").text().equals("complete");
                yield indented(blocks(element).strip(), isDone ? "- [x] " : "- [ ] ", "  ") + "\n";
            }
            case "time" -> element.attr("datetime");
            case "ri:user" -> "@somebody";
            // Only if the link has no words of its own.
            case "ri:page" -> element.siblingElements().isEmpty() ? element.attr("ri:content-title") : "";
            // What a Jira, a status or an expand macro shows. The others are settings.
            case "ac:parameter" -> Set.of("key", "title").contains(element.attr("ac:name")) ? element.text() + " " : "";
            case "ac:task-id", "ac:task-uuid", "ac:task-status" -> "";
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
        var start = list.attr("start");
        var number = start.matches("\\d{1,8}") ? Integer.parseInt(start) : 1;
        for (var item : list.children()) {
            var bullet = list.normalName().equals("ol") ? number++ + ". " : "- ";
            items.append(indented(blocks(item).strip(), bullet, " ".repeat(bullet.length())))
                    .append('\n');
        }
        return items.toString();
    }

    private static String indented(String text, String first, String others) {
        return first + text.replaceAll("[\n" + CODE_LINE + "]", "$0" + others);
    }

    private static String address(String href) {
        return href.matches(".*[\\s()].*") ? "<" + href + ">" : href;
    }

    /** Longer than any inside the code. */
    private static String fence(Element code, int atLeast) {
        var fence = "`".repeat(atLeast);
        while (code.wholeText().contains(fence)) {
            fence += "`";
        }
        return fence;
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
