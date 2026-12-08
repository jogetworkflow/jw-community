package org.joget.apps.app.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Date;
import java.util.Iterator;
import java.util.regex.Pattern;
import org.joget.apps.app.dao.BuilderDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.commons.util.LogUtil;

public class TaggingUtil {
    protected final static String ID = "INTERNAL_TAGGING";
    protected final static String DEFAULT = "{\"labels\":{\"t01\":{\"color\":\"red\"},\"t02\":{\"color\":\"pink\"},\"t03\":{\"color\":\"orange\"},\"t04\":{\"color\":\"yellow\"},\"t05\":{\"color\":\"green\"},\"t06\":{\"color\":\"lime\"},\"t07\":{\"color\":\"blue\"},\"t08\":{\"color\":\"sky\"},\"t09\":{\"color\":\"purple\"},\"t10\":{\"color\":\"black\"}}, \"datas\":{\"form\":{},\"list\":{},\"userview\":{}}}";

    protected static final int MAX_PATCH_LENGTH = 2 * 1024 * 1024;
    protected static final int MAX_PATCH_OPERATIONS = 50000;
    protected static final int MAX_DEFINITION_LENGTH = 5 * 1024 * 1024;
    protected static final int MAX_TAGS_PER_ITEM = 1000;

    private static final int MAX_SEGMENT_LENGTH = 255;
    private static final int MAX_ENTRY_LENGTH = 255;
    private static final Pattern INDEX = Pattern.compile("0|[1-9][0-9]{0,8}");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ObjectReader PATCH_READER = MAPPER.reader()
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /**
     * Thrown when a tagging patch is outside the shapes the App Builder sends, or exceeds a size limit.
     * The message never contains patch content.
     */
    public static class PatchRejectedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public PatchRejectedException(String message) {
            super(message);
        }
    }

    /**
     * Thrown when a valid patch cannot be applied to the stored definition (missing target, index out of range).
     */
    static class PatchFailedException extends Exception {
        private static final long serialVersionUID = 1L;

        PatchFailedException(String message) {
            super(message);
        }
    }
    
    public static String getDefinition(AppDefinition appDef) {
        BuilderDefinition def = getDao().loadById(ID, appDef);
        if (def != null) {
            return def.getJson();
        }
        return DEFAULT;
    }
    
    public static String updateDefinitionWithPatch(AppDefinition appDef, String patch) {
        return updateDefinitionWithPatch(appDef, patch, getDao());
    }

    static String updateDefinitionWithPatch(AppDefinition appDef, String patch, BuilderDefinitionDao dao) {
        ArrayNode operations;
        try {
            operations = validatePatch(patch);
        } catch (PatchRejectedException e) {
            logRejected(appDef, e);
            throw e;
        }

        boolean isAdd = false;
        BuilderDefinition def = dao.loadById(ID, appDef);
        if (def == null) {
            def = new BuilderDefinition();
            def.setAppDefinition(appDef);
            def.setType("internal");
            def.setName("Tagging");
            def.setId(ID);
            def.setDateCreated(new Date());
            isAdd = true;
        }
        
        if (def.getJson() == null || def.getJson().isEmpty()) {
            def.setJson(DEFAULT);
        }
        
        try {
            def.setJson(applyPatch(def.getJson(), operations));
        } catch (PatchRejectedException e) {
            logRejected(appDef, e);
            throw e;
        } catch (Exception e) {
            // the App Builder re-syncs from the returned copy, e.g. after a concurrent edit made an index stale
            LogUtil.error(TaggingUtil.class.getName(), e, "");
        }
        
        def.setDateModified(new Date());
        if (isAdd) {
            dao.add(def);
        } else {
            dao.update(def);
        }
        
        return def.getJson();
    }

    private static void logRejected(AppDefinition appDef, PatchRejectedException e) {
        String app = (appDef != null) ? "app " + appDef.getAppId() + " version " + appDef.getVersion() : "unknown app";
        LogUtil.warn(TaggingUtil.class.getName(), "Rejected tagging patch for " + app + ": " + e.getMessage());
    }

    /**
     * Validates and applies a tagging patch to the stored definition, without any DB access.
     * @return the patched definition, pretty printed
     */
    static String patchDefinition(String storedJson, String patch) throws PatchRejectedException, PatchFailedException, IOException {
        return applyPatch(storedJson, validatePatch(patch));
    }

    private static String applyPatch(String storedJson, ArrayNode operations) throws PatchFailedException, IOException {
        JsonNode stored = MAPPER.readTree(storedJson);
        JsonNode working = (stored != null) ? stored.deepCopy() : null;
        for (int i = 0; i < operations.size(); i++) {
            applyOperation(working, operations.get(i), i);
        }
        String result = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(working);
        if (result.length() > MAX_DEFINITION_LENGTH && result.length() > storedJson.length()) {
            throw new PatchRejectedException("Tagging definition would exceed " + MAX_DEFINITION_LENGTH + " characters");
        }
        return result;
    }

    /**
     * Applies one add, remove or replace operation in place, with the semantics of RFC 6902 as implemented by json-patch.
     * An add that grows an array past MAX_TAGS_PER_ITEM is rejected, while removes and replaces can still shrink one.
     */
    private static void applyOperation(JsonNode root, JsonNode operation, int index) throws PatchFailedException {
        String op = operation.get("op").textValue();
        String[] tokens = operation.get("path").textValue().substring(1).split("/");
        String last = tokens[tokens.length - 1];

        JsonNode parent = root;
        for (int i = 0; i < tokens.length - 1 && parent != null; i++) {
            parent = child(parent, tokens[i]);
        }

        if ("add".equals(op)) {
            if (parent == null) {
                throw new PatchFailedException("Operation " + index + ": no such parent");
            }
            JsonNode value = operation.get("value").deepCopy();
            if (parent.isObject()) {
                ((ObjectNode) parent).set(last, value);
            } else if (parent.isArray()) {
                ArrayNode array = (ArrayNode) parent;
                if ("-".equals(last)) {
                    array.add(value);
                } else {
                    int position;
                    try {
                        position = Integer.parseInt(last);
                    } catch (NumberFormatException e) {
                        throw new PatchFailedException("Operation " + index + ": not an index");
                    }
                    if (position < 0 || position > array.size()) {
                        throw new PatchFailedException("Operation " + index + ": no such index");
                    }
                    array.insert(position, value);
                }
                if (array.size() > MAX_TAGS_PER_ITEM) {
                    throw new PatchRejectedException("Operation " + index + " exceeds " + MAX_TAGS_PER_ITEM + " tags for one item");
                }
            } else {
                throw new PatchFailedException("Operation " + index + ": parent is not a container");
            }
        } else {
            if (parent == null || child(parent, last) == null) {
                throw new PatchFailedException("Operation " + index + ": no such path");
            }
            if ("remove".equals(op)) {
                if (parent.isObject()) {
                    ((ObjectNode) parent).remove(last);
                } else {
                    ((ArrayNode) parent).remove(lookupIndex(last));
                }
            } else {
                JsonNode value = operation.get("value").deepCopy();
                if (parent.isObject()) {
                    ((ObjectNode) parent).set(last, value);
                } else {
                    ((ArrayNode) parent).set(lookupIndex(last), value);
                }
            }
        }
    }

    private static JsonNode child(JsonNode node, String token) {
        if (node.isObject()) {
            return node.get(token);
        } else if (node.isArray()) {
            return node.get(lookupIndex(token));
        }
        return null;
    }

    /**
     * Resolves an array index the way json-patch's JSON pointer does: no leading zero, otherwise any int.
     * @return the index, or -1
     */
    private static int lookupIndex(String token) {
        if (token.charAt(0) == '0') {
            return (token.length() == 1) ? 0 : -1;
        }
        try {
            return Integer.parseInt(token);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Accepts only the operations the App Builder tag UI sends, with values in the stored definition's shape.
     * @return the parsed operations
     */
    static ArrayNode validatePatch(String patch) throws PatchRejectedException {
        if (patch == null || patch.isEmpty()) {
            throw new PatchRejectedException("Empty patch");
        }
        if (patch.length() > MAX_PATCH_LENGTH) {
            throw new PatchRejectedException("Patch exceeds " + MAX_PATCH_LENGTH + " characters");
        }

        JsonNode root;
        try {
            root = PATCH_READER.readTree(patch);
        } catch (IOException e) {
            throw new PatchRejectedException("Patch is not valid JSON");
        }
        if (root == null || !root.isArray()) {
            throw new PatchRejectedException("Patch is not a JSON array");
        }
        if (root.size() > MAX_PATCH_OPERATIONS) {
            throw new PatchRejectedException("Patch exceeds " + MAX_PATCH_OPERATIONS + " operations");
        }

        for (int i = 0; i < root.size(); i++) {
            validateOperation(root.get(i), i);
        }
        return (ArrayNode) root;
    }

    private static void validateOperation(JsonNode operation, int index) throws PatchRejectedException {
        if (!operation.isObject()) {
            throw rejected(index, "is not an object");
        }
        for (Iterator<String> names = operation.fieldNames(); names.hasNext();) {
            String name = names.next();
            if (!"op".equals(name) && !"path".equals(name) && !"value".equals(name)) {
                throw rejected(index, "has an unsupported member");
            }
        }

        JsonNode opNode = operation.get("op");
        JsonNode pathNode = operation.get("path");
        if (opNode == null || !opNode.isTextual()) {
            throw rejected(index, "has no op");
        }
        if (pathNode == null || !pathNode.isTextual()) {
            throw rejected(index, "has no path");
        }
        String op = opNode.textValue();
        boolean isRemove = "remove".equals(op);
        if (!isRemove && !"add".equals(op) && !"replace".equals(op)) {
            throw rejected(index, "has an unsupported op");
        }

        JsonNode value = operation.get("value");
        if (isRemove && value != null) {
            throw rejected(index, "is a remove with a value");
        }
        if (!isRemove && value == null) {
            throw rejected(index, "has no value");
        }

        String path = pathNode.textValue();
        if (!path.startsWith("/")) {
            throw rejected(index, "has an unsupported path");
        }
        String[] tokens = path.substring(1).split("/", -1);
        for (String token : tokens) {
            if (!isSegment(token)) {
                throw rejected(index, "has an unsupported path");
            }
        }

        if ("labels".equals(tokens[0]) && tokens.length == 2) {
            if (!isRemove && !isStringObject(value)) {
                throw rejected(index, "has an unsupported label value");
            }
        } else if ("datas".equals(tokens[0]) && tokens.length == 2) {
            if (isRemove) {
                throw rejected(index, "removes a whole type");
            }
            if (!isTagArrayObject(value)) {
                throw rejected(index, "has an unsupported type value");
            }
        } else if ("datas".equals(tokens[0]) && tokens.length == 3) {
            if (!isRemove && !isTagArray(value)) {
                throw rejected(index, "has an unsupported item value");
            }
        } else if ("datas".equals(tokens[0]) && tokens.length == 4) {
            String position = tokens[3];
            boolean isAppend = "-".equals(position);
            if (!(isAppend && "add".equals(op)) && !INDEX.matcher(position).matches()) {
                throw rejected(index, "has an unsupported index");
            }
            if (!isRemove && !isTagId(value)) {
                throw rejected(index, "has an unsupported tag value");
            }
        } else {
            throw rejected(index, "has an unsupported path");
        }
    }

    private static PatchRejectedException rejected(int index, String reason) {
        return new PatchRejectedException("Operation " + index + " " + reason);
    }

    private static boolean isStringObject(JsonNode node) {
        if (!node.isObject()) {
            return false;
        }
        for (JsonNode member : node) {
            if (!member.isTextual()) {
                return false;
            }
        }
        return true;
    }

    /**
     * A path segment, or an item id used as a member name in a value.
     */
    private static boolean isSegment(String token) {
        return !token.isEmpty() && token.length() <= MAX_SEGMENT_LENGTH && token.indexOf('/') < 0 && token.indexOf('~') < 0;
    }

    private static boolean isTagId(JsonNode node) {
        return node.isTextual() && !node.textValue().isEmpty() && node.textValue().length() <= MAX_ENTRY_LENGTH;
    }

    private static boolean isTagArray(JsonNode node) {
        if (!node.isArray() || node.size() > MAX_TAGS_PER_ITEM) {
            return false;
        }
        for (JsonNode element : node) {
            if (!isTagId(element)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTagArrayObject(JsonNode node) {
        if (!node.isObject()) {
            return false;
        }
        for (Iterator<String> names = node.fieldNames(); names.hasNext();) {
            String name = names.next();
            if (!isSegment(name) || !isTagArray(node.get(name))) {
                return false;
            }
        }
        return true;
    }
    
    protected static BuilderDefinitionDao getDao() {
        return (BuilderDefinitionDao) AppUtil.getApplicationContext().getBean("builderDefinitionDao");
    }
}
