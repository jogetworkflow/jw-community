package org.joget.apps.datalist.lib;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListActionDefault;
import org.joget.apps.datalist.model.DataListActionResult;
import org.joget.apps.datalist.model.DataListFilterQueryObject;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.service.FormService;
import org.joget.apps.form.service.FormUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.workflow.util.WorkflowUtil;
import org.springframework.transaction.annotation.Transactional;

public class FormRowDeleteDataListAction extends DataListActionDefault {
    
    public String getName() {
        return "Form Row Delete Action";
    }

    public String getVersion() {
        return "5.0.0";
    }

    public String getDescription() {
        return "Form Row Delete Action";
    }
    
    public String getLabel() {
        return "Form Row Delete Action";
    }
    
    @Override
    public String getIcon() {
        return "<i class=\"fas fa-trash-alt\"></i>";
    }

    public String getLinkLabel() {
        String label = getPropertyString("label");
        if (label == null || label.isEmpty()) {
            label = "Delete";
        }
        return label;
    }

    public String getHref() {
        return getPropertyString("href");
    }

    public String getTarget() {
        return "post";
    }

    public String getHrefParam() {
        return getPropertyString("hrefParam");
    }

    public String getHrefColumn() {
        return getPropertyString("hrefColumn");
    }

    public String getConfirmation() {
        String confirm = getPropertyString("confirmation");
        if (confirm == null || confirm.isEmpty()) {
            confirm = ResourceBundleUtil.getMessage("datalist.formrowdeletedatalistaction.pleaseConfirm");
        }
        return confirm;
    }
    
    @Override
    public void setProperties(Map<String, Object> properties) {
        properties.put("cssClasses", "btn-danger");
        super.setProperties(properties);
    }

    @Transactional
    public DataListActionResult executeAction(DataList dataList, String[] rowKeys) {
        DataListActionResult result = new DataListActionResult();
        result.setType(DataListActionResult.TYPE_REDIRECT);
        result.setUrl("REFERER");
        
        // only allow POST
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null && !"POST".equalsIgnoreCase(request.getMethod())) {
            return null;
        }
            
        if (rowKeys != null && rowKeys.length > 0) {
            String formDefId = getPropertyString("formDefId");
            AppDefinition appDef = AppUtil.getCurrentAppDefinition();
            Form form = getForm(appDef, formDefId);
            // errors a delete binder reports, for example a row it refused to delete, shown once after the redirect
            Collection<String> deleteErrors = new java.util.LinkedHashSet<String>();
            
            for (String id : rowKeys) {
                FormData formData = new FormData();
                formData.setPrimaryKeyValue(id);
                formData.addFormResult(FormUtil.FORM_RESULT_LOAD_ALL_DATA, FormUtil.FORM_RESULT_LOAD_ALL_DATA); //for Multipage form
                
                formData = FormUtil.executeLoadBinders(form, formData);
                Map<String, String> loadErrors = new java.util.HashMap<String, String>(formData.getFormErrors());
                FormUtil.recursiveExecuteFormDeleteBinders(form, formData, 
                        "true".equalsIgnoreCase(getPropertyString("deleteGridData")),
                        "true".equalsIgnoreCase(getPropertyString("deleteSubformData")),
                        "true".equalsIgnoreCase(getPropertyString("abortRelatedRunningProcesses")),
                        "true".equalsIgnoreCase(getPropertyString("deleteFiles")));
                for (Map.Entry<String, String> e : formData.getFormErrors().entrySet()) {
                    if (e.getValue() != null && !e.getValue().isEmpty() && !e.getValue().equals(loadErrors.get(e.getKey()))) {
                        deleteErrors.add(e.getValue());
                    }
                }
            }
            if (!deleteErrors.isEmpty()) {
                result.setMessage(String.join(" ", deleteErrors));
            }
        }

        return result;
    }

    public String getPropertyOptions() {
        String formDefField = null;
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        if (appDef != null) {
            String formJsonUrl = "[CONTEXT_PATH]/web/json/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/forms/options";
            formDefField = "{name:'formDefId',label:'@@datalist.formrowdeletedatalistaction.formId@@',type:'selectbox',options_ajax:'" + formJsonUrl + "',required:'True'}";
        } else {
            formDefField = "{name:'formDefId',label:'@@datalist.formrowdeletedatalistaction.formId@@',type:'textfield',required:'True'}";
        }
        Object[] arguments = new Object[]{formDefField};
        String json = AppUtil.readPluginResource(getClass().getName(), "/properties/datalist/formRowDeleteDataListAction.json", arguments, true, "message/datalist/formRowDeleteDataListAction");
        return json;
    }
    
    protected Form getForm(AppDefinition appDef, String formDefId) {
        FormService formService = (FormService) AppUtil.getApplicationContext().getBean("formService");
        FormDefinitionDao formDefinitionDao = (FormDefinitionDao) AppUtil.getApplicationContext().getBean("formDefinitionDao");
        
        Form form = null;
        FormDefinition formDef = formDefinitionDao.loadById(formDefId, appDef);
        
        if (formDef != null && formDef.getJson() != null) {
            String formJson = formDef.getJson();
            form = (Form) formService.createElementFromJson(formJson);
        }
        
        return form;
    } 

    public String getClassName() {
        return this.getClass().getName();
    }
}
