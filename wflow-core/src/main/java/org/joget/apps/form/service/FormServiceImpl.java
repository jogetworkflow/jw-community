package org.joget.apps.form.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang.StringEscapeUtils;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.model.AbstractSubForm;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.FormBinder;
import org.joget.apps.form.model.FormLoadBinder;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.form.model.FormStoreBinder;
import org.joget.commons.util.FileLimitException;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.FileStore;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.StringUtil;
import org.joget.commons.util.UuidGenerator;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.service.WorkflowManager;
import org.json.JSONObject;
import org.joget.workflow.util.WorkflowUtil;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service("formService")
@Lazy
public class FormServiceImpl implements FormService {


    /**
     * Use case to generate HTML from a JSON element definition.
     * @param json
     * @return
     */
    @Override
    public String previewElement(String json) {
        return previewElement(json, true);
    }

    /**
     * Use case to generate HTML from a JSON element definition.
     * @param json
     * @param includeMetaData true to include metadata required for use in the form builder.
     * @return
     */
    @Override
    public String previewElement(String json, boolean includeMetaData) {
        Element element = createElementFromJson(StringUtil.decryptContent(json), true);
        FormData formData = new FormData();
        formData.addFormResult(PREVIEW_MODE, "true");
        formData.addFormResult(INCLUDE_META_DATA, Boolean.toString(includeMetaData));
        
        formData = retrieveFormDataFromRequest(formData, WorkflowUtil.getHttpServletRequest());
        
        String html = "";
        try {
            formData = executeFormOptionsBinders(element, formData);
        } catch (Exception ex) {
            LogUtil.error(FormService.class.getName(), ex, "Error executing form option binders");
        }
        try {
            html = generateElementDesignerHtml(element, formData, includeMetaData);
        } catch (Exception ex) {
            LogUtil.error(FormService.class.getName(), ex, "Error generating element html");
        }
        return html;
    }
    
    /**
     * Merge the request parameters from previous form data to new form data.
     * Used for nested grid data
     * 
     * @param newFormData
     * @param mergeFormData 
     */
    @Override
    public void mergeProcessedRequestParams(FormData newFormData, FormData mergeFormData) {
        Map<String, String[]> requestParams = newFormData.getRequestParams();
        Map<String, String[]> mergeRequestParams = mergeFormData.getRequestParams();
        for (Entry<String, String[]> entry : mergeRequestParams.entrySet()) {
            if (requestParams.containsKey(entry.getKey())) {
                //if key exist but current value is empty
                String[] values = entry.getValue();
                if (values.length > 1 || (values.length == 1 && !values[0].isEmpty())) {
                    String[] currentValues = requestParams.get(entry.getKey());
                    if (currentValues.length == 0 || (currentValues.length == 1 && currentValues[0].isEmpty())) {
                        requestParams.put(entry.getKey(), mergeRequestParams.get(entry.getKey()));
                    }
                }
            } else {
                requestParams.put(entry.getKey(), mergeRequestParams.get(entry.getKey()));
            }
        }
    }
    
    @Override
    public Element createElementFromJson(String elementJson) {
        return createElementFromJson(elementJson, true);
    }

    /**
     * Creates an element object from a JSON definition
     * @param formJson
     * @param processHashVariable
     * @return
     */
    @Override
    public Element createElementFromJson(String elementJson, boolean processHashVariable) {
        if (!processHashVariable) {
            PropertyUtil.setDisableHashVariable(true);
        }
        try {
            String processedJson = elementJson;
            processedJson = processedJson.replaceAll("\\\"\\{\\}\\\"", "{}");

            // instantiate element
            Element element = FormUtil.parseElementFromJson(processedJson);
            return element;
        } catch (Exception ex) {
            LogUtil.error(FormService.class.getName(), ex, null);
            throw new RuntimeException(ex);
        } finally {
            PropertyUtil.setDisableHashVariable(false);
        }
    }

