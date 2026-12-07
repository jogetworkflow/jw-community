# Joget

**Joget** is a next generation **open source no-code / low-code application platform** for faster, simpler digital transformation (DX).

Joget combines the best of **rapid application development**, **business process automation** and **workflow management** in a simple, flexible and open platform. Business and technical teams can collaborate to rapidly build full-fledged enterprise applications visually, anywhere, anytime.

- Web-based visual approach empowers non-coders to build and maintain apps anytime, anywhere
- Reduces time to market, from months to weeks or days
- Apps built are mobile ready, cloud ready
- APIs for integration and plugin architecture for extensibility
- "App Store" for enterprise apps – Joget Marketplace


## Licensing

- Joget Community Edition (CE) is licensed under the [GNU General Public License version 3](https://opensource.org/licenses/gpl-3.0).  
- Joget Professional Edition (PE), Enterprise Edition (EE) and Large Enterprise Edition (LEE) are licensed under a [commercial EULA](https://www.joget.org/product/enterprise-eula).


## Getting Started

One of the key principles of the Joget platform is its flexibility. Many deployments options are available: 
On-Premise, On-Demand Cloud, Docker, Kubernetes, Cloud Foundry, Certified OpenShift Operator, Red Hat Marketplace, Google Workspace Marketplace, AWS Marketplace, Azure Marketplace, Google Cloud Marketplace.

- [Get Started with Joget](https://www.joget.org/get-started)


## Resources

- [Community Q&A](https://answers.joget.org) - Ask questions, get answers, and help others.
- [Knowledge Base](https://community.joget.org) - User and developer reference, samples and other documentation.
- [Video Tutorials](https://www.joget.org/tutorials) - Quick overview and build your first app.
- [Joget Academy](https://academy.joget.org) - Self-paced online learning and certification.
- [Joget Marketplace](https://marketplace.joget.org) - Download ready made apps, plugins, templates and more.
- [Language Translations](https://translate.joget.org) - Translations for more than 20 languages.
- [Events](https://www.joget.com/events) - Upcoming and past Joget events & webinars.
- [Press](https://www.joget.com/press) - Joget press releases.
- [Reviews](https://www.joget.com/reviews) - Joget reviews and customer testimonials.

Follow us for the latest news and updates

- [Twitter](https://www.twitter.com/jogetworkflow)
- [LinkedIn](https://www.linkedin.com/company/joget)
- [Facebook](https://www.facebook.com/jogetworkflow)
- [YouTube](https://www.youtube.com/jogetworkflow)


## Building from Source

To build from source, please refer to [Build Source Code](https://kb.joget.org/jw/web/userview/jdocs/docs/DX9/joget-open-source).


## Configuration Notes

### Inlining images as Base64 (`img2base64`, wflow-commons `StringUtil.imageToBase64`)

The `img2base64` escape format of hash variables (for example `#form.table.field?img2base64#`)
replaces each `<img src="...">` that points inside this webapp with a `data:` URI. The image is
fetched by the server from itself:

- The fetch always goes to the loopback address `127.0.0.1` on the connector's own local port
  (`request.getLocalPort()`), first over `http` and then over `https`. It is never sent to the host
  or port taken from the request's `Host` header. The original host is only passed on as the `Host`
  header so the same profile or tenant is resolved, together with the viewer's `JSESSIONID`.
- Only a `src` that is a clean path inside the webapp context is fetched (no `..`, `//`, `;`,
  backslashes, schemes or encoded dots, slashes, backslashes, semicolons or percent signs).
- Redirects are not followed.
- Only an HTTP `200` response with an `image/*` content type of at most 5 MB is inlined. Any other
  response leaves the image as a URL.

If the request's local port is not a plain HTTP or HTTPS connector that the server can reach on
loopback (for example an AJP connector behind Apache httpd, or a connector bound only to a
non-loopback address), set the JVM system property `wflow.img2base64.localUrl` to the base URL the
server should use to reach itself, for example:

```
-Dwflow.img2base64.localUrl=http://10.0.0.5:8080
```

The value must be `http` or `https` with a host. When a valid value is set, only that URL is tried;
an invalid value is logged and ignored, and the loopback default above is used instead. An `https`
value is verified normally, so a self-signed certificate on that URL makes the fetch fail.

The image also stays as a URL, instead of being inlined, when there is no working local URL, when
the request has no usable `Host` header, or when the `src` contains a control character.

### Datalist table and exports (wflow-core `org.joget.apps.datalist.table`)

Datalists without a template are written by `DataListTableTemplate`, Joget's own table layout. It
replaced the displaytag library in 9.2 and keeps its markup, css classes and URL parameters, so
themes, scripts and saved links work unchanged.

Issues fixed by this change on 9.2 (main issue #2551):

| Issue | Fixed by |
|---|---|
| #2551 Large exports hold a 512 MB JSP buffer per thread | streaming export through `DataListExportOutput`, no displaytag table body |
| #2092 Large CSV/Excel exports fail | streaming export, SXSSF Excel |
| #2474 Lists show no rows after one render error | no displaytag tags (pooled tag state) on 9.2 |
| #2094 Configurable export restrictions | per-list export settings (formats, Disable Export, Maximum Rows, refusal message) |
| #1449 Export permission and audit logging | Who Can Export, Record Exports in the Audit Trail |
| #2026 CSV UTF-8 BOM | `exportCsvBom` |
| #212 Sorting in list templates | template Order By / Order controls, `templateSortDisabled` |
| #2084 Export respects Show/Hide Columns | `exportVisibleColumnsOnly`, kept across a format change in the export dialog |
| #1326 Image Formatter images in the PDF | images drawn in table PDF cells |
| #1245 Different PDF footer on page 1 | `exportFirstPageFooterText` |
| #2010 Show/Hide Columns control placed against the page | `.dataList { position: relative }` |

Lists designed with the List Studio plugin export through the same code; see the export links
paragraph below for how its Export menu is handled.

- Parameters are prefixed per list (`d-<n>-`, from `DataListParamEncoder`): `s` sort column,
  `o` order (1 descending, 2 ascending), `p` page, `e` export type (1 CSV, 2 Excel, 3 XML, 5 PDF),
  plus the unprefixed export marker `6578706f7274`.
- Texts and settings (paging banner, page and export links, css classes, export file names and the
  export view classes) are read from the `displaytag*.properties` bundles in wflow-consoleweb, with
  built-in defaults in `datalist-table-defaults.properties`. An i18n message with the same key
  overrides both.
- Exports are handed to `DataListExportFilter` (mapped on `/web/*` in `web.xml`), which writes the
  export instead of the page. The log viewer starts writing once this filter has logged its start
  message.
- The table writes its export to the filter's `DataListExportOutput`. The first 1 MB stays in
  memory; a larger export is spooled to a temporary file in `java.io.tmpdir` and deleted after it is
  sent, so a large export no longer holds the whole file in memory. The filter sends it, with
  `Content-Length`, once the page is done (the list is usually rendered in an included JSP, where
  response headers cannot be set). An export that fails is answered with HTTP 500 instead of a short
  or empty file. Without the filter, the export is written straight to the response as before.
- `dataListView.jsp` and `userview/plugin/datalist.jsp` keep the datalist, its rows and its decorator
  in request attributes, not in `c:set`: Jasper pools `c:set` handlers and they keep their last value,
  which held the rows of the last export in memory after the request.
- CSV, Excel, XML and PDF export formatters (`DataList*ExportFormatter`) and the Excel number styles
  are matched to their column, also when a column before it is not exported. Before 9.2 they were
  matched by position, so they ran for the wrong column; a before/after-row formatter set on a column
  that is not exported no longer runs at all.

#### Export settings (List Builder, Properties, Export)

Each list can set how it is exported. A list without these settings exports as before. The settings
are checked on the server, so an export link typed by hand is refused too (HTTP 403, or 413 for too
many rows, with a short message). An export link (which carries the export marker `6578706f7274`) that is refused reads no rows; a request with only the export type reads the current page before it is refused.

| Property | Meaning |
|---|---|
| `exportDisabled` | No export links and no exports. |
| `exportFormats` | Formats offered (`csv;excel;xml;pdf`); empty for every format enabled in `displaytag.properties`. |
| `exportPermission` | Permission plugin a user must pass to export; others see no export links. |
| `exportFileName` | File name without extension (hash variables allowed); cleaned to one safe file name. Non-ASCII names are sent with the UTF-8 `filename*` form. |
| `exportNoHeader` | Leave out the header row. |
| `exportCsvDelimiter` | CSV delimiter: empty for `,`, `;` or `tab`. |
| `exportCsvBom` | Start the CSV with a UTF-8 byte order mark, so Excel reads accented and non-Latin text. |
| `exportVisibleColumnsOnly` | With Show/Hide Columns on, leave out the columns the user hid (#2084). On each export click every export link gets `{listId}_hiddenColumns`, so a format chosen in the export dialog keeps it too. If the user hid every column, all are exported. |
| `exportMaxRows` | The most rows one export may have; a larger list must be filtered first. |
| `exportSelectedRows` | When users tick rows, export only those rows (all rows when none is ticked). The export links pick up the ticked rows when clicked (as a form POST, with the CSRF token, when the link would be too long for the server's request line). The row limit then counts the ticked rows, and the whole list is read to find them, so the limit no longer keeps a large list from being read. |
| `exportDeniedMessage` | Message on the page of a refused export, instead of the default one. |
| `exportAuditTrail` | Record every export (user, app, list, format, rows, file name) and every refused export in the audit trail (`wf_audit_trail`, class `DataListTableTemplate`, method `export`). |
| `exportHeaderText` / `exportFooterText` | HTML (from the editor) or plain text before / after the table, hash variables allowed: they are replaced once, when the list's properties are read (the hash variable processing cleans each value of unsafe HTML), never again by the export, so a value that holds a hash variable stays text. A value with any formatting tag is read as HTML, as a browser would read it (so other `<...>` in it is dropped); a value without one is text, `<` included. Edited in List Builder, Settings, on its own page **Export Header & Footer** (two TinyMCE editors, 450 and 350 px high, with the formats, repeat and footer options and **Preview PDF**). Kept: paragraphs, headings, line breaks, bold, italic, underline, size, colour, alignment, lists, simple tables, images whose source is a `data:image/...` URI or a path on this server; everything else (scripts, events, links, other servers, `url()` in styles) is dropped (`DataListExportHtml.sanitize`). CSV and XML get the plain text (one line per paragraph); a CSV line starting with `=`, `+`, `-` or `@` gets a leading `'`. Excel: one row per line, merged across the table, aligned, in the style of the line's first text (the streaming workbook cannot hold styles per run), no images. Table PDF: styled paragraphs and images (data URIs, or a resource of the current app with no permission set; nothing is fetched); right-to-left lines (their `dir`, or their first letter) are drawn right to left. Export views get it through `DataListExportView.setHeaderFooterHtml` (a default method that passes the plain text to `setHeaderFooterText`). |
| `exportRepeatHeader` | PDF: the header at the top of every page (otherwise once, above the table). |
| `exportFooterAtEnd` | PDF: the footer once, after the table (otherwise at the bottom of every page, above the page number). |
| `exportFirstPageFooterText` | PDF, with the footer on every page (#1245): the footer of page 1; the other pages have `exportFooterText`. Same HTML rules and formats/dialog options as the footer. Table PDF: drawn by `PdfHeaderFooter` (the footer area fits the taller of the two). Template PDF: a running element placed by `@page :first`. |
| `exportPdfLayout` | On the Export page: empty (the table, the default), `template` or `report`. `template`: a PDF of a list that uses a list template follows the template (for example cards) instead of the table. The template's HTML for the exported rows (ticked rows only when the list exports those; the same columns as the table export, so hidden, excluded and user-hidden columns follow the same rules; no row actions) is sanitised like the header and footer, then made into a PDF with `FormPdfUtil` (no scripts run; the userview theme is not included). Style sheets, in order: the base PDF styles (slate text, headings, tables with a light header and row lines), the template's own PDF styles when it implements `DataListTemplatePdfCss` (`getPdfCss()`, CSS 2.1 for Flying Saucer; a failing template is logged and skipped), the template's builder styles, then `exportPdfCss`; all but the last go through `sanitizeCss` here, the last when it is read. The rows are wrapped in the list's container (`div.dataList#dataList_<id>`), so the styles set in the List Builder (scoped to it) apply. Latin text is in Helvetica (`FormPdfUtil.getFontFamily`, the same fallback fonts and locale rule as form PDFs, which keep Times). When the PDF cannot be made with the template's own styles, it is made once more without them. The built-in Card - Simple and App Icon templates lay their cards out as a grid of inline blocks whose width follows the desktop column setting (`col-lg-N`; a 1px font size on the grid and widths 0.1% short of their share keep a full row from wrapping, since the renderer refuses a zero font size), inline labels as table cells, group headings at full size, and no card split across pages. Images are read in the server and embedded: data URIs and resources of the current app with no permission set; uploaded files and anything on another server are not shown, so the PDF renderer fetches nothing. Each image at most 2 MB and 8 megapixels, and 20 MB of distinct images per export (an image repeated on every row counts once). Only PDF; CSV, Excel and XML stay tables. At most 1,000 rows, or the list's `exportMaxRows` when lower; a larger list is refused (413) before its rows are read. |
| `exportPdfReport` | With `exportPdfLayout` `report`: a Report Builder report of the app (picked from `/web/json/console/app/.../cbuilder/report/options`). The PDF is the report, made by Report Builder through the `CustomBuilder` API (`DataListExportReport`; no build-time dependency), with the export's table (same rows and columns as the table PDF, styled like it, column names in a `thead` so they repeat) added as one HTML element at the end of the report's body. The report's page size, margins, header and footer apply; the list's export header and footer are not added. The report's permission (its permission rules, then its permission) is checked for the exporting user with the list's own export checks: a user it refuses gets a 403 (audited as refused), not a blank PDF. The report's JSON goes through Report Builder's hash variable and message processing, and its PDF step (`FormPdfUtil.formatHtml`) turns numeric entities back into characters: so punctuation and symbols in the data are written as numeric entities (no `#`, `.` or `@` for the hash variable and message passes), `<`, `>`, `&` and `"` as the named entities that step leaves alone, and a word (text between spaces) that has anything beyond ASCII is written whole, punctuation included, inside Report Builder's own `<span class="LANG_<block>">`, a new span only where the script changes (its fonts follow that class; its word wrapping, which would cut entities next to such letters, skips a cell that has one; the PDF breaks no line inside a span); the table's styles use `rgb()`. The report's permission is evaluated after hash variable and message replacement, as Report Builder does. A value such as `#currentUser.username#` or `<img src=...>` prints as typed. Same 1,000-row limit as the template PDF (413 with its own message). Without Report Builder, or when the report is missing or gives no PDF, the list exports its table PDF (logged) with the table PDF's limits. |
| `exportPdfCss` | Style sheet for the template PDF and its header/footer. Control characters and escapes are dropped, then `@import`, `@font-face`, `expression()`, `behavior` and `url()` other than image data URIs are removed until nothing changes; a style sheet that still holds any of them is dropped. |
| `exportHeaderFooterFormats` | Formats that get the header and footer text (`csv;excel;xml;pdf`); empty for all. |
| `exportConfirm` | Clicking an export link opens a SweetAlert popup (the same `dialog-swal-popup` styles as Joget's other confirmations, so it follows the userview theme and its dark mode) where the user checks the format and confirms. A theme without SweetAlert falls back to the browser's confirm. It is a prompt, not a control: an export link opened directly does not show it; use `exportPermission` to restrict exports. |
| `exportConfirmMessage` | Text shown in the dialog, hash variables allowed. |
| `exportUserFileName` | With `exportConfirm`: the user may change the file name. Sent as `{prefix}efn`; cleaned, never hash-processed, always given the format's extension. |
| `exportUserOptions` | With `exportConfirm`: the user may leave out the column names (`{prefix}enh=1`) and the header and footer text (`{prefix}enhf=1`). |

`DataListExportSettings` reads these properties; `DataList.isExportRequestAllowed()` and
`DataListTableTemplate.checkExportAllowed()` enforce them. The formats enabled in
`displaytag.properties` only choose the links shown, as before; an export asked for directly is
checked against the list's settings.

Images in table PDF cells (#1326): for a PDF export the decorator records the images a column's
formatter wrote (the Image Formatter's `<img>`, or the `<div>` background image it writes when a size is
set) before the HTML is stripped, and `CustomPdfViewer` draws them after the cell's text at the
formatter's size (else fitted in 90 x 60 pt; never larger than 200 x 150 pt). They are read in the
server by `DataListExportImages`, never fetched: public resources of the current app, and files
uploaded to a form of the current app that the user may download (the field's `FileDownloadSecurity`,
checked with the request and the download link's own parameters, as the link does). Data URIs and
images on another server are left out of cells. Only PNG, JPEG, GIF and BMP files are drawn. Limits
per image: 2 MB and 8 megapixels; per export: 20 MB, 40 megapixels and 1,000 distinct images (and 20 million characters of images
written into a template PDF's HTML, where every use counts), after which the rest are not shown.
A cell image is never wider than its column. A link is read once per export whatever its `?timestamp=`. The
template PDF and the Report Builder PDF do not show Image Formatter images in rows.

The Show/Hide Columns control (#2010) is placed against the list (`.dataList` is `position: relative`
in `datalist8.css`, `datalist9.css`, `datalistBuilderView.css` and `styles/datalist/datalist.css`),
so it sits at the list's right edge also when the list is in a column of a page.

The export links are found by their export parameter (`d-<id>-e=`, and the `6578706f7274` marker),
not by their `div.exportlinks` container, so the export dialog, ticked rows, user-hidden columns and
the AJAX themes' download handling (`AjaxComponent.isDatalistExportLink`) also work when a list
template moves the links, as List Studio does into its Export menu.

The table PDF (`CustomPdfViewer`, `DataListPdfWriter`) has a light header row with bold dark column
names repeated at the top of every page (also after each 512-row part of a long table, but only on a
new page), padded cells with a thin line under each row and none between columns, every other row
lightly shaded, slate text and a grey page number. An empty list gives a page with the column names.
`DataListPdfWriter` keeps its methods for PDF formatters: cells still use `getSelector()` (a font a
formatter adds there is used) and header cells are built on `getCell(String)`;
`addHeaderCell(String)`, `toHeaderCell`, `getSelector(int, Color)` and the colour constants are new. The
settings cover the CSV, Excel, XML and PDF exports of the
list only: the JSON API and the datalist hash variables read the rows under their own permissions.
**Preview PDF** (on the Export Header & Footer page) posts the list as it is in the builder and in the settings editor, saved or not, to the builder preview (`builderPreview`, which already requires the CSRF token and a designer of the app) with `exportPreview=1`. The controller then sets the request attribute `DataListExportSettings.PREVIEW_ROWS_ATTRIBUTE`: the export reads 20 rows, the list's export rules and audit are skipped, and the PDF is sent inline. The parameter does nothing anywhere else.

The dialog's choices can only leave things out or rename the file, count only when the list has
`exportConfirm` and the matching setting, and are never kept in the list's session.
The labels are translated in the Arabic, Chinese (Simplified and Traditional), Hungarian, Korean, Malay and Thai bundles (`dbuilder_*.properties`); other languages show English.

#### Sorting in list templates (#212)

A list that uses a list template and has a sortable column shows "Order By" and "Order" choices in
its filter area (or on their own when the list has no filter). They send the same sort parameters as
the classic table's column headers (`DataList.getTemplateSortOptions()`, which follows the selection
column position the way `getQueryParam` reads it), so the binder sorts the same way and the choice
is kept with the filters; with no sort chosen it shows the list's default sort column. Unlike the
9.1 version, the sort value follows the selection column position, so lists with the checkbox on
the right or turned off sort the chosen column. Classic tables are unchanged. **Disable Sorting?**
(`templateSortDisabled`, Basic Properties, shown when a template is chosen) hides the choices; a list
saved before the option keeps them, and the list keeps its default sort. The outer `div.dataList` of a list template
also gets the template name as a css class.

A list template that places the export links itself should call `DataListTemplate.getExportLinks()`,
which returns them as the list's settings allow for the current user (or an empty string), instead of
reading them out of `renderPagination()`.

Plugins that used displaytag classes from the platform must use these replacements:
`TableTagParameters` → `DataListTableParameters`, `ParamEncoder` → `DataListParamEncoder`,
`LookupUtil.getBeanProperty` → `DataListBeanUtil.getBeanProperty`, `SortOrderEnum` →
`DataListSortOrder`, `MediaTypeEnum` → `DataListMediaType`, `SmartListHelper` → `DataListPagination`,
`DefaultHref`/`Anchor` → `DataListHref`, `TableProperties` → `DataListTableProperties`. The
`org.joget.apps.datalist.table` package is exported to plugins.

So that existing plugins neither need a source change nor a rebuild, wflow-core keeps four small,
deprecated compatibility classes under the old names, which delegate to the classes above (they are
Joget code, not the displaytag library): `org.displaytag.tags.TableTagParameters` (same constants),
`org.displaytag.util.ParamEncoder`, `org.displaytag.util.LookupUtil` (`getBeanProperty`,
`getProperty`, `getIndexedProperty`; not the JSP `getBeanValue`) and
`org.displaytag.exception.ObjectLookupException` (no longer a JSP tag exception, no `getSeverity()`). Their packages are exported to plugins, so a plugin compiled against displaytag
1.2 that uses them runs unchanged, and still compiles against 9.2. A plugin that bundles its own copy
of displaytag keeps using its copy (bundle classes come first). Other displaytag classes are gone.

Plugins that bundle their own copy of displaytag keep working, unless they use one of these changed
platform APIs, which need a rebuild against 9.2:

- `DataListCollection.getSortDirection`/`setSortDirection` take `DataListSortOrder`.
- `DataListDecorator` no longer extends displaytag's `TableDecorator`. `init(PageContext, Object,
  TableModel)`, `getPageContext()` and the `tableModel` field are gone; use
  `init(DataList, HttpServletRequest, DataListMediaType)` and the `media` field.
- `LocalLocaleResolver` no longer implements displaytag's `LocaleResolver` and
  `I18nResourceProvider`.

Selected rows shown on the current page are submitted by their checkbox only. Before 9.2 they
were sometimes also written as hidden inputs after the table, so unticking them did not deselect
them. Selected rows on other pages are still kept as hidden inputs.

On upgrade, a customised `web.xml` that still maps `org.displaytag.filter.ResponseOverrideFilter`
stops the web application from starting; map `org.joget.apps.datalist.table.DataListExportFilter`
instead. A customised `log4j2.xml` must keep `org.joget.apps.datalist.table.DataListExportFilter`
at `info` or lower, or the log viewer never starts.


### Datalist row action rules: `REGEX` / `NOT REGEX` (wflow-commons `TimeLimitedRegex`)

A row action's visibility rule with the `REGEX` or `NOT REGEX` operator runs the designer's regular expression on the
request thread, once per row. Java's regex engine has no timeout, so `DataListDecorator` (and the enterprise Information
Tile component, which has the same rules) runs it through `TimeLimitedRegex.Budget`:

- All regex rules of one list render share a 2 s budget. When it runs out, the rule is treated as not met (the action is
  hidden) for that row and every later row, and one WARN line is logged.
- Some patterns are refused before they run, and only that rule is not met. These are patterns longer than 1,000
  characters, patterns whose required counts multiply past 10,000, such as `((a{100}){100}){100}` (a single count
  above 10,000, such as `.{10001,}`, counts too), and patterns that turn on comments mode `(?x)`. Quoting `\Q..\E` and
  control escapes `\cX` are read the way Java reads them, so they cannot hide a count. Optional counts such as `.{0,20000}` are fine.
- Ordinary patterns match exactly as `String.matches` did. An invalid pattern still fails as before.

- Patterns with more than 256 ways to match nothing are refused before they run. Each group that can match nothing in
  two ways doubles the count, for example 9 or more copies of `(?:a?)?` or `(?:)?` in a row, or `(?:a?|b?)` written out
  many times. The engine tries all those ways without reading the row's value, so the time limit would never be checked.
  A count with nothing before it (`{3}`) and a quantifier stacked on another are refused too. Common validators are
  unaffected.

Limit: this stops the common runaway patterns, such as `(.*?){14}Z`, but it is not a guarantee. A linear-time engine
would close the rest; it is tracked as a follow-up.

### `#exp.…#` hash variable (`ExpressionHashVariable`)

`#exp` runs a Spring expression (SpEL) with a fixed allowlist: plain values (strings, numbers, booleans, dates and
`java.util` collections) and a short list of their methods. Types, beans, constructors, assignment and static access are
refused, and one expression is capped in time and size. Two details:

- The `matches` operator (`'a' matches 'b'`) is refused: it runs Spring's own regex with no time limit. Use
  `'a'.matches('b')`, which runs through `TimeLimitedRegex`.
- `repeat` checks its count the way Spring reads it, so a quoted count (`'x'.repeat('900000000')`) is size-checked too.

A refused expression returns no value and is logged.

### App log viewer access (`LogViewerEndpoint`)

The app log socket (`/web/applog/{appId}`) is open by URL to every designer role, so the endpoint checks the user's
directory roles when the socket opens. It allows administrators, the app's delegated designers, and a user with App
Creator who created the latest or the published version. The system log (`CONSOLE_LOG`) is for administrators only, and
a Cloud tenant reads only its own logs. Any other user's socket is closed before a line is sent.

### Admin roles in the directory (`UserDaoImpl.adminRoleFilter`)

Every save of a directory user (Setup Users, and forms using the Directory User Form Binder) checks the admin roles
it carries: ROLE_ADMIN, ROLE_SYSADMIN and ROLE_SYSTEM_MANAGER, in any letter case or with spaces.

- An administrator (a stored ROLE_ADMIN or ROLE_SYSADMIN, not an app designer's per-app elevation) and the system
  may assign any of them.
- A System Manager keeps ROLE_SYSTEM_MANAGER, and keeps ROLE_ADMIN and ROLE_SYSADMIN only on a user who already
  holds them as stored. Saving an administrator (say, a name change) keeps them an administrator, but a System
  Manager cannot grant either role, to anyone or to themselves.
- Anyone else has these roles removed silently; a user left with no role gets ROLE_USER.

An administrator account (a stored ROLE_ADMIN or ROLE_SYSADMIN) can be changed only by a system administrator: an
administrator or a System Manager. In Setup Users any other user, such as one with only the directory permission,
cannot open or submit its edit form (password, email, name, roles, status), toggle its status, delete it, or change
its groups or report-to; the edit submit shows "Only an administrator can change an administrator account."

The same rule applies to the Directory User Form Binder (a form that saves or deletes a directory user) and to the
group page: only a system administrator can change an administrator account or assign an administrator role through
a form, and only a system administrator can add an administrator to a group or remove one from it on the group page.
Deleting a whole group still removes its members, administrators included. A System Manager still cannot grant
ROLE_ADMIN or ROLE_SYSADMIN to anyone (see the list above).

A System Manager remains administrator-equivalent through the settings they can reach
(plugin upload, master login, directory manager, identity providers, MFA administration), so the role should be given
only to people trusted as administrators.

## Contributing

Joget is an open source project and if you would like to contribute, please refer to [How to Contribute](https://kb.joget.org/jw/web/userview/jdocs/docs/DX9/how-to-contribute).
