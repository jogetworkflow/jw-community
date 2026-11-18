package org.joget.apps.form.model;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.apps.form.service.FileUtil;
import org.joget.apps.form.service.FormService;
import org.joget.apps.form.service.FormUtil;
import org.joget.commons.util.UuidGenerator;

public class GridInnerDataStoreBinderWrapper extends FormBinder implements FormStoreBinder, FormDeleteBinder {
    protected final GridInnerDataRetriever dataRetriever;
    protected final FormStoreBinder storeBinder;
    protected boolean deleteGridData = false;
    protected boolean deleteSubformData = false;
    protected boolean abortProcess = false;
    protected boolean deleteFiles = false;
    protected FormData formData = null;;
    
    public String getName() {
        return "GridInnerDataStoreBinderWrapper";
    }

    public String getVersion() {
        return "6.0.0";
    }

    public String getDescription() {
        return "";
    }

    public String getLabel() {
        return "Grid Inner Data Store Binder Wrapper";
    }

    public String getClassName() {
        return getClass().getName();
    }

    public String getPropertyOptions() {
        return "";
    }

    public boolean isDeleteGridData() {
        return deleteGridData;
    }

    public void setDeleteGridData(boolean deleteGridData) {
        this.deleteGridData = deleteGridData;
    }

    public boolean isDeleteSubformData() {
        return deleteSubformData;
    }

    public void setDeleteSubformData(boolean deleteSubformData) {
        this.deleteSubformData = deleteSubformData;
    }

    public boolean isAbortProcess() {
        return abortProcess;
    }

    public void setAbortProcess(boolean abortProcess) {
        this.abortProcess = abortProcess;
    }
    
    public boolean isDeleteFiles() {
        return deleteFiles;
    }

    public void setDeleteFiles(boolean deleteFiles) {
        this.deleteFiles = deleteFiles;
    }
    
    public GridInnerDataStoreBinderWrapper (GridInnerDataRetriever dataRetriever, FormStoreBinder storeBinder) {
        this.dataRetriever = dataRetriever;
        this.storeBinder = storeBinder;
    }
    
    

    public FormRowSet store(Element element, FormRowSet rows, FormData formData) {
        this.formData = formData;
        
        //handle deleted row inner form/grid data. The removed rows' own upload folders are deleted after the
        //store: a row copied from a removed row takes its files during the store, so deleting them first would
        //lose the copy. Everything else is cleaned up before the store, while the removed rows still exist.
        Set<String> deletedIds = findDeletedRowIds(element, rows, formData);
        cleanUpDeletedRows(deletedIds, isDeleteGridData(), isDeleteSubformData(), isAbortProcess(), isDeleteFiles(), false);
        
        if (rows != null && !rows.isEmpty()) {
            //store inner form/grid data
            storeInnerData(rows);
        }    

        storeBinder.store(element, rows, formData);
        
        if (isDeleteFiles()) {
            deleteRowFiles(deletedIds);
        }
        
        return rows;
    } 
    
    public void delete(Element element, FormRowSet rows, FormData formData, boolean deleteGrid, boolean deleteSubform, boolean abortProcess, boolean deleteFiles) {
        if (deleteGrid || deleteSubform || abortProcess || deleteFiles) {
            handleDeletedRows(element, null, formData, deleteGrid, deleteSubform, abortProcess, deleteFiles);
        }
        
        if (storeBinder instanceof FormDeleteBinder) {
            ((FormDeleteBinder) storeBinder).delete(element, rows, formData, deleteGrid, deleteSubform, abortProcess, deleteFiles);
        } else if (element.getLoadBinder() != null && element.getLoadBinder() instanceof FormDataDeletableBinder) {
            FormDataDeletableBinder binder = (FormDataDeletableBinder) element.getLoadBinder();
            FormDataDao formDataDao = (FormDataDao) FormUtil.getApplicationContext().getBean("formDataDao");
            formDataDao.delete(binder.getFormId(), binder.getTableName(), rows);
        }
    }
    
    public void handleDeletedRows(Element element, FormRowSet rows, FormData formData, boolean deleteGrid, boolean deleteSubform, boolean abortProcess, boolean deleteFiles) {
        cleanUpDeletedRows(findDeletedRowIds(element, rows, formData), deleteGrid, deleteSubform, abortProcess, deleteFiles, deleteFiles);
    }

    /**
     * The ids of the rows this element loaded that are not in the submitted rows (rows removed in the grid).
     */
    protected Set<String> findDeletedRowIds(Element element, FormRowSet rows, FormData formData) {
        //get load binder data of this element
        FormRowSet loadedRows = formData.getLoadBinderData(element);
        //lazy load binder data if not yet loaded
        if (loadedRows == null) {
            FormLoadBinder loadBinder = element.getLoadBinder();
            if (loadBinder != null) {
                String primaryKeyValue = element.getPrimaryKeyValue(formData);
                loadedRows = loadBinder.load(element, primaryKeyValue, formData);
                if (loadedRows != null) {
                    formData.setLoadBinderData(loadBinder, loadedRows);
                }
            }
        }

        Set<String> ids = new HashSet<String>();
        if (loadedRows != null && !loadedRows.isEmpty()) {
            for (FormRow r : loadedRows) {
                if (r.getId() != null && !r.getId().isEmpty()) {
                    ids.add(r.getId());
                }
            }
        }
        
        if (!ids.isEmpty() && rows != null && !rows.isEmpty()) {
            for (FormRow r : rows) {
                if (r.getId() != null && !r.getId().isEmpty() && ids.contains(r.getId())) {
                    ids.remove(r.getId());
                }
            }
        }
        
        return ids;
    }

