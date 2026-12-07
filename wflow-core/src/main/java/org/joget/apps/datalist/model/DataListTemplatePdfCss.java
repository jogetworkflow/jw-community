package org.joget.apps.datalist.model;

/**
 * A list template that styles its own PDF export. When the List Builder's PDF Layout is "Follow the
 * list template", the template's HTML is printed without the userview theme, Bootstrap or any
 * script, so a grid of cards would come out as one plain column. A template that implements this
 * interface returns the style sheet that lays its HTML out on paper.
 *
 * <p>The PDF is made by Flying Saucer, which supports CSS 2.1: use widths, floats, inline-blocks
 * and tables, not flexbox or grid. The style sheet goes through the same filter as the list's own
 * PDF CSS ({@code @import}, {@code @font-face} and {@code url(...)} other than image data URIs are
 * removed). It comes after the base PDF styles and before the template's builder styles and the
 * list's Custom CSS for the PDF, so a designer can still override it.</p>
 */
public interface DataListTemplatePdfCss {

    /**
     * @return the CSS 2.1 style sheet for the template's PDF export, or null or empty for none
     */
    String getPdfCss();
}