    /**
     * Generates HTML for the form element
     * @param element
     * @param formData
     * @return
     */
    @Override
    public String generateElementHtml(Element element, FormData formData) {
        String html = element.render(formData, false);
        return html;
    }

    /**
     * Generates error HTML for the form element
     * @param element
     * @param formData
     * @return
     */
    @Override
    public String generateElementErrorHtml(Element element, FormData formData) {
        Map dataModel = FormUtil.generateDefaultTemplateDataModel(element, formData);
        String html = element.renderErrorTemplate(formData, dataModel);
        return html;
    }

    /**
     * Generates HTML for the form element to be used in the Form Builder
     * @param element
     * @param formData
     * @return
     */
    @Override
    public String generateElementDesignerHtml(Element element, FormData formData, boolean includeMetaData) {
        String html = element.render(formData, includeMetaData);
        return html;
    }

    /**
     * Generates the JSON definition for the specified form element
     * @param element
     * @return
     */
    @Override
    public String generateElementJson(Element element) {
        String json = null;
        try {
            json = FormUtil.generateElementJson(element);
        } catch (Exception ex) {
            LogUtil.error(FormService.class.getName(), ex, "Error generating JSON for element");
        }
        return json;
    }

    /**
     * Use case to load and view a form, with data loaded
     * @param form
     * @param primaryKeyValue
     * @return
     */
    @Override
    public String viewForm(Form form, String primaryKeyValue) {
        FormData formData = new FormData();
        formData.setPrimaryKeyValue(primaryKeyValue);
        String html = generateElementHtml(form, formData);
        return html;
    }

    /**
     * Use case to view a form from its JSON definition, with data loaded
     * @param formJson
     * @param primaryKeyValue
     * @return
     */
    @Override
    public String viewFormFromJson(String formJson, String primaryKeyValue) {
        FormData formData = new FormData();
        formData.setPrimaryKeyValue(primaryKeyValue);
        Form form = loadFormFromJson(formJson, formData);
        String html = generateElementHtml(form, formData);
        return html;
    }

    /**
     * Load a form from its JSON definition, with data loaded.
     * @param formJson
     * @param formData
     * @return
     */
    @Override
    public Form loadFormFromJson(String formJson, FormData formData) {
        Form form = (Form) createElementFromJson(formJson);
        form = loadFormData(form, formData);
        return form;
    }

    /**
     * Main method to load a form with data loaded.
     * @param form
     * @param formData
     * @return
     */
    @Override
    public Form loadFormData(Form form, FormData formData) {
        // set foreign key values
        Set<String> readOnlyForeignKeySet = new HashSet<String>();
        if (formData != null) {
            Map requestParams = new HashMap(formData.getRequestParams());
            for (Iterator i = requestParams.keySet().iterator(); i.hasNext();) {
                String paramName = (String) i.next();
                if (paramName.startsWith(PREFIX_FOREIGN_KEY) || paramName.startsWith(PREFIX_FOREIGN_KEY_EDITABLE)) {
                    String foreignKey = paramName.startsWith(PREFIX_FOREIGN_KEY) ? paramName.substring(PREFIX_FOREIGN_KEY.length()) : paramName.substring(PREFIX_FOREIGN_KEY_EDITABLE.length());
                    boolean editable = paramName.startsWith(PREFIX_FOREIGN_KEY_EDITABLE);
                    String[] values = (String[]) requestParams.get(paramName);

                    if (values != null) {
                        formData.addRequestParameterValues(foreignKey, values);
                        if (!editable) {
                            readOnlyForeignKeySet.add(foreignKey);
                            form.setFormMeta(paramName, values);
                        }
                    }
                }
            }
        }
        
        //find form permisson set
        form.isAuthorize(formData);

        formData = executeFormOptionsBinders(form, formData);
        formData = executeFormLoadBinders(form, formData);

        // make foreign keys read-only
        for (String foreignKey : readOnlyForeignKeySet) {
            Element el = FormUtil.findElement(foreignKey, form, formData);
            if (el != null) {
                FormUtil.setReadOnlyProperty(el);
            }
        }
        return form;
    }

