<%@ include file="/WEB-INF/jsp/includes/taglibs.jsp" %>

<commons:header />

<style>
    #main {
        width: 90%;
        margin: auto !important;
        float: none;
        visibility: visible;
        padding-top: 10px;
    }
    div#content-container {
        padding-right: 0px;
    }
    body:not(#login) #footer {
        margin-left: 0px !important;
        margin-right: 0px !important;
    }
</style>

<div id="main">
    <div id="main-body">

        <h3><fmt:message key="general.header.unauthorized"/></h3>

        <fmt:message key="console.app.export.label.formDataNoPermission" />

    </div>
</div>

<script>
    Template.init("#menu-home", "#nav-home-unauthorized");
</script>

<commons:footer />
