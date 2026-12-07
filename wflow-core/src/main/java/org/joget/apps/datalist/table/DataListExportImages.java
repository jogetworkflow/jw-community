package org.joget.apps.datalist.table;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.joget.apps.app.dao.AppResourceDao;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.AppResource;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.service.AppResourceUtil;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.model.FileDownloadSecurity;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.form.service.FileUtil;
import org.joget.apps.form.service.FormService;
import org.joget.apps.form.service.FormUtil;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.LogUtil;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.util.WorkflowUtil;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * Images of an export (header, footer, template PDF, table PDF cells), read in the server, never
 * over the network: a {@code data:image/...} URI, a resource of the current app that has no
 * permission set, or a file uploaded to a form of the current app that the user may download (the
 * field's own download permission, as the download link checks it). Anything else (another server,
 * another app) is not shown.
 */
public final class DataListExportImages {

    /** The largest image read (bytes). */
    public static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    /** The most pixels of an image, checked from its header before it is decoded. */
    public static final long MAX_IMAGE_PIXELS = 8_000_000L;
    /** The most image bytes one export may embed. */
    public static final long MAX_TOTAL_BYTES = 20L * 1024 * 1024;
    /** The most pixels of all the images one export decodes. */
    public static final long MAX_TOTAL_PIXELS = 40_000_000L;
    /** The most distinct image sources one export reads. */
    public static final int MAX_READS = 1000;
    /** The most characters of data URIs inlined into one export's HTML (an image used on every row counts every time). */
    public static final long MAX_INLINED_CHARS = 20L * 1024 * 1024;
    /** The largest size a cell image may ask for (pixels). */
    static final float MAX_CELL_IMAGE_PX = 10000f;

    private static final Pattern APP_RESOURCE = Pattern.compile("^(?:/[^/?#]+)?/web/app/([^/?#]+)/([^/?#]+)/resources/([^/?#]+)$");
    /** The download link of a form's uploaded file, as the Image Formatter writes it. */
    private static final Pattern FORM_UPLOAD = Pattern.compile("^(?:/[^/?#]+)?/web/client/app/([^/?#]+)/([^/?#]+)/form/download/([^/?#]+)/([^/?#]+)/([^/?#]+)$");
    /** The cache-busting suffix the Image Formatter adds to a link. */
    private static final Pattern TIMESTAMP = Pattern.compile("\\.?\\?timestamp=\\d+$");

    private long totalBytes = 0;
    private long totalPixels = 0;
    private long inlinedChars = 0;
    /** {@link #MAX_INLINED_CHARS}, lowered by tests. */
    long inlineLimit = MAX_INLINED_CHARS;
    /** Set when a limit of the export is reached: nothing more is read. */
    private boolean exhausted = false;
    /** How many sources were actually read (not from the cache), for tests. */
    int reads = 0;
    /** Each source read once per export; an image used on many rows counts once. */
    private final Map<String, byte[]> cache = new HashMap<String, byte[]>();
    /** The data URI of each image inlined, so an image used on many rows is encoded once. */
    private final Map<String, String> dataUris = new HashMap<String, String>();
    /** The forms of the uploads read, built once per export. */
    private final Map<String, Form> forms = new HashMap<String, Form>();

    /**
     * @param src an image source from sanitised HTML
     * @return the image bytes, or null when the image is not allowed, too large, or the export's
     * image budget (counted once per distinct image) is spent
     */
    public byte[] read(String src) {
        if (src == null) {
            return null;
        }
        String key = key(src);
        if (cache.containsKey(key)) {
            return cache.get(key);
        }
        if (exhausted || reads >= MAX_READS) {
            exhaust("Export images over " + MAX_READS + " sources");
            return null;
        }
        reads++;
        byte[] bytes = load(src);
        long pixels = bytes != null ? pixels(bytes) : 0;
        if (bytes != null && (totalBytes + bytes.length > MAX_TOTAL_BYTES || totalPixels + pixels > MAX_TOTAL_PIXELS)) {
            exhaust("Export images over " + MAX_TOTAL_BYTES + " bytes or " + MAX_TOTAL_PIXELS + " pixels");
            bytes = null;
        }
        if (bytes != null) {
            totalBytes += bytes.length;
            totalPixels += pixels;
        }
        cache.put(key, bytes);
        return bytes;
    }

