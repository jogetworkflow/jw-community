<%@ include file="/WEB-INF/jsp/includes/taglibs.jsp" %>
<%@ page import="org.joget.workflow.util.WorkflowUtil"%>
<%@ page import="org.joget.apps.app.service.AppUtil"%>

<%
    String rightToLeft = WorkflowUtil.getSystemSetupValue("rightToLeft");
    pageContext.setAttribute("rightToLeft", rightToLeft);
    String theme = AppUtil.getSystemTheme();
    pageContext.setAttribute("theme", theme);
    pageContext.setAttribute("tinymceCacheToken", AppUtil.getTinymceCacheToken());
%>

<script type="text/javascript" src="${pageContext.request.contextPath}/js/JSON.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/JSONError.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/storage/jquery.html5storage.min.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/tiny_mce/js/tinymce/tinymce.min.js?v=${tinymceCacheToken}"></script>
<script type="text/javascript">
    if (!window.tinymce || /invalid-api-key|invalid-origin|no-origin/.test(tinymce.baseURL)) {
<c:if test="${builderCode ne 'app'}">
        var tinymceCloudFallbackMsg;
        if (!window.tinymce) {
            tinymceCloudFallbackMsg = '<fmt:message key="console.tinymce.cloudFallback.unreachable"/>';
        } else if (/invalid-api-key/.test(tinymce.baseURL)) {
            tinymceCloudFallbackMsg = '<fmt:message key="console.tinymce.cloudFallback.invalidKey"/>';
        } else if (/no-origin/.test(tinymce.baseURL)) {
            tinymceCloudFallbackMsg = '<fmt:message key="console.tinymce.cloudFallback.noOrigin"/>';
        } else {
            tinymceCloudFallbackMsg = '<fmt:message key="console.tinymce.cloudFallback.invalidDomain"/>';
        }
</c:if>
        try { delete window.tinymce; delete window.tinyMCE; } catch (e) { window.tinymce = window.tinyMCE = undefined; }
        var tinymceCloudTags = document.querySelectorAll('script[src*="/js/tiny_mce/js/tinymce/tinymce.min.js"]');
        for (var i = 0; i < tinymceCloudTags.length; i++) { tinymceCloudTags[i].parentNode.removeChild(tinymceCloudTags[i]); }
        document.write('<scr' + 'ipt src="${pageContext.request.contextPath}/js/tiny_mce_local/js/tinymce/tinymce.min.js"><\/scr' + 'ipt>');
<c:if test="${builderCode ne 'app'}">
        $(function() {
            var b = window.CustomBuilder || (window.parent && window.parent.CustomBuilder);
            if (b && b.showMessage) { b.showMessage(tinymceCloudFallbackMsg, "danger"); }
        });
</c:if>
    }
</script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/ace/ace.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/sweetAlert2/resources/sweetalert2.min.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/dropzone/dropzone.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/tinyColorPicker/jqColorPicker.min.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/tooltipster/js/tooltipster.bundle.min.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/speakingurl/speakingurl.min.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/web/console/i18n/peditor?build=<fmt:message key="build.number"/>"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/jquery/scrollTo/jquery.scrollTo.min.js"></script>
<script type="text/javascript" src="${pageContext.request.contextPath}/js/jquery/jquery.propertyeditor.js?build=<fmt:message key="build.number"/>"></script>

<script type="text/javascript" src="${pageContext.request.contextPath}/wro/codeMirror.min.js"></script>

<script type="text/javascript" src="${pageContext.request.contextPath}/js/codemirror6/codemirror6-bundle.js"></script>
<link rel="stylesheet" href="${pageContext.request.contextPath}/wro/codeMirror6.min.css" />


<!-- For sql mode, it is separated, because putting it in wro.xml messes up the regular expression, -->
<!-- as it will get combined together with the next line, which fails the regex after building -->
<script type="text/javascript" src="${pageContext.request.contextPath}/js/codemirror/mode/sql/sql.js"></script>


<script type="text/javascript">// Immediately after the js include
    Dropzone.autoDiscover = false;
</script>
<script type="text/javascript" src="${pageContext.request.contextPath}/wro/coloris.min.js"></script>

<link rel="stylesheet" type="text/css" href="${pageContext.request.contextPath}/js/sweetAlert2/resources/sweetalert2.min.css" />
<link rel="stylesheet" type="text/css" href="${pageContext.request.contextPath}/js/dropzone/dropzone.css" />
<link rel="stylesheet" type="text/css" href="${pageContext.request.contextPath}/js/tooltipster/css/tooltipster.bundle.min.css" />
<link rel="stylesheet" type="text/css" href="${pageContext.request.contextPath}/css/jquery.propertyeditor.css?build=<fmt:message key="build.number"/>" />
<link rel="stylesheet" type="text/css" href="${pageContext.request.contextPath}/universal/lib/material-design-iconic-font/css/material-design-iconic-font.min.css" />
<link rel="stylesheet" href="${pageContext.request.contextPath}/wro/coloris.min.css" />

<link rel="stylesheet" href="${pageContext.request.contextPath}/wro/codeMirror.min.css" />

<c:if test="${not empty theme and theme ne 'classic'}">
        <link href="${pageContext.request.contextPath}/css/builderTheme.css" rel="stylesheet" />
</c:if>
        
<c:if test="${rightToLeft == 'true' || fn:startsWith(currentLocale, 'ar') == true}">
    <link rel="stylesheet" type="text/css" href="${pageContext.request.contextPath}/css/jquery.propertyeditor_rtl.css?build=<fmt:message key="build.number"/>">
    <script type="text/javascript">
        UI.rtl = true;
        $(document).ready(function(){
            $("body").addClass("rtl");
        });
    </script>    
</c:if>
<c:if test="${fn:startsWith(currentLocale, 'zh') == true}">
    <script type="text/javascript" src="${pageContext.request.contextPath}/js/tiny-pinyin/tiny-pinyin.js"></script>
</c:if>
<c:if test="${fn:startsWith(currentLocale, 'ja') == true}">
    <script type="text/javascript" src="${pageContext.request.contextPath}/js/wanakana/wanakana.min.js"></script>
</c:if>    
<c:if test="${fn:startsWith(currentLocale, 'ko') == true}">
    <script type="text/javascript" src="${pageContext.request.contextPath}/js/aromanize-js/aromanize.js"></script>
</c:if>   