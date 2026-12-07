<%@ page import="org.joget.apps.app.service.AppUtil"%>
<%@ page import="org.joget.apps.datalist.service.DataListUtil"%>
<%@ page import="org.joget.commons.util.LogUtil"%>
<%@ include file="/WEB-INF/jsp/includes/taglibs.jsp" %>
<%@ page import="org.joget.apps.datalist.model.DataList, org.joget.apps.datalist.service.DataListDecorator, org.joget.apps.datalist.table.DataListTableTemplate"%>

<c:set scope="request" var="dataListId" value="${dataList.id}"/>
<style>
    .dataList .pagebanner, .dataList .pagebanner + .exportlinks {
        width: 50% !important;
        display: inline-block !important;
        margin: 0px !important;
        background: transparent !important;
        border: none !important;
    }
    .size_sm *:is(.dataList .pagebanner, .dataList .pagebanner + .exportlinks) {
        font-size: 11px;
    }
    .dataList .pagebanner {
        text-align: start !important;
    }
    .dataList .exportlinks {
        text-align: end !important;
    }
    @media (max-width: 550px) {
        .dataList .pagebanner, .dataList .pagebanner + .exportlinks {
            width: 100% !important;
            text-align: center !important;
            margin-bottom: 5px !important;
        }
    }
</style>
<div id="dataList_${dataList.id}" data-responsivemode="${dataList.responsiveMode}" class="dataList<c:if test="${!empty dataList.properties.template && !empty dataList.template}"> <c:out value="${dataList.template.name}"/></c:if> <c:if test="${!dataList.isAuthorized}">unauthorized</c:if> <c:if test="${empty dataList.actions}">no_action</c:if> <c:if test="${dataList.noExport}">no_export</c:if>">
    <c:choose>
        <c:when test="${dataList.isAuthorized}">
            <script type="text/javascript" src="${pageContext.request.contextPath}/js/footable/responsiveTable.js?build=<fmt:message key="build.number"/>" defer></script>
            <link rel="preload" href="${pageContext.request.contextPath}/js/footable/fonts/footable.woff" as="font" crossorigin />
            
            <c:set var="isQuickEditEnabled" value="<%= AppUtil.isQuickEditEnabled() %>"/>
            <c:if test="${isQuickEditEnabled && !dataList.disableQuickEdit}">
            <div class="quickEdit" style="display: none">
                <a href="<c:out value="${pageContext.request.contextPath}/web/console/app/${appId}/${appVersion}/datalist/builder/${dataList.id}"/>" target="_blank"><i class="fas fa-pencil-alt"></i>  <fmt:message key="adminBar.label.list"/>: <c:out value="${dataList.name}"/></a>
            </div>
            </c:if>

            <c:catch var="dataListException">

                <c:set var="actionResult" value="${dataList.actionResult}" />
                <c:set var="redirected" value="false" />
                <c:if test="${!empty actionResult}">
                    <c:if test="${!empty actionResult.message}">
                        <script>
                            UI.alert("<c:out value="${actionResult.message}"/>");
                        </script>
                    </c:if>
                    <c:choose>
                        <c:when test="${actionResult.type == 'REDIRECT' && actionResult.url == 'REFERER'}">
                            <c:set var="redirected" value="true" />
                            <script>
                                location.href = "<ui:escape value="${header['Referer']}" format="javascript"/>";
                            </script>
                        </c:when>
                        <c:when test="${actionResult.type == 'REDIRECT'  && !empty actionResult.url}">
                            <c:set var="redirected" value="true" />
                            <script>
                                location.href = "<ui:escape value="${actionResult.url}" format="javascript"/>";
                            </script>
                        </c:when>
                        <c:otherwise>   

                        </c:otherwise>
                    </c:choose>
                </c:if>
                <c:if test="${!redirected}">
                    <% DataList currentDataList = (DataList) pageContext.findAttribute("dataList"); /* request attributes, not c:set: a pooled c:set keeps its last value, and with it the rows, after the request */ try { %>
                        <% request.setAttribute("dataListRows", currentDataList.getRows()); %>
                    <% } catch (Throwable dataListRowsError) { pageContext.setAttribute("dataListBinderException", dataListRowsError); } %>
                    <% request.setAttribute("dataListSize", currentDataList.getSize()); %>
                    <% request.setAttribute("dataListPageSize", currentDataList.getPageSize()); %>
                    <% request.setAttribute("decorator", currentDataList.getPrimaryKeyDecorator()); %>

                    <!-- set default button position if value is null -->
                    <c:set var="buttonPosition" value="${dataList.actionPosition}" />

                    <c:set var="buttonFloat" value="left" />
                    <c:if test="${buttonPosition eq 'topRight' || buttonPosition eq 'bottomRight' || buttonPosition eq 'bothRight'}">
                        <c:set var="buttonFloat" value="right" />
                    </c:if>

                    <!-- set checkbox position if value is null -->
                    <c:set var="checkboxPosition" value="${dataList.checkboxPosition}" />

                    <c:set var="selectionType" value="multiple" />
                    <c:if test="${dataList.selectionType eq 'single'}">
                        <c:set var="selectionType" value="single" />
                    </c:if>

                    <c:if test="${!empty dataListBinderException}">
                        <c:set var="dataListBinderGenericError"><fmt:message key="dbuilder.errorGenerating"/></c:set>
                        <%
                        // the root cause (e.g. a database error) is only shown to the app's designers
                        String exceptionMessage = DataListUtil.getBinderErrorMessage((Throwable)pageContext.findAttribute("dataListBinderException"), (String)pageContext.findAttribute("dataListBinderGenericError"));
                        %>
                        <div class="datalist-error"><c:out value="<%= exceptionMessage %>"/></div>
                    </c:if>
                    <c:if test="${!empty dataList.binder && !empty dataList.binder.properties.errorMsg}">
                        <div class="datalist-error"><c:out value="${dataList.binder.properties.errorMsg}"/></div>
                    </c:if>
                        
                    <c:set var="templateHtml">
                        ${dataList.html}
                    </c:set>    
                        
                    <style>
                        ${dataList.styles}
                    </style>    

                    <!-- Display Filters -->        
                    <c:if test="${fn:length(dataList.filterTemplates) gt 1}">
                        <c:if test="${dataList.returnNoDataWhenFilterNotSet}">
                            <p class="msg setFilterToSeeData">
                                <fmt:message key="dbuilder.pleaseSubmitFilter"/>
                            </p>    
                        </c:if>    
                        <form name="filters_${dataListId}" class="filter_form" id="filters_${dataListId}" action="?" method="GET">
                            <a class="mobile_search_trigger" title="<ui:msgEscHTML key="dbuilder.filter"/>"><i class="fas fa-filter"></i> <fmt:message key="dbuilder.filter"/></a>
                            <div class="filters">
                                <c:forEach items="${dataList.filterTemplates}" var="template">
                                    ${template}
                                </c:forEach><c:if test="${dataList.templateSortable}"><%@ include file="dataListTemplateSort.jspf" %></c:if>
                                 <span class="filter-cell">
                                     <input type="submit" class="form-button btn btn-secondary btn-sm button" value="<ui:msgEscHTML key="general.method.label.show"/>"/>
                                 </span>
                            </div>
                        </form>
                    </c:if><c:if test="${fn:length(dataList.filterTemplates) le 1 && dataList.templateSortable}">
                    <%-- a list template without filters: sorting only --%>
                    <div class="filter_form datalist_sort">
                        <form name="filters_${dataListId}" class="filter_form" id="filters_${dataListId}" action="?" method="GET">
                            <div class="filters">
                                <c:if test="${!empty dataList.filterTemplates}">${dataList.filterTemplates[0]}</c:if>