    /**
     * An image of a table cell: only a file of the server (a resource or an upload of the current
     * app), never a data URI, which the cell's value could hold at any size on every row.
     * @param src the source the formatter wrote
     * @return the image bytes, or null (see {@link #read(String)})
     */
    public byte[] readCellImage(String src) {
        return src == null || !isServerPath(key(src)) ? null : read(src);
    }

    /** The first limit reached stops the reading for the rest of the export, logged once. */
    private void exhaust(String reason) {
        if (!exhausted) {
            LogUtil.warn(DataListExportImages.class.getName(), reason + ": the rest are not shown");
            exhausted = true;
        }
    }

    /** @return the source an image is cached under: a link without the timestamp the formatter adds */
    public static String key(String src) {
        return src.startsWith("data:") ? src : TIMESTAMP.matcher(src).replaceFirst("");
    }

    private static boolean isServerPath(String path) {
        return FORM_UPLOAD.matcher(path).matches() || APP_RESOURCE.matcher(path).matches();
    }

    /**
     * Replaces the source of every image in sanitised HTML with a data URI of the image read in
     * the server, and removes the images that cannot be read that way. Nothing is left for a PDF
     * renderer to fetch.
     * @param safeHtml HTML from {@link DataListExportHtml#sanitize(String)}
     * @return the HTML with data URI images only
     */
    public String inline(String safeHtml) {
        if (safeHtml == null || safeHtml.indexOf("<img") < 0) {
            return safeHtml;
        }
        Document doc = Jsoup.parseBodyFragment(safeHtml);
        doc.outputSettings().prettyPrint(false);
        for (Element img : doc.body().getElementsByTag("img")) {
            String src = img.attr("src");
            byte[] bytes = read(src);
            String uri = bytes == null ? null : src.startsWith("data:") ? src
                    : dataUris.computeIfAbsent(key(src), k -> "data:" + mimeType(bytes) + ";base64," + Base64.getEncoder().encodeToString(bytes));
            if (uri != null && inlinedChars + uri.length() > inlineLimit) {
                exhaust("Export images over " + inlineLimit + " characters inlined");
                uri = null;
            }
            if (uri == null) {
                img.remove();
            } else {
                inlinedChars += uri.length();
                img.attr("src", uri);
            }
        }
        return doc.body().html();
    }

    /**
     * @param src an image source
     * @return the bytes of an allowed image (data URI, or a current-app resource with no
     * permission), within the size and pixel limits; null otherwise
     */
    public static byte[] readImage(String src) {
        return new DataListExportImages().load(src);
    }

    private byte[] load(String src) {
        if (src == null) {
            return null;
        }
        try {
            byte[] bytes = null;
            if (src.startsWith("data:")) {
                int comma = src.indexOf(',');
                if (comma > 0 && DataListExportHtml.isSafeImageSource(src) && src.length() < MAX_IMAGE_BYTES * 2) {
                    bytes = Base64.getMimeDecoder().decode(src.substring(comma + 1));
                }
            } else {
                String path = key(src);
                Matcher m = APP_RESOURCE.matcher(path);
                Matcher upload = FORM_UPLOAD.matcher(path);
                AppDefinition appDef = AppUtil.getCurrentAppDefinition();
                if (upload.matches() && appDef != null && upload.group(1).equals(appDef.getAppId())
                        && upload.group(2).equals(appDef.getVersion().toString())) {
                    bytes = readFormUpload(appDef, URLDecoder.decode(upload.group(3), StandardCharsets.UTF_8),
                            URLDecoder.decode(upload.group(4), StandardCharsets.UTF_8), URLDecoder.decode(upload.group(5), StandardCharsets.UTF_8));
                } else if (m.matches() && appDef != null && m.group(1).equals(appDef.getAppId())) {
                    String name = URLDecoder.decode(m.group(3), StandardCharsets.UTF_8);
                    AppResourceDao dao = (AppResourceDao) AppUtil.getApplicationContext().getBean("appResourceDao");
                    AppResource resource = dao.loadById(name, appDef);
                    if (resource != null && !hasPermission(resource)) {
                        File file = AppResourceUtil.getFile(appDef.getAppId(), appDef.getVersion().toString(), name);
                        if (file != null && file.isFile() && file.length() <= MAX_IMAGE_BYTES) {
                            bytes = Files.readAllBytes(file.toPath());
                        }
                    }
                }
            }
            if (bytes == null || bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES || !isImage(bytes) || !reasonableSize(bytes)) {
                return null;
            }
            return bytes;
        } catch (Exception e) {
            LogUtil.warn(DataListExportImages.class.getName(), "Export image not shown: " + e.getMessage());
            return null;
        }
    }