    /**
     * Process form submission
     * @param form
     * @param formData
     * @param ignoreValidation
     * @return
     */
    @Override
    @Transactional
    public FormData submitForm(Form form, FormData formData, boolean ignoreValidation) {
        FormData updatedFormData = formData;
        updatedFormData = FormUtil.executeElementFormatDataForValidation(form, formData);
        if (!ignoreValidation) {
            updatedFormData = validateFormData(form, formData);
        } else {
            updatedFormData.clearFormErrors();
        }
        Map<String, String> errors = updatedFormData.getFormErrors();
        if (!updatedFormData.getStay() && (errors == null || errors.isEmpty())) {
            // generate primary key if necessary
            Element primaryElement = FormUtil.findElement(FormUtil.PROPERTY_ID, form, formData);
            if (primaryElement != null) {
                //format data to generate id
                FormUtil.executeElementFormatData(primaryElement, formData);
            }
            
            String primaryKeyValue = form.getPrimaryKeyValue(updatedFormData);
            if (primaryKeyValue == null || primaryKeyValue.trim().length() == 0) {
                // no primary key value specified, generate new primary key value
                primaryKeyValue = UuidGenerator.getInstance().getUuid();
                updatedFormData.setPrimaryKeyValue(primaryKeyValue);
                
                //set to request param
                formData.addRequestParameterValues(FormUtil.PROPERTY_ID, new String[]{primaryKeyValue});
            } else if (isNewRecordWithAliasingId(form, primaryKeyValue)) {
                // an id such as "otherId/" or "otherId%2F" is a different record but the same upload folder as
                // "otherId", so the records' files would mix and deleting one record would delete the other's files
                // a form without an id field shows the message as the form's own error
                String errorKey = FormUtil.getElementParameterName((primaryElement != null) ? primaryElement : form);
                updatedFormData.addFormError(errorKey, ResourceBundleUtil.getMessage("form.form.error.aliasingId"));
                LogUtil.warn(FormServiceImpl.class.getName(), "Refused a new record id that shares another id's upload folder: "
                        + primaryKeyValue.replaceAll("[\\r\\n]", "_"));
                return updatedFormData;
            }
            // no errors, save form data
            updatedFormData = executeFormStoreBinders(form, updatedFormData);
        }
        return updatedFormData;
    }
    
    /**
     * Whether a submitted record id is new and would name the same upload folder as a different id on this server (see
     * {@link #aliasesOnThisServer(String)}; {@link FileUtil#isAliasingPrimaryKey(String)} is the stricter rule for every
     * file system, used where a new id can be generated instead). An existing record keeps its id, so its files stay
     * reachable.
     */
    protected boolean isNewRecordWithAliasingId(Form form, String primaryKeyValue) {
        if (!aliasesOnThisServer(primaryKeyValue)) {
            return false;
        }
        Object storeBinder = form.getStoreBinder();
        if (storeBinder != null && !(storeBinder instanceof org.joget.apps.form.lib.DefaultFormBinder)) {
            // a custom store binder keeps its records elsewhere, so whether this one exists cannot be told here
            return false;
        }
        try {
            return loadStoredRecord(form, primaryKeyValue) == null;
        } catch (Exception e) {
            // the id is known to alias another folder: without proof that the record exists, treat it as new
            LogUtil.debug(FormServiceImpl.class.getName(), "Could not look up record " + primaryKeyValue + ": " + e.getMessage());
            return true;
        }
    }

