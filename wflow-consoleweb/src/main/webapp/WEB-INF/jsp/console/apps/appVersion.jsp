<%@ include file="/WEB-INF/jsp/includes/taglibs.jsp" %>

<commons:popupHeader bodyCssClass=" builder-popup no-header" builderTheme="true"/>
<div id="main-body-content">
    <div id="appVersionDiv">   
        <ui:jsontable url="${pageContext.request.contextPath}/web/json/console/app/${appId}/version/list?${pageContext.request.queryString}"
                      var="JsonDataTable"
                      divToUpdate="appVersionList"
                      jsonData="data"
                      rowsPerPage="15"
                      width="100%"
                      sort="version"
                      desc="true"
                      hrefParam="version"
                      hrefDialogWindowName="_blank"
                      hrefQuery="false"
                      hrefDialog="false"
                      hrefDialogTab="false"
                      hrefDialogTitle="Form Dialog"
                      checkbox="true"
                      checkboxId="version"
                      checkboxSelectSingle="true"
                      checkboxButton1="console.app.version.label.newVersion"
                      checkboxCallback1="newVersion"
                      checkboxOptional1="true"
                      checkboxButton2="console.app.version.label.publish.button"
                      checkboxCallback2="publishVersion"
                      checkboxButton3="console.app.version.label.unpublish.button"
                      checkboxCallback3="unpublishVersion"
                      checkboxButton4="console.app.version.label.view"
                      checkboxCallback4="viewVersion"
                      checkboxButton5="general.method.label.delete"
                      checkboxCallback5="deleteVersion"
                      fields="['version','published','description','dateCreated','dateModified']"
                      column1="{key: 'version', label: 'console.app.common.label.version', sortable: true}"
                      column2="{key: 'published', label: 'console.app.common.label.published', sortable: true, relaxed: true}"
                      column3="{key: 'description', label: 'console.app.common.label.description', sortable: false, relaxed: true}"                   
                      column4="{key: 'dateCreated', label: 'console.app.common.label.dateCreated', sortable: true}"
                      column5="{key: 'dateModified', label: 'console.app.common.label.dateModified', sortable: true}"
                      />
        <script>
            function showLoading() {
                UI.blockUI();                 
            }

            function newVersion(version){
                UI.confirm('<ui:msgEscJS key="console.app.version.label.newVersion.confirm"/>',
                    () => {
                        showLoading();
                        var callback = {
                            success : function(data) {
                                const CustomBuilder = parent.CustomBuilder;
                                const get_cbuilder_msg = parent.get_cbuilder_msg;
                                try {
                                    data = JSON.parse(data);
                                } catch (e) {
                                    parent.$.unblockUI();
                                    // showLoading blocks this page (the versions dialog iframe), not the parent
                                    UI.unblockUI();
                                    CustomBuilder.showMessage(get_cbuilder_msg("abuilder.invalidServerResponse"), "danger", false)
                                    console.error("Unable to parse data as JSON");
                                    return;
                                }
                                parent.$.unblockUI();
                                if (data.error || !data.appVersion) {
                                    // the new version was not created (e.g. a builder definition or form data table failed)
                                    UI.unblockUI();
                                    CustomBuilder.showMessage(data.error || get_cbuilder_msg("abuilder.invalidServerResponse"), "danger", false);
                                    return;
                                }
                                parent.CustomBuilder.ajaxRenderBuilder('${pageContext.request.contextPath}/web/console/app/<c:out value="${appId}"/>/'+data.appVersion+'/builders');
                            },
                            error : function() {
                                parent.$.unblockUI();
                                UI.unblockUI();
                                parent.CustomBuilder.showMessage(parent.get_cbuilder_msg("abuilder.invalidServerResponse"), "danger", false);
                            }
                        };
                        ConnectionManager.post('${pageContext.request.contextPath}/web/console/app/<c:out value="${appId}"/>/version/new?version='+version, callback, '');
                    }, {
                        confirmButonLabel: '<ui:msgEscJS key="general.method.label.create"/>',
                        confirmButtonClass: 'dialog-btn-primary',
                    }
                );
            }

            function deleteVersion(version){
                if (version !== ''){
                    UI.confirm('<ui:msgEscJS key="console.app.delete.label.confirm"/>',
                        () => {
                            showLoading();
                            var callback = {
                                success : function() {
                                    parent.$.unblockUI();
                                    document.location.reload(true);
                                    parent.window.CustomBuilder.showMessage("App Version " + version + '<ui:msgEscJS key="console.app.message.delete.toast.message"/>', "success", true);
                                }
                            }
                            ConnectionManager.post('${pageContext.request.contextPath}/web/console/app/<c:out value="${appId}"/>/'+ version +'/delete', callback, '');                    
                        }, {
                            confirmButonLabel: '<ui:msgEscJS key="fbuilder.delete"/>'
                        }
                    );
                }
            }
            
            function publishVersion(version){
                if (version !== '') {
                    UI.confirm('<ui:msgEscJS key="console.app.publish.label.confirm"/>',
                        () => {
                            showLoading();
                            var callback = {
                                successd : function() {
                                    parent.$.unblockUI();
                                    parent.AppBuilder.updatePublishButton(version[0], false);
                                },
                                success : function(data) {
                                    const CustomBuilder = parent.CustomBuilder;
                                    const get_cbuilder_msg = parent.get_cbuilder_msg;
                                    try {
                                        data = JSON.parse(data);
                                    } catch (e) {
                                        CustomBuilder.showMessage(get_cbuilder_msg("abuilder.invalidServerResponse"), "danger", false)
                                        console.error("Unable to parse data as JSON");
                                        return;
                                    }
                                    parent.$.unblockUI();
                                    if (data.status) {
                                        parent.AppBuilder.updatePublishButton(version[0], false);
                                    } else {
                                        CustomBuilder.showMessage(get_cbuilder_msg("abuilder.appLimitExceeded"), "danger", false)
                                    }
                                }
                            }
                            ConnectionManager.post('${pageContext.request.contextPath}/web/console/app/<c:out value="${appId}"/>/'+ version +'/publish', callback, '');
                        }, {
                            confirmButonLabel: '<ui:msgEscJS key="console.app.version.label.publish"/>',
                            confirmButtonClass: 'dialog-btn-primary'
                        }
                    );
                }
            }

            function unpublishVersion(version){
                if (version !== '') {
                    UI.confirm('<ui:msgEscJS key="console.app.unpublish.label.confirm"/>',
                        () => {
                            showLoading();
                            var callback = {
                                success : function() {
                                    parent.$.unblockUI();
                                    parent.AppBuilder.updatePublishButton(version[0], true);
                                }
                            }
                            ConnectionManager.post('${pageContext.request.contextPath}/web/console/app/<c:out value="${appId}"/>/'+ version +'/unpublish', callback, '');
                        }, {
                            confirmButonLabel: '<ui:msgEscJS key="console.app.version.label.unpublish"/>',
                        }
                    );
                }
            }

            function viewVersion(version){
                if (version !== '') {
                    parent.CustomBuilder.ajaxRenderBuilder('${pageContext.request.contextPath}/web/console/app/<c:out value="${appId}"/>/'+version[0]+'/builders');
                }
            }
            function adjustPropertySize(height) {
                return height - 60;
            }
            function reloadTable() {
                filter(JsonDataTable, '&filter=', $('#JsonDataTable_searchCondition').val());
            }
        </script>                
    </div>
</div>                
<commons:popupFooter />