<%@ include file="dataListTemplateSort.jspf" %>
                                <span class="filter-cell">
                                    <input type="submit" class="form-button btn btn-secondary btn-sm button" value="<ui:msgEscHTML key="general.method.label.show"/>"/>
                                </span>
                            </div>
                        </form>
                    </div>
                    </c:if>

                    <!-- Display Main Table -->
                    <c:set var="qs"><ui:decodeurl value="${queryString}"/></c:set>
                    <form name="form_${dataListId}" action="?<c:out value="${qs}" escapeXml="true"/>" method="POST">
                        <!-- Display Buttons -->
                        <c:if test="${buttonPosition eq 'topLeft' || buttonPosition eq 'topRight' || buttonPosition eq 'bothLeft' || buttonPosition eq 'bothRight'}">
                            <c:if test="${!empty dataList.actions}">
                                <div class="actions top ${buttonFloat}">
                                    <c:forEach items="${dataList.actions}" var="action">
                                        <c:if test="${!(empty dataListRows[0] || checkboxPosition eq 'no') || action.visibleOnNoRecord}">
                                            <c:set var="buttonConfirmation" value="" />
                                            <c:if test="${!empty action.confirmation}">
                                                <c:set var="buttonConfirmation" value=" data-confirmation=\"${fn:escapeXml(action.confirmation)}\""/>
                                            </c:if>
                                            <c:set var="buttonCssClasses" value="" />
                                            <c:if test="${!empty action.properties.cssClasses}">
                                                <c:set var="buttonCssClasses" value="${action.properties.cssClasses}"/>
                                            </c:if>
                                            <button data-target="<c:out value="${action.target}" escapeXml="true"/>" data-href="<c:out value="${action.href}" escapeXml="true"/>" data-hrefParam="<c:out value="${action.hrefParam}" escapeXml="true"/>" name="<c:out value="${dataList.actionParamName}" escapeXml="true"/>" class="form-button btn button <c:out value="${buttonCssClasses}" escapeXml="true"/> <c:out value="${action.properties.id}" escapeXml="true"/> ${action.properties.BUILDER_GENERATED_CSS}" ${action.properties.BUILDER_GENERATED_ATTR} value="<c:out value="${action.properties.id}" escapeXml="true"/>" ${buttonConfirmation}>${action.linkLabel}</button>
                                        </c:if>
                                    </c:forEach>
                                </div>
                            </c:if>        
                        </c:if>
                        
                        <c:choose>
                            <c:when test="${!empty templateHtml}">
                                <div class="table-wrapper">
                                    <c:out value="${templateHtml}" escapeXml="false"/>
                                </div>
                            </c:when>
                            <c:otherwise>
                                <c:if test="${!empty dataList.properties.cardCollapsible && dataList.properties.cardCollapsible eq 'true'}">
                                    <div class="collapsibleBtns" style="display:none">
                                        <a class="expandAll"><i class="fas fa-plus-square"></i> <fmt:message key="dbuilder.expandAll"/></a>
                                        <a class="collapseAll"><i class="fas fa-minus-square"></i> <fmt:message key="dbuilder.collapseAll"/></a>
                                    </div>    
                                </c:if>
                                <div class="table-wrapper" data-disableresponsive="${dataList.disableResponsive}">
                                    <c:set var="tableStyle" value=""/>
                                    <c:if test="${!empty dataList.properties.draggabletable && dataList.properties.draggabletable eq 'true'}">
                                        <c:set var="tableStyle" value="draggabletable"/>
                                    </c:if>
                                    <c:if test="${!empty dataList.properties.showhidecolumns && dataList.properties.showhidecolumns eq 'true'}">
                                        <c:set var="tableStyle" value="${tableStyle} showhidecolumns"/><c:if test="${dataList.exportVisibleColumnsOnly}"><c:set var="tableStyle" value="${tableStyle} exportVisibleColumnsOnly"/></c:if>
                                    </c:if>
                                    <c:if test="${!empty dataList.properties.cardCollapsible && dataList.properties.cardCollapsible eq 'true'}">
                                        <c:set var="tableStyle" value="${tableStyle} cardCollapsible"/>
                                        
                                        <c:if test="${!empty dataList.properties.cardCollapseByDefault && dataList.properties.cardCollapseByDefault eq 'true'}">
                                            <c:set var="tableStyle" value="${tableStyle} cardCollapseByDefault"/>
                                        </c:if>
                                    </c:if>
                                   <fmt:message key="dbuilder.selectAll" var="selectAllLabel" /><%
                                       // the default table layout (see DataListTableTemplate); an export of this list replaces the page
                                       DataListTableTemplate dataListTableTemplate = new DataListTableTemplate((DataList) pageContext.findAttribute("dataList"));
                                       dataListTableTemplate.setRowsError((Throwable) pageContext.findAttribute("dataListBinderException"));
                                       String dataListTableHtml;
                                       try {
                                           dataListTableHtml = dataListTableTemplate.renderTable(request, response, pageContext.findAttribute("dataListRows"),
                                                   (Integer) pageContext.findAttribute("dataListSize"), (Integer) pageContext.findAttribute("dataListPageSize"),
                                                   (DataListDecorator) pageContext.findAttribute("decorator"), "xrounded_shadowed responsivetable " + pageContext.findAttribute("tableStyle"),
                                                   (String) pageContext.findAttribute("selectAllLabel"));
                                       } catch (ServletException e) {
                                           throw e;
                                       } catch (Exception e) {
                                           throw new ServletException(e);
                                       }
                                       if (dataListTableTemplate.isExport()) {
                                           // the export replaces the page, so the rest of it is not rendered
                                           if (dataListTableTemplate.isExportWrittenToResponse()) {
                                               out.clearBuffer();
                                           }
                                           return;
                                       }
                                       out.write(dataListTableHtml);
                                   %>
                                </div>
                            </c:otherwise>
                        </c:choose>      
                        
                        <!-- Display Buttons -->
                        <c:if test="${buttonPosition eq 'bottomLeft' || buttonPosition eq 'bottomRight' || buttonPosition eq 'bothLeft' || buttonPosition eq 'bothRight'}">
                            <c:if test="${!empty dataList.actions}">
                                <div class="actions bottom ${buttonFloat}">
                                    <c:forEach items="${dataList.actions}" var="action">
                                        <c:if test="${!(empty dataListRows[0] || checkboxPosition eq 'no') || action.visibleOnNoRecord}">
                                            <c:set var="buttonConfirmation" value="" />
                                            <c:if test="${!empty action.confirmation}">
                                                <c:set var="buttonConfirmation" value=" data-confirmation=\"${fn:escapeXml(action.confirmation)}\""/>
                                            </c:if>
                                            <c:set var="buttonCssClasses" value="" />
                                            <c:if test="${!empty action.properties.cssClasses}">
                                                <c:set var="buttonCssClasses" value="${action.properties.cssClasses}"/>
                                            </c:if>
                                            <button data-target="<c:out value="${action.target}" escapeXml="true"/>" data-href="<c:out value="${action.href}" escapeXml="true"/>" data-hrefParam="<c:out value="${action.hrefParam}" escapeXml="true"/>" name="<c:out value="${dataList.actionParamName}" escapeXml="true"/>" class="form-button btn button <c:out value="${buttonCssClasses}" escapeXml="true"/> <c:out value="${action.properties.id}" escapeXml="true"/> ${action.properties.BUILDER_GENERATED_CSS}" ${action.properties.BUILDER_GENERATED_ATTR} value="<c:out value="${action.properties.id}" escapeXml="true"/>" ${buttonConfirmation}>${action.linkLabel}</button>
                                        </c:if>
                                    </c:forEach>
                                </div>
                            </c:if>    
                        </c:if>
                        
                        ${dataList.injectedHTML}<c:if test="${dataList.exportSettings.confirm || (dataList.exportSettings.selectedRowsOnly && !empty dataList.exportSettings.selectionParameterName)}">
                        <c:if test="${dataList.exportSettings.confirm}"><style>
                            /* the popup's background, font and buttons come from the SweetAlert theme styles (sweetAlert2_custom.css);
                               its controls take the theme's colour, border and focus variables, so they follow the theme and dark mode */
                            .dataListExportDialog { --dle-accent: var(--jgt-btn-colorPrimary, var(--console-button-primary-bg, #009265)); --dle-border: var(--theme-border-color, var(--jgt-border-color, #dee2e6)); }
                            .dataListExportDialog .swal2-html-container { text-align: start; }
                            .dataListExportDialog p { margin: 0 0 14px; white-space: pre-line; overflow-wrap: anywhere; }
                            .dataListExportDialog .dataListExportDialog_ticked { padding: 8px 12px; border-inline-start: 3px solid var(--dle-accent); background: var(--jgt-tertiary-bg, rgba(0, 0, 0, 0.04)); border-radius: var(--jgt-border-radius, 4px); }
                            .dataListExportDialog fieldset { border: 0; margin: 0 0 14px; padding: 0; min-width: 0; }
                            .dataListExportDialog legend, .dataListExportDialog .dataListExportDialog_field > label { display: block; float: none; width: 100%; font-weight: 600; margin: 0 0 6px; padding: 0; font-size: inherit; line-height: inherit; color: inherit; border: 0; }
                            .dataListExportDialog .dataListExportDialog_format { display: inline-flex; align-items: center; gap: 6px; margin-inline-end: 8px; margin-bottom: 6px; padding: 6px 12px; border: var(--jgt-border-width, 1px) solid var(--dle-border); border-radius: var(--jgt-border-radius, 4px); cursor: pointer; }
                            .dataListExportDialog .dataListExportDialog_format:has(input:checked) { border-color: var(--dle-accent); box-shadow: inset 0 0 0 1px var(--dle-accent); }
                            .dataListExportDialog label { margin: 0; font-weight: normal; color: inherit; cursor: pointer; }
                            .dataListExportDialog input[type=radio], .dataListExportDialog input[type=checkbox] { accent-color: var(--dle-accent); width: 1rem; height: 1rem; margin: 0; position: static; cursor: pointer; }
                            .dataListExportDialog input:focus-visible { outline: 2px solid var(--dle-accent); outline-offset: 2px; }
                            .dataListExportDialog .dataListExportDialog_field { margin-bottom: 14px; }
                            .dataListExportDialog .dataListExportDialog_fileRow { display: flex; align-items: center; gap: 6px; }
                            .dataListExportDialog .dataListExportDialog_fileRow input { flex: 1 1 auto; min-width: 0; width: auto; box-sizing: border-box; margin: 0; padding: 6px 10px; font: inherit; color: inherit; background: transparent; border: var(--jgt-border-width, 1px) solid var(--dle-border); border-radius: var(--jgt-border-radius, 4px); }
                            .dataListExportDialog .dataListExportDialog_fileRow input:focus { outline: 0; border-color: var(--dle-accent); box-shadow: 0 0 0 3px var(--jgt-focus-ring-color, rgba(13, 110, 253, 0.25)); }
                            .dataListExportDialog .dataListExportDialog_ext { color: var(--jgt-secondary-color, inherit); opacity: 0.85; }
                            .dataListExportDialog .dataListExportDialog_option { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
                        </style></c:if>
                        <script>
                            // export links: the ticked rows (Export Only Ticked Rows) and the export dialog (Ask Users to Confirm)
                            $(function(){
                                var list = $("#dataList_<ui:escape value="${dataList.id}" format="javascript"/>");
                                var name = "<c:if test="${dataList.exportSettings.selectedRowsOnly}"><ui:escape value="${dataList.exportSettings.selectionParameterName}" format="javascript"/></c:if>";
                                var key = encodeURIComponent(name);
                                var confirmExport = ${dataList.exportSettings.confirm};
                                // this list's export links, found by their export parameter wherever a template puts them
                                // (List Studio moves them into its own Export menu)
                                var exportLinks = ".exportlinks a, a[href*='<ui:escape value="${dataList.getDataListEncodedParamName('e')}" format="javascript"/>=']";
                                // the link's parameters, without the ticked ids it may already carry
                                var split = function(href){
                                    var hash = href.indexOf("#") > -1 ? href.substring(href.indexOf("#")) : "";
                                    var parts = href.substring(0, href.length - hash.length).split("?");
                                    var params = (parts[1] || "").split("&").filter(function(p){
                                        return p !== "" && (name === "" || (p.split("=")[0] !== key && decodeURIComponent(p.split("=")[0]) !== name));
                                    });
                                    return {base: parts[0], params: params, hash: hash};
                                };
                                // ticked rows on this page, and the ones kept from other pages (hidden inputs)
                                var ticked = function(){
                                    var seen = {}, ids = [];
                                    if (name !== "") {
                                        list.find("input[type=checkbox]:checked, input[type=radio]:checked, input[type=hidden]").filter(function(){
                                            return $(this).attr("name") === name;
                                        }).each(function(){
                                            var value = $(this).val();
                                            if (!seen[value]) {
                                                seen[value] = true;
                                                ids.push(value);
                                            }
                                        });
                                    }
                                    return ids;
                                };
                                var addTicked = function(link){
                                    $.each(ticked(), function(i, value){
                                        link.params.push(key + "=" + encodeURIComponent(value));
                                    });
                                    return link;
                                };
                                // too long for a link (servers refuse long request lines): post the same parameters
                                var post = function(link){
                                    // to the page itself (not "?" with the current query, whose values would win), in a new tab like the links
                                    var form = $("<form method='post' target='_blank' style='display:none'></form>").attr("action", link.base !== "" ? link.base : window.location.pathname);
                                    $.each(link.params, function(i, p){
                                        var pair = p.split("=");
                                        // the server writes a space in a link as "+"
                                        var decode = function(v){ return decodeURIComponent(v.replace(/\+/g, " ")); };
                                        form.append($("<input type='hidden'/>").attr("name", decode(pair[0])).val(decode(pair.slice(1).join("="))));
                                    });
                                    if (typeof ConnectionManager !== "undefined" && ConnectionManager.tokenName) {
                                        form.append($("<input type='hidden'/>").attr("name", ConnectionManager.tokenName).val(ConnectionManager.tokenValue));
                                    }
                                    $("body").append(form);
                                    form.trigger("submit");
                                    form.remove();
                                };
                                var toUrl = function(link){
                                    return link.base + (link.params.length ? "?" + link.params.join("&") : "") + link.hash;
                                };
                                if (!confirmExport) {
                                    list.on("click", exportLinks, function(){
                                        var href = $(this).attr("href");
                                        if (!href) {
                                            return;
                                        }
                                        var link = addTicked(split(href));
                                        var url = toUrl(link);
                                        if (url.length <= 4000) {
                                            $(this).attr("href", url);
                                            return;
                                        }
                                        post(link);
                                        return false;
                                    });
                                    return;
                                }
                                var userFileName = ${dataList.exportSettings.userFileName};
                                var userOptions = ${dataList.exportSettings.userOptions};
                                var headerFooter = ${dataList.exportSettings.headerFooterTextSet};
                                var fileNameParam = "<ui:escape value="${dataList.getDataListEncodedParamName('efn')}" format="javascript"/>";
                                var noHeaderParam = "<ui:escape value="${dataList.getDataListEncodedParamName('enh')}" format="javascript"/>";
                                var noHeaderFooterParam = "<ui:escape value="${dataList.getDataListEncodedParamName('enhf')}" format="javascript"/>";
                                var defaultFileName = "<ui:escape value="${dataList.exportSettings.designerFileName}" format="javascript"/>";
                                var message = "<ui:escape value="${dataList.exportSettings.confirmMessage}" format="javascript"/>";
                                var text = {
                                    title: "<fmt:message key="dbuilder.exportDialog.title" var="exportDialogText"/><ui:escape value="${exportDialogText}" format="javascript"/>",
                                    format: "<fmt:message key="dbuilder.exportDialog.format" var="exportDialogText"/><ui:escape value="${exportDialogText}" format="javascript"/>",
                                    fileName: "<fmt:message key="dbuilder.exportDialog.fileName" var="exportDialogText"/><ui:escape value="${exportDialogText}" format="javascript"/>",
                                    columnNames: "<fmt:message key="dbuilder.exportDialog.columnNames" var="exportDialogText"/><ui:escape value="${exportDialogText}" format="javascript"/>",
                                    headerFooter: "<fmt:message key="dbuilder.exportDialog.headerFooter" var="exportDialogText"/><ui:escape value="${exportDialogText}" format="javascript"/>",
                                    tickedRows: "<fmt:message key="dbuilder.exportDialog.tickedRows" var="exportDialogText"/><ui:escape value="${exportDialogText}" format="javascript"/>",
                                    exportButton: "<fmt:message key="dbuilder.exportDialog.export" var="exportDialogText"/><ui:escape value="${exportDialogText}" format="javascript"/>",
                                    cancel: "<fmt:message key="dbuilder.exportDialog.cancel" var="exportDialogText"/><ui:escape value="${exportDialogText}" format="javascript"/>"
                                };
                                var extensions = {"1": ".csv", "2": ".xlsx", "3": ".xml", "5": ".pdf"};
                                var typeOf = function(href){
                                    var match = /[?&]d-[^=&]*-e=(\d+)/.exec(href);
                                    return match ? match[1] : "";
                                };
                                var uid = 0;
                                var go = function(link){
                                    var url = toUrl(link);
                                    if (url.length <= 4000) {
                                        window.open(url, "_blank");
                                    } else {
                                        post(link);
                                    }
                                };
                                list.on("click", exportLinks, function(e){
                                    var clicked = $(this);
                                    if (!clicked.attr("href")) {
                                        return;
                                    }
                                    e.preventDefault();
                                    var links = list.find(exportLinks);
                                    var id = "dataListExport_" + (++uid);
                                    var body = $("<div class='dataListExportDialog_body'></div>");
                                    if (message !== "") {
                                        body.append($("<p class='dataListExportDialog_message' dir='auto'></p>").text(message));
                                    }
                                    var count = ticked().length;
                                    if (count > 0) {
                                        body.append($("<p class='dataListExportDialog_ticked'></p>").text(text.tickedRows.replace("{0}", count)));
                                    }
                                    var extension = $("<span class='dataListExportDialog_ext' dir='ltr'></span>");
                                    var formats = $("<fieldset class='dataListExportDialog_formats'></fieldset>").append($("<legend></legend>").text(text.format));
                                    links.each(function(i){
                                        var radio = $("<input type='radio' class='form-check-input'/>").attr("name", id + "_format").attr("id", id + "_format" + i).val(i).prop("checked", this === clicked[0]);
                                        // the whole box is the label: a click anywhere on it picks the format
                                        formats.append($("<label class='dataListExportDialog_format'></label>").attr("for", id + "_format" + i).append(radio).append($("<span></span>").text($(this).text())));
                                    });
                                    if (links.length > 1) {
                                        body.append(formats);
                                    }
                                    var selected = function(){
                                        return links.eq(parseInt(formats.find("input:checked").val() || "0", 10));
                                    };
                                    var fileInput = null;
                                    if (userFileName) {
                                        fileInput = $("<input type='text' maxlength='150' class='form-control' dir='auto'/>").attr("id", id + "_file").val(defaultFileName).attr("placeholder", "export");
                                        body.append($("<div class='dataListExportDialog_field'></div>").append($("<label></label>").attr("for", id + "_file").text(text.fileName))
                                            .append($("<span class='dataListExportDialog_fileRow' dir='ltr'></span>").append(fileInput).append(extension)));
                                    }
                                    var updateExtension = function(){
                                        extension.text(extensions[typeOf(selected().attr("href"))] || "");
                                    };
                                    formats.on("change", "input", updateExtension);
                                    updateExtension();
                                    var columnNames = null, headerFooterText = null;
                                    if (userOptions) {
                                        columnNames = $("<input type='checkbox' class='form-check-input' checked/>").attr("id", id + "_columns");
                                        body.append($("<div class='dataListExportDialog_option'></div>").append(columnNames).append($("<label></label>").attr("for", id + "_columns").text(text.columnNames)));
                                        if (headerFooter) {
                                            headerFooterText = $("<input type='checkbox' class='form-check-input' checked/>").attr("id", id + "_headerFooter");
                                            body.append($("<div class='dataListExportDialog_option'></div>").append(headerFooterText).append($("<label></label>").attr("for", id + "_headerFooter").text(text.headerFooter)));
                                        }
                                    }
                                    // the export link with what the user chose
                                    var chosen = function(){
                                        var link = addTicked(split(selected().attr("href")));
                                        var own = [fileNameParam, noHeaderParam, noHeaderFooterParam];
                                        link.params = link.params.filter(function(p){
                                            var k = p.split("=")[0];
                                            return own.indexOf(k) < 0 && own.indexOf(decodeURIComponent(k)) < 0;
                                        });
                                        if (fileInput !== null && $.trim(fileInput.val()) !== "" && $.trim(fileInput.val()) !== defaultFileName) {
                                            link.params.push(encodeURIComponent(fileNameParam) + "=" + encodeURIComponent($.trim(fileInput.val())));
                                        }
                                        if (columnNames !== null && !columnNames.prop("checked")) {
                                            link.params.push(encodeURIComponent(noHeaderParam) + "=1");
                                        }
                                        if (headerFooterText !== null && !headerFooterText.prop("checked")) {
                                            link.params.push(encodeURIComponent(noHeaderFooterParam) + "=1");
                                        }
                                        return link;
                                    };
                                    if (typeof Swal === "undefined") {
                                        // a theme without SweetAlert: confirm with the browser, using the list's settings
                                        if (window.confirm(message !== "" ? message : text.title)) {
                                            go(chosen());
                                        }
                                        return false;
                                    }
                                    // the same popup as Joget's other confirmations (UI.asyncConfirm), so it follows the theme
                                    Swal.fire({
                                        title: text.title,
                                        html: body[0],
                                        showCancelButton: true,
                                        reverseButtons: true,
                                        confirmButtonText: text.exportButton,
                                        cancelButtonText: text.cancel,
                                        focusConfirm: false,
                                        returnFocus: false,
                                        customClass: {
                                            popup: "dialog-swal-popup dialog-swal-container dataListExportDialog",
                                            confirmButton: "dialog-btn-primary",
                                            cancelButton: "dialog-btn-tertiary"
                                        },
                                        didOpen: function(popup){
                                            // start on the format the user clicked
                                            $(popup).find(".dataListExportDialog_formats input:checked").trigger("focus");
                                        },
                                        preConfirm: function(){
                                            return chosen();
                                        }
                                    }).then(function(result){
                                        $("body").removeClass("swal2-shown"); //causing page can't scroll
                                        // back to the link the user clicked (keyboard users)
                                        clicked.trigger("focus");
                                        if (result.isConfirmed) {
                                            go(result.value);
                                        }
                                    });
                                    return false;
                                });
                            });
                        </script>
                        </c:if>
                    </form>
                </c:if>    
            </c:catch>

            <c:if test="${!empty dataListException}">
                <h1 id="title">
                    <fmt:message key="general.error.error500"/>
                </h1>
                <div id="error_content" style="font-size:13px">
                    <br><br>
                    <fmt:message key="general.error.error500Description"/>
                    <br><br>
                    <ul style="text-align:left; display:inline-block">
                        <li><fmt:message key="console.footer.label.revision"/></li>
                        <li><fmt:message key="general.error.date"/>: <fmt:formatDate pattern="d MMM yyyy HH:mm:ss" value="<%= new java.util.Date() %>"/></li>
                        <fmt:message key="general.error.errorDetails"/>
                    </ul>
                    <p>&nbsp;</p>
                </div>
        <%
        Throwable t =(Throwable)pageContext.findAttribute("dataListException");  
        LogUtil.error("/jsp/dbuilder/dataListView.jsp", t, "Error rendering datalist");
        %>
            </c:if>
        </c:when>
        <c:when test="${!empty dataList.unauthorizedMsg}">
            <h3>${dataList.unauthorizedMsg}</h3>
        </c:when>            
        <c:otherwise>    
            <h3><fmt:message key="form.form.message.noPermission"/></h3>
        </c:otherwise>    
    </c:choose>
</div>

<script>
    //serialize all inputs into a query string
    DataListUtil = {
        submitForm: function(form) {
            var params = UrlUtil.serializeForm($(form));
            var queryStr = window.location.search;
            params = params.replace(/\+/g, " ");
            var newUrl = UrlUtil.mergeRequestQueryString(queryStr, params);
            window.location.href = "?" + newUrl;
            return false;
        }
    }
    $(document).ready(function() {
        $("form[name='form_${dataListId}']").find("input[type='checkbox']").addClass('form-check-input');
        $("form[name='form_${dataListId}']").on(
            "click",
            "tbody .select_checkbox input[type='checkbox']",
            function () {
                var $form = $(this).closest("form");
                var value = $(this).val();
                var checked = $(this).is(":checked");

                // sync left + right checkbox for the same row (same value)
                $(this).closest("tr")
                    .find(".select_checkbox input[type='checkbox'][value='" + value + "']")
                    .prop("checked", checked);

                // update ALL header checkboxes
                var $rows = $form.find("tbody .select_checkbox input[type='checkbox']");
                var $headers = $form.find("thead .select_checkbox input[type='checkbox']");

                var allChecked =
                    $rows.length > 0 &&
                    $rows.filter(":checked").length === $rows.length;

                $headers.prop("checked", allChecked);
            }
        );       
        //intercept form's submit
        $("#filters_${dataListId}").submit(function(e) {
            e.preventDefault();
            $("#filters_${dataListId}").removeClass("show");
            DataListUtil.submitForm(this);
        });
        $('#filters_${dataListId} > .mobile_search_trigger').off("click").on("click", function(){
            $("#filters_${dataListId}").toggleClass("show");
        });
        $("#dataList_${dataList.id} .exportlinks").each(function() {
            var $exportLinks = $(this);
            if ($exportLinks.data("exportLinksInitialized")) {
                return;
            }
            $exportLinks.data("exportLinksInitialized", true);
            var $pagebanner = $exportLinks.closest(".dataList").find(".pagebanner").first();
            $exportLinks.prepend("<span class='exportlabel'><fmt:message key='form.form.message.exportMessage'/></span>");
            $exportLinks.insertAfter($pagebanner);
            $exportLinks.find("a").attr("target", "_blank"); //download in new page so that it won't block access
        });

        //button 'click' handler
        $("form[name='form_${dataListId}'] button").off("click");
        $("form[name='form_${dataListId}'] button").on("click",  async function(e){
            e.preventDefault();
            var target = $(this).data("target");
            var confirmation = $(this).data("confirmation");
            var href = $(this).data("href");
            var hrefParam = $(this).data("hrefparam");
            var thisObj = $(this);
            var thisForm = $(this).closest("form");
            
            if (target !== undefined && target.toLowerCase() !== "post" && href !== undefined && href !== "" && (hrefParam === undefined || hrefParam === "")) {
                //do Action function
                var doAction = function() {
                    if (target.toLowerCase() === "popup") {
                        if (popupActionDialog == null) {
                            popupActionDialog = new PopupDialog(href);
                        } else {
                            popupActionDialog.src = href;
                        }
                        popupActionDialog.init();
                    } else if (target.toLowerCase() === "_blank") {
                        var win = window.open(href, '_blank');
                        win.focus();
                    } else if (target.toLowerCase() === "_top") {
                        window.top.location = href;
                    } else if (target.toLowerCase() === "_parent") {
                        if (window.parent) {
                            window.parent.location = href;
                        } else {
                            document.location = href;
                        }
                    } else if (target === "" || target.toLowerCase() === "_self") {
                        document.location = href;
                    } else {
                        //iframe
                        var $iframe = $('#' + target);
                        if ( $iframe.length > 0) {
                            $iframe.attr('src', href);   
                        }
                    }
                };
                
                if (confirmation !== undefined && confirmation !== null && confirmation !== "") {
                    if (await showConfirm(this, confirmation)) {
                        doAction();
                    }
                } else {
                    doAction();
                }
                
                return false;
            } else {
                let submitForm = true;
                
                if (target === undefined || target === null || target === "" || target.toLowerCase() === "post") {
                    $("form[name='form_${dataListId}']").removeAttr("target");
                } else if (target.toLowerCase() === "popup") {
                    var url = "${pageContext.request.contextPath}/images/v3/cj.gif";
                    if (popupActionDialog == null) {
                        popupActionDialog = new PopupDialog(url);
                    } else {
                        popupActionDialog.src = url;
                    }
                    $("form[name='form_${dataListId}']").attr("target", "jqueryDialogFrame");
                    if (confirmation !== undefined && confirmation !== null && confirmation !== "") {
                        submitForm = await showConfirm(this, confirmation);
                    }
                    if (submitForm) { 
                        popupActionDialog.init();
                        var name = $(this).attr("name");
                        var value = $(this).val();
                        setTimeout(function(){
                            $("form[name='form_${dataListId}']").append('<input name="'+name+'" value="'+value+'" class="temp_button_input"/>');
                            $("form[name='form_${dataListId}']").submit();
                            $("form[name='form_${dataListId}'] .temp_button_input").remove();
                        }, 1);
                    }
                    return false;
                } else {
                    $("form[name='form_${dataListId}']").attr("target", target);
                }
                
                if (confirmation !== undefined && confirmation !== null && confirmation !== "") {
                    submitForm = await showConfirm(this, confirmation);
                }
                
                if (submitForm) {
                    var name = $(thisObj).attr("name");
                    var value = $(thisObj).val();
                    var hiddenInput = $('<input name="'+name+'" value="'+value+'" class="temp_button_input"/>');
                    thisForm.append(hiddenInput);
                    thisObj.focus(); //to set document.activeElement used in ajax-component
                    thisForm.submit();
                    hiddenInput.remove();
                }
                return submitForm;
            }
        });
        

        if('${checkboxPosition}' !== 'no'){
            if('${selectionType}' === 'single'){
                $("form[name='form_${dataListId}'] tbody .select_radio input[type='radio']").each(function() {
                    $(this).attr('title', $(this).val());
                });
            }else{
                $("form[name='form_${dataListId}'] tbody .select_checkbox input[type='checkbox']").each(function() {
                    $(this).attr('title', $(this).val());
                });
            }
        }

        if ($("#filters_${dataListId}").hasClass("filter_form")){
            let filtercells = $('#filters_${dataListId} .filter-cell:not(:has(.btn))');
            let allHidden = filtercells.length > 0 && filtercells.filter('.hidden-filter').length === filtercells.length;
            if (allHidden) {
                $("#filters_${dataListId}.filter_form").css({
                    'display': 'none'
                });   
            }
        }
    });
    function toggleAll(element) {
        var $form = $(element).closest("form");
        var checked = $(element).is(":checked");

        $form.find("thead .select_checkbox input[type=checkbox]").prop("checked", checked);
        $form.find("tbody .select_checkbox input[type=checkbox]").prop("checked", checked);
    }

    //rewrite to use the dialogues 
    async function showConfirm(element, message) {
        var table = $(element).closest("form");
        if ($(table).find("input[type=checkbox][name|=d]:checked, input[type=radio][name|=d]:checked").length > 0) {
            //if there is a "checked" option, ask the user
            return UI.asyncConfirm(message);
        } else {
            UI.alert('<ui:msgEscJS key="dbuilder.alert.noRecordSelected"/>');
            return false;
        }
    }
</script>