    /**
     * Deletes the upload folders of the given removed rows.
     */
    protected void deleteRowFiles(Set<String> ids) {
        Form innerForm = dataRetriever.getInnerForm();
        if (innerForm != null && ids != null) {
            for (String id : ids) {
                FileUtil.deleteFiles(innerForm, id);
            }
        }
    }

    /**
     * Aborts the processes of, and deletes the inner form/grid data (and its files) of, the given removed rows.
     * Their own upload folders are deleted only when deleteRowFiles is set.
     */
    protected void cleanUpDeletedRows(Set<String> ids, boolean deleteGrid, boolean deleteSubform, boolean abortProcess, boolean deleteFiles, boolean deleteRowFiles) {
        if (!ids.isEmpty()) {
            Form innerForm = dataRetriever.getInnerForm();
            if (innerForm != null) {
                for (String id : ids) {
                    //abort process
                    if (abortProcess) {
                        FormUtil.abortRunningProcessForRecord(id);
                    }

                    //delete files
                    if (deleteRowFiles) {
                        FileUtil.deleteFiles(innerForm, id);
                    }
                    
                    //remove inner data
                    if (deleteGrid || deleteSubform) {
                        FormUtil.recursiveDeleteChildFormData(innerForm, id, deleteGrid, deleteSubform, abortProcess, deleteFiles);
                    }
                }
            }
        }
    }
    
    public void storeInnerData(FormRowSet rows) {
        Form innerForm = dataRetriever.getInnerForm();
        if (innerForm == null) {
            return;
        }
        
        FormService formService = (FormService) AppUtil.getApplicationContext().getBean("formService");
        
        for (FormRow r : rows) {
            FormData rowFormData = dataRetriever.getFormData(r);
            if (rowFormData != null) {
                if (rowFormData.getPrimaryKeyValue() == null || rowFormData.getPrimaryKeyValue().isEmpty()) {
                    if (r.getId() == null || r.getId().isEmpty()) {
                        r.setId(UuidGenerator.getInstance().getUuid());
                    }
                    rowFormData.setPrimaryKeyValue(r.getId());
                }
                
                //set the data to load binder, else readonly field can't store correctly.
                if (innerForm.getLoadBinder() != null) {
                    FormRowSet tempSet = new FormRowSet();
                    tempSet.add(r);
                    rowFormData.setLoadBinderData(innerForm.getLoadBinder(), tempSet);
                }
                
                //format data
                FormUtil.executeElementFormatData(innerForm, rowFormData);
                
                if (rowFormData.getStoreBinders().size() > 1) {
                    //skip the form element and start with its child
                    for (Element e : innerForm.getChildren()) {
                        formService.recursiveExecuteFormStoreBinders(innerForm, e, rowFormData);
                    }
                }
                
                //update form element data back to row
                if (innerForm.getStoreBinder() != null) {
                    FormRowSet childRows = rowFormData.getStoreBinderData(innerForm.getStoreBinder());
                    r.putAll(childRows.get(0));
                }
            } else {
                rowFormData = new FormData();
                rowFormData.setPrimaryKeyValue(r.getId());
                rowFormData.addRequestParameterValues(FormUtil.FORM_META_ORIGINAL_ID, new String[]{r.getId()});
            }
            
            if (this.formData != null && this.formData.getRequestParameter("saveAsDraft") != null) {
                rowFormData.addRequestParameterValues("saveAsDraft", this.formData.getRequestParameterValues("saveAsDraft"));
            }

            FormUtil.executePostFormSubmissionProccessor(innerForm, rowFormData);
        }
    }
    
    @Override
    public Map<String, Object> getProperties(){
        return ((FormBinder)storeBinder).getProperties();
    }
    
    @Override
    public void setProperties(Map<String, Object> properties){
        ((FormBinder)storeBinder).setProperties(properties);
    }
    
    @Override
    public Object getProperty(String property){
        return ((FormBinder)storeBinder).getProperty(property);
    }
    
    @Override
    public String getPropertyString(String property){
        return ((FormBinder)storeBinder).getPropertyString(property);
    }
    
    @Override
    public void setProperty(String property, Object value){
        ((FormBinder)storeBinder).setProperty(property, value);
    }
    
    @Override
    public Element getElement() {
        return ((FormBinder)storeBinder).getElement();
    }

    @Override
    public void setElement(Element element) {
        ((FormBinder)storeBinder).setElement(element);
    }
}