    /**
     * A file uploaded to a form of the app, read when the user may download it: the field holding
     * the file is found in the record, and its download permission (FileDownloadSecurity) is
     * checked with the current request, as the download link does.
     * @return the file's bytes, or null when not allowed or not found
     */
    byte[] readFormUpload(AppDefinition appDef, String formDefId, String recordId, String fileName) throws Exception {
        Form form;
        if (forms.containsKey(formDefId)) {
            form = forms.get(formDefId);
        } else {
            FormDefinitionDao formDefinitionDao = (FormDefinitionDao) AppUtil.getApplicationContext().getBean("formDefinitionDao");
            FormDefinition formDef = formDefinitionDao.loadById(formDefId, appDef);
            FormService formService = (FormService) AppUtil.getApplicationContext().getBean("formService");
            form = formDef != null ? (Form) formService.createElementFromJson(formDef.getJson()) : null;
            forms.put(formDefId, form);
        }
        if (form == null || form.getLoadBinder() == null) {
            return null;
        }
        FormData formData = new FormData();
        FormRowSet rows = form.getLoadBinder().load(form, recordId, formData);
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        String stored = fileName.endsWith(FileManager.THUMBNAIL_EXT) ? fileName.substring(0, fileName.length() - FileManager.THUMBNAIL_EXT.length()) : fileName;
        FormRow row = rows.get(0);
        boolean allowed = false;
        for (Object key : row.keySet()) {
            String value = row.getProperty(key.toString());
            if (value != null && (value.equals(stored) || Arrays.asList(value.split(";")).contains(stored)
                    || value.contains(formDefId + "/" + recordId + "/" + stored) || value.contains(FileUtil.PATH_VARIABLE + stored))) {
                String fieldId = key.toString().startsWith("t__") ? key.toString().substring(3) : key.toString();
                org.joget.apps.form.model.Element field = FormUtil.findElement(fieldId, form, formData);
                if (field instanceof FileDownloadSecurity) {
                    // the parameters the download link would have: the request's, and the link's own
                    HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                    Map<String, String[]> params = new HashMap<String, String[]>();
                    if (request != null) {
                        params.putAll(request.getParameterMap());
                    }
                    params.put("appId", new String[]{appDef.getAppId()});
                    params.put("version", new String[]{appDef.getVersion().toString()});
                    params.put("formDefId", new String[]{formDefId});
                    params.put("primaryKeyValue", new String[]{recordId});
                    params.put("fileName", new String[]{fileName});
                    allowed = ((FileDownloadSecurity) field).isDownloadAllowed(params);
                    break;
                }
            }
        }
        if (!allowed) {
            return null;
        }
        File file = FileUtil.getFile(fileName, form.getPropertyString(FormUtil.PROPERTY_TABLE_NAME), recordId);
        return file != null && file.isFile() && file.length() <= MAX_IMAGE_BYTES ? Files.readAllBytes(file.toPath()) : null;
    }

    /** An image of a table cell: its source and the size the formatter gave it (0 when none). */
    public static final class CellImage {
        public final String src;
        public final float width;
        public final float height;