    /**
     * Whether an id names another id's upload folder on this server: URL-decoding or Unicode normalisation changes it
     * ("id%2F", a decomposed accent), or it has an empty segment ("id/", "/id", "a//b"). A segment with surrounding
     * spaces or a trailing dot ("Acme Inc.", "a / b") aliases only where the file system drops them, i.e. on Windows.
     * Segments of dots and spaces only (".", "..", ". ") are left to FileUtil, which refuses them.
     */
    protected boolean aliasesOnThisServer(String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        try {
            if (!id.equals(org.joget.commons.util.SecurityUtil.normalizedFileName(id))) {
                return true;
            }
        } catch (RuntimeException e) {
            return true;
        }
        boolean windows = java.io.File.separatorChar == '\\';
        for (String segment : id.split("[/\\\\]", -1)) {
            if (segment.isEmpty()) {
                return true;
            }
            if (segment.contains(".") && segment.replace(".", "").trim().isEmpty()) {
                continue;
            }
            if (windows && (!segment.equals(segment.trim()) || segment.endsWith("."))) {
                return true;
            }
        }
        return false;
    }

    /** Loads the stored record with this id from the form's table, or null when there is none. */
    protected FormRow loadStoredRecord(Form form, String primaryKeyValue) {
        org.joget.apps.form.dao.FormDataDao formDataDao = (org.joget.apps.form.dao.FormDataDao) AppUtil.getApplicationContext().getBean("formDataDao");
        return formDataDao.load(form, primaryKeyValue);
    }

    /**
     * Store the data of a form field element
     * @param form
     * @param element
     * @param formData
     * @return 
     */
    @Override
    public FormData storeElementData(Form form, Element element, FormData formData) {
        return recursiveExecuteFormStoreBinders(form, element, formData);
    }

    /**
     * Validates form data submitted for a specific form
     * @param form
     * @param formData
     * @return
     */
    @Override
    public FormData validateFormData(Form form, FormData formData) {
        FormUtil.executeValidators(form, formData);
        
        //set all remaining privious submission error to error map
        for (String id : formData.getPreviousFormErrors().keySet()) {
            formData.addFormError(id, formData.getPreviousFormError(id));
        }
        
        //set all file error to error map
        for (String id : formData.getFileErrors().keySet()) {
            formData.addFormError(id, formData.getFileError(id));
        }
        
        return formData;
    }

    /**
     * Retrieves form data submitted via a HTTP servlet request
     * @param request
     * @return
     */
    @Override
    public FormData retrieveFormDataFromRequest(FormData formData, HttpServletRequest request) {
        if (formData == null) {
            formData = new FormData();
        }
        // handle standard parameters
        Enumeration<String> e = request.getParameterNames();
        while (e.hasMoreElements()) {
            String paramName = e.nextElement();
            paramName = StringEscapeUtils.escapeHtml(paramName);
            String[] values = request.getParameterValues(paramName);
            formData.addRequestParameterValues(paramName, values);
        }
        
        handleFiles(formData);
        handleErrors(formData);
        
        return formData;
    }

    /**
     * Retrieves form data submitted via a HTTP servlet request parameters map
     * @param formData
     * @param requestMap
     * @return 
     */
    @Override
    public FormData retrieveFormDataFromRequestMap(FormData formData, Map requestMap) {
        if (formData == null) {
            formData = new FormData();
        }
        // handle standard parameters
        for (String key : (Set<String>) requestMap.keySet()) {
            Object paramValue = requestMap.get(key);
            if (paramValue != null) {
                Class type = paramValue.getClass();
                if (type.isArray()) {
                    formData.addRequestParameterValues(key, (String[]) paramValue);
                } else {
                    formData.addRequestParameterValues(key, new String[]{paramValue.toString()});
                }
            } else {
                formData.addRequestParameterValues(key, new String[]{""});
            }
        }
        
        //used to handle form menu stay after add new record submission, there is no id in query string to load the record.
        if (formData.getPrimaryKeyValue() == null || formData.getPrimaryKeyValue().isEmpty()) {
            if (formData.getRequestParameter(FormUtil.PROPERTY_ID) != null &&
                        !formData.getRequestParameter(FormUtil.PROPERTY_ID).isEmpty()) {
                formData.setPrimaryKeyValue(formData.getRequestParameter(FormUtil.PROPERTY_ID));
            } else if (formData.getRequestParameter(FormUtil.FORM_META_ORIGINAL_ID) != null &&
                        !formData.getRequestParameter(FormUtil.FORM_META_ORIGINAL_ID).isEmpty()) {
                formData.setPrimaryKeyValue(formData.getRequestParameter(FormUtil.FORM_META_ORIGINAL_ID));
            }
        }
        
        handleFiles(formData);
        handleErrors(formData);
        
        return formData;
    }
    
