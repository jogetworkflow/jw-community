<%@ include file="/WEB-INF/jsp/includes/taglibs.jsp" %>
<%-- the datalist table is written by dbuilder/dataListView.jsp --%>

<c:if test="${requestParameters.isPreview eq 'true'}">
    <script>
        $(document).ready(function() {
            $(".dataList .actions button").attr("disabled", "disabled");
            $(".dataList form input, .dataList form select").attr("disabled", "disabled");
            $(".dataList a").attr("href", "#");
        });
    </script>
</c:if>
   
<div class="datalist-body-content">
    <c:if test="${!empty properties.customHeader}">
        ${properties.customHeader}
    </c:if>
    <c:if test="${!empty properties.error}">
        <h3>Error generating the data list</h3>
        <div id="error">${properties.error}</div>
    </c:if>

    <% request.setAttribute("dataList", pageContext.findAttribute("properties") instanceof java.util.Map ? ((java.util.Map) pageContext.findAttribute("properties")).get("dataList") : null); /* not c:set: a pooled c:set keeps its last value, and with it the rows, after the request */ %>

    <c:if test="${!empty dataList}">
        <jsp:include page="/WEB-INF/jsp/dbuilder/dataListView.jsp" flush="true" />
    </c:if>    
        
    <c:if test="${!empty properties.customFooter}">
        ${properties.customFooter}
    </c:if>    
</div>