        CellImage(String src, float width, float height) {
            this.src = src;
            this.width = width;
            this.height = height;
        }
    }

    private static final Pattern BACKGROUND_URL = Pattern.compile("background-image\\s*:\\s*url\\(\\s*['\"]?([^'\")]+)['\"]?\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PX_SIZE = Pattern.compile("(?:^|;)\\s*(width|height)\\s*:\\s*(\\d+(?:\\.\\d+)?)px", Pattern.CASE_INSENSITIVE);

    /**
     * @param html a cell's formatted value (e.g. the Image Formatter's {@code <img>}, or the
     * {@code <div>} with a background image it writes when a size is set)
     * @return the images in it, in order, with their sizes in pixels when given
     */
    public static List<CellImage> cellImages(String html) {
        List<CellImage> images = new ArrayList<CellImage>();
        if (html == null || (html.indexOf("<img") < 0 && html.indexOf("background-image") < 0)) {
            return images;
        }
        for (Element element : Jsoup.parseBodyFragment(html).body().getAllElements()) {
            String src = null;
            if ("img".equals(element.tagName())) {
                src = element.attr("src");
            } else {
                Matcher m = BACKGROUND_URL.matcher(element.attr("style"));
                if (m.find()) {
                    src = m.group(1);
                }
            }
            if (src == null || src.isEmpty()) {
                continue;
            }
            float width = 0;
            float height = 0;
            Matcher size = PX_SIZE.matcher(element.attr("style"));
            while (size.find()) {
                // a size from row data can be any number: kept finite and bounded
                float px = Math.min(Float.parseFloat(size.group(2)), MAX_CELL_IMAGE_PX);
                if (!Float.isFinite(px)) {
                    px = 0;
                }
                if ("width".equalsIgnoreCase(size.group(1))) {
                    width = px;
                } else {
                    height = px;
                }
            }
            images.add(new CellImage(src, width, height));
        }
        return images;
    }

    /**
     * @return true when the image's width x height, read from its header without decoding it, is
     * at most {@link #MAX_IMAGE_PIXELS} (a small file can hold a huge image)
     */
    public static boolean reasonableSize(byte[] bytes) {
        long pixels = pixels(bytes);
        return pixels >= 0 && pixels <= MAX_IMAGE_PIXELS;
    }

    /** @return width x height read from the image's header, or -1 when it cannot be read */
    static long pixels(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return -1;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                return (long) reader.getWidth(0) * reader.getHeight(0);
            } finally {
                reader.dispose();
            }
        } catch (Exception e) {
            return -1;
        }
    }

    /** @return true for a PNG, JPEG, GIF or BMP file, by its first bytes */
    static boolean isImage(byte[] bytes) {
        if (bytes.length < 8) {
            return false;
        }
        int b0 = bytes[0] & 0xff;
        return (b0 == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G')
                || (b0 == 0xff && (bytes[1] & 0xff) == 0xd8)
                || (bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8')
                || (bytes[0] == 'B' && bytes[1] == 'M');
    }

    private static String mimeType(byte[] bytes) {
        if (bytes.length > 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8) {
            return "image/jpeg";
        } else if (bytes.length > 3 && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F') {
            return "image/gif";
        } else if (bytes.length > 2 && bytes[0] == 'B' && bytes[1] == 'M') {
            return "image/bmp";
        }
        return "image/png";
    }

    /**
     * @return false only when the resource is public the way the app resource download treats it:
     * a permission entry with an empty class name (anything else is checked there, or refused)
     */
    private static boolean hasPermission(AppResource resource) {
        Map<String, Object> value = PropertyUtil.getPropertiesValueFromJson(resource.getPermissionProperties());
        Object permission = value != null ? value.get("permission") : null;
        if (permission instanceof Map && ((Map) permission).containsKey("className")) {
            Object className = ((Map) permission).get("className");
            return className != null && !className.toString().isEmpty();
        }
        return true;
    }
}