    private void handleErrors (FormData formData) {
        if (formData.getPreviousFormErrors().isEmpty() && formData.getRequestParameter(FormUtil.FORM_ERRORS_PARAM) != null) {
            try {
                String json = formData.getRequestParameter(FormUtil.FORM_ERRORS_PARAM);
                JSONObject obj = new JSONObject(json);
                JSONObject errors = obj.getJSONObject("errors");
                if (errors != null) {
                    Iterator keys = errors.keys();
                    while (keys.hasNext()) {
                        String key = (String) keys.next();
                        formData.addPreviousFormError(key, (String) errors.get(key).toString());
                    }
                }
            } catch (Exception e) {}
        }
    }
    
    private void handleFiles(FormData formData) {
        // handle multipart files
        Map<String, MultipartFile[]> fileMap = FileStore.getFileMap();
        if (fileMap != null && !fileMap.isEmpty()) {
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            boolean directSubmission = request != null && Boolean.TRUE.equals(request.getAttribute(FormService.DIRECT_SUBMISSION));
            Set<String> fieldIds = new HashSet<String>();
            for (String param : formData.getRequestParams().keySet()) {
                fieldIds.add(param);
                if (param.endsWith("_path")) {
                    fieldIds.add(param.substring(0, param.length() - 5));
                }
            }

            // Keep track of files processed by this form
            List<String> processedKeys = new ArrayList<String>();

            for (String paramName : fileMap.keySet()) {
                if (directSubmission || fieldIds.contains(paramName)) {
                    try {
                        MultipartFile[] files = FileStore.getFiles(paramName);
                        List<String> paths = new ArrayList<String>();
                        for (MultipartFile file : files) {
                            if (file != null && file.getOriginalFilename() != null && !file.getOriginalFilename().isEmpty()) {
                                String path = FileManager.storeFile(file);
                                paths.add(path);
                            }
                        }
                        if (!paths.isEmpty()) {
                            formData.addRequestParameterValues(paramName, paths.toArray(new String[]{}));
                        }
                        processedKeys.add(paramName); 
                    } catch (FileLimitException ex) {
                        formData.addFileError(paramName, ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()}));
                        processedKeys.add(paramName); 
                    }
                }
            }

            // safely removes files only this form processed leaving custom plugin files in the FileStore 
            for (String key : processedKeys) {
                fileMap.remove(key);
            }
        }

        Collection<String> errorList = FileStore.getFileErrorList();
        if (errorList != null && !errorList.isEmpty()) {
            for (String paramName : errorList) {
                formData.addFileError(paramName, ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()}));
            }
        }
    }
    
    /**
     * Invokes actions (e.g. buttons) in the form
     * @param form
     * @param formData
     * @return
     */
    @Override
    public FormData executeFormActions(Form form, FormData formData) {
        FormData updatedFormData = formData;
        updatedFormData = FormUtil.executeActions(form, form, formData);
        
        //update stored data back to load binder when load binder data have referenceTable & referenceKey
        //this is due to there is a cache reference to previous loaded data.
        for (Map.Entry<FormLoadBinder,FormRowSet>  entry : formData.getLoadBinderMap().entrySet()) {
            FormRowSet loadBinderFormRowSet = entry.getValue();
            
            if (!loadBinderFormRowSet.isEmpty() 
                    && !loadBinderFormRowSet.isMultiRow()
                    && loadBinderFormRowSet.getReferenceTable() != null 
                    && loadBinderFormRowSet.getReferenceKey() != null) {
                
                Element element = ((FormBinder) entry.getKey()).getElement();
                
                FormStoreBinder storeBinder = element.getStoreBinder();
                FormRowSet storeBinderFormRowSet = formData.getStoreBinderData(storeBinder);
                
                if (storeBinderFormRowSet != null && !storeBinderFormRowSet.isMultiRow() 
                        && !storeBinderFormRowSet.isEmpty()) {
                    
                    //only merge the FormRow to maintain the same FormRowSet object
                    FormRow loadRow = loadBinderFormRowSet.get(0);
                    FormRow storeRow = storeBinderFormRowSet.get(0);

                    if (loadRow.getId() != null && loadRow.getId().equals(storeRow.getId())) {
                        //merge storeRow to loadRow
                        loadRow.putAll(storeRow);
                    }
                }
            }
        }
        
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            request.setAttribute("id", updatedFormData.getPrimaryKeyValue());
        }
        return updatedFormData;
    }

    /**
     * Preloads data for an element, e.g. field options, etc. by calling all option binders in the element.
     * @param element
     * @param formData
     * @return
     */
    @Override
    public FormData executeFormOptionsBinders(Element element, FormData formData) {
        // create new form data if necessary
        if (formData == null) {
            formData = new FormData();
        }

        // find and call all option binders in the form
        formData = FormUtil.executeOptionBinders(element, formData);
        return formData;
    }

    /**
     * Loads data for a specific row into an element by calling all load binders in the element.
     * @param element
     * @param formData
     * @return
     */
    @Override
    public FormData executeFormLoadBinders(Element element, FormData formData) {
        // create new form data if necessary
        if (formData == null) {
            formData = new FormData();
        }

        // find and call all option binders in the form
        formData = FormUtil.executeLoadBinders(element, formData);
        return formData;
    }

    /**
     * Executes store binders for a form
     * @param form
     * @param formData
     * @return
     */
    @Override
    public FormData executeFormStoreBinders(Form form, FormData formData) {
        formData.setWorkflowVariables(new HashMap<String, String>());
        
        // get formatted data from all elements
        formData = FormUtil.executeElementFormatData(form, formData);

        //recursively execute FormStoreBinders
        formData = recursiveExecuteFormStoreBinders(form, form, formData);
        
        String activityId = formData.getActivityId();
        String processId = formData.getProcessId();
        if ((activityId != null || processId != null) && !formData.getWorkflowVariables().isEmpty()) {
            WorkflowManager workflowManager = (WorkflowManager) WorkflowUtil.getApplicationContext().getBean("workflowManager");
            if (activityId != null) {
                workflowManager.activityVariables(activityId, formData.getWorkflowVariables());
            } else {
                //handle by appServiceImpl.submitFormToStartProcess
            }
        }

        return formData;
    }
    
    /**
     * Recursively executes all the store binders in a form
     * @param form
     * @param element
     * @param formData
     * @return 
     */
    @Override
    public FormData recursiveExecuteFormStoreBinders(Form form, Element element, FormData formData) {
        if (!element.isReadonly(formData) && element.isAuthorize(formData) && element.continueValidation(formData)) {

            //load child element store binder to store before the main form
            Collection<Element> children = element.getChildren(formData);
            if (children != null) {
                for (Element child : children) {
                    formData = recursiveExecuteFormStoreBinders(form, child, formData);
                }
            }

            //if store binder exist && element is not readonly, run it
            FormStoreBinder binder = element.getStoreBinder();
            if (!(element instanceof AbstractSubForm) && binder != null) {
                FormRowSet rowSet = formData.getStoreBinderData(element.getStoreBinder());

                String tableName = "";
                if (rowSet != null && "true".equalsIgnoreCase(((FormBinder) binder).getPropertyString("autoHandleFiles"))) {
                    String formDefId = ((FormBinder) binder).getPropertyString("autoHandleFilesformDefId");
                    if (formDefId.isEmpty()) {
                        Form elementForm = null;
                        if (element instanceof AbstractSubForm) {
                            Collection<Element> elChildren = element.getChildren();
                            if (!elChildren.isEmpty()) {
                                elementForm = (Form) elChildren.iterator().next();
                            }
                        } else {
                            elementForm = FormUtil.findRootForm(element);
                        }
                        if (elementForm != null) {
                            tableName = elementForm.getPropertyString(FormUtil.PROPERTY_TABLE_NAME);
                        }
                    } else {
                        AppService appService = (AppService) AppUtil.getApplicationContext().getBean("appService");
                        tableName = appService.getFormTableName(AppUtil.getCurrentAppDefinition(), formDefId);
                    }
                    if (!tableName.isEmpty()) {
                        // copied-row file references may only take files from the rows this element loaded
                        Collection<String> loadedIds = new ArrayList<String>();
                        FormRowSet loaded = formData.getLoadBinderData(element);
                        if (loaded != null) {
                            for (FormRow row : loaded) {
                                loadedIds.add(row.getId());
                            }
                        }
                        FileUtil.setAllowedCopyRowSources(loadedIds);
                        try {
                            FileUtil.checkAndUpdateFileName(rowSet, tableName, null);
                        } finally {
                            FileUtil.clearAllowedCopyRowSources();
                        }
                    }
                }
                
                //check id is set for single row data, it may not set when there is no id field in the form
                if (!rowSet.isMultiRow() && !rowSet.isEmpty() && 
                        (rowSet.get(0).getId() == null || rowSet.get(0).getId().isEmpty())) {
                    String primaryKey = element.getPrimaryKeyValue(formData);
                    if (primaryKey != null && !primaryKey.isEmpty()) {
                        rowSet.get(0).setId(primaryKey);
                    }
                }
                
                // execute binder
                FormRowSet binderResult = binder.store(element, rowSet, formData);
                formData.setStoreBinderData(binder, binderResult);
                
                if (rowSet != null) {
                    if ((formData.getActivityId() != null || formData.getProcessId() != null) 
                            && !rowSet.isMultiRow() && !rowSet.isEmpty() 
                            && "true".equalsIgnoreCase(((FormBinder) binder).getPropertyString("autoHandleWorkflowVariable"))) {
                        FormRow row = rowSet.get(0);
                        FormUtil.retrieveWorkflowVariables(row, element, formData);
                    }
                    
                    if ("true".equalsIgnoreCase(((FormBinder) binder).getPropertyString("autoHandleFiles")) && !tableName.isEmpty()) {
                        FileUtil.storeFileFromFormRowSet(rowSet, tableName, null);
                    }
                }
            }
        }

        return formData;
    }

    /**
     * Used to retrieves the Form HTML 
     * @param form
     * @param formData
     * @return 
     */
    @Override
    public String retrieveFormHtml(Form form, FormData formData) {
        String formHtml = null;
        if (form != null) {
            if (formData == null) {
                formData = new FormData();
            }
            formHtml = generateElementHtml(form, formData);
        }
        return formHtml;
    }

    /**
     * Used to retrieves the Form HTML when there is errors in form
     * @param form
     * @param formData
     * @return 
     */
    @Override
    public String retrieveFormErrorHtml(Form form, FormData formData) {
        String formHtml = null;
        if (form != null) {
            if (formData == null) {
                formData = new FormData();
            }
            formHtml = generateElementErrorHtml(form, formData);
        }
        return formHtml;
    }
}
