<%@ include file="/WEB-INF/jsp/includes/taglibs.jsp" %>
<%@ page import="org.joget.apps.app.service.AppUtil"%>
<%@ page import="org.joget.commons.util.SecurityUtil"%>
<%@ page import="java.io.File,org.joget.commons.util.SetupManager"%>
<%@ page import="org.joget.commons.util.HostManager"%>

<c:set var="isVirtualHostEnabled" value="<%= HostManager.isVirtualHostEnabled() %>"/>
<c:set var="isNonceSupported" value="<%= SecurityUtil.getNonceGenerator() != null %>"/>
<c:set var="isEnterprise" value="<%= AppUtil.isEnterprise() %>"/>
<c:set var="tinymceChannels" value="<%= AppUtil.TINYMCE_CLOUD_CHANNELS %>"/>
<c:set var="tinymceChannelDefault" value="<%= AppUtil.TINYMCE_CLOUD_CHANNEL_DEFAULT %>"/>

<commons:header />
<style>
    .row-content{
        display: block;
        float: none;
    }

    .row-title{
        font-weight: bold;
    }

    .main-body-row {
        display: none;
    }

    .main-body-row.fine-control-hidden {
        display: none !important;
    }

    /* API whitelist rules grid, lined up with the input column (labels take 30%) */
    .api-rules-container {
        margin-left: 30%;
        width: 70%;
        max-width: 960px;
        box-sizing: border-box;
    }

    body.rtl .api-rules-container {
        margin-left: 0;
        margin-right: 30%;
    }

    table.api-rules {
        width: 100%;
        table-layout: fixed;
        border-collapse: separate;
        border-spacing: 0;
        border: 1px solid var(--console-border-color);
        border-radius: 6px;
        background-color: var(--console-secondary-background-color);
    }

    table.api-rules caption {
        caption-side: top;
        text-align: start;
        padding: 0 0 10px 0;
        color: var(--console-default-font-color);
    }

    table.api-rules .api-rules-caption-title {
        display: block;
        font-weight: 600;
        margin-bottom: 4px;
    }

    table.api-rules .api-rules-caption-hint {
        display: block;
        font-size: 12px;
        line-height: 1.5;
        opacity: 0.7;
    }

    table.api-rules th {
        padding: 8px 10px;
        text-align: start;
        font-weight: 500;
        font-size: 13px;
        background-color: var(--console-main-background-color);
        border-bottom: 1px solid var(--console-border-color);
    }

    table.api-rules th:first-child {
        border-start-start-radius: 6px;
    }

    table.api-rules th:last-child {
        border-start-end-radius: 6px;
    }

    table.api-rules th.col-label {
        width: 25%;
    }

    table.api-rules th.col-pattern {
        width: 40%;
    }

    table.api-rules th.col-action {
        width: 44px;
    }

    table.api-rules td {
        padding: 6px 10px;
        vertical-align: middle;
        border-bottom: 1px solid var(--console-border-color);
    }

    table.api-rules tbody tr:last-child td {
        border-bottom: 0;
    }

    table.api-rules td input[type=text] {
        width: 100%;
        min-width: 0;
    }

    table.api-rules td.col-action {
        padding-left: 0;
        padding-right: 0;
        text-align: center;
    }

    table.api-rules a.delete {
        display: inline-block;
        padding: 6px 8px;
        border-radius: 5px;
        cursor: pointer;
        color: var(--console-default-font-color);
        opacity: 0.5;
    }

    table.api-rules a.delete:hover {
        opacity: 1;
        color: var(--console-button-danger-bg);
        background-color: rgba(220, 53, 69, 0.1);
    }

    .api-rules-container a.add-rule {
        display: inline-block;
        margin-top: 10px;
        padding: 5px 14px;
        border: 1px dashed var(--console-border-color);
        border-radius: 5px;
        cursor: pointer;
        text-decoration: none;
        color: var(--console-button-primary-bg);
    }

    .api-rules-container a.add-rule:hover {
        border-color: var(--console-button-primary-bg);
        background-color: var(--console-button-tertiary-bg-hover);
    }

    @media screen and (max-width: 680px) {
        .api-rules-container,
        body.rtl .api-rules-container {
            margin-left: 0;
            margin-right: 0;
            width: 100%;
            overflow-x: auto;
        }

        table.api-rules {
            min-width: 560px;
        }
    }

    div#content {
        min-height: 100vh;
    }

    .main-body-content-subheader {
        font-weight: 500;
        background-color: transparent;
        margin-bottom: 0px;
        cursor: pointer;
        padding-right: 0;
        padding-left: 0;
        margin-right: 1.6rem;
        width: fit-content;
        padding-bottom:20px !important;
    }

    body.rtl .main-body-content-subheader:first-child {
        margin-right: 0;
    }

    .main-body-content-subheader:hover {
        color: #009265;
    }

    .main-body-content-subheader.selected span{
        color: #009265;
        padding: 0 0 5px 0;
    }

    #header-container {
        display: flex;
        margin-bottom: 20px;
        border-bottom: 1px solid #f0f0f0;
    }

    body[system-theme="dark"] #header-container {
        border-bottom: 1px solid #303030;
    }

    #main-title{
        display: inline-flex;
        justify-content: space-between;
        width: 100%;
        align-items: center;
    }

    #main-body {
        margin-top: 2rem;
    }

    #search-bar {
        width: min-content;
        display: flex;
        align-items: center;
        position:relative;
        border: 1px solid var(--console-border-color);
        height: 20px;
        padding:5px 5px 5px 10px;
        border-radius: 5px;
    }

    div.main-body-row > span > div.form-row.highlight {
        outline: 3px solid var(--console-button-primary-bg);
        border-radius: 3px;
        outline-offset: 0.5rem;    
    }

    #search-bar:has(input:focus-visible) {
        outline: 2px solid var(--console-button-primary-bg-hover);
        border: 1px solid transparent;
    }

    #search-bar #search-icon, #search-bar #search-icon:hover {
        font-size: 0.8rem;
        color: initial;
        cursor: initial;
    }

    body[system-theme='dark'] #search-bar #search-icon, 
    body[system-theme='dark'] #search-bar #search-icon:hover,
    body[system-theme='dark'] #search-bar input,
    body[system-theme='dark'] #search-results {
        color: #e2e2e2;
    }

    #search-bar input{
        width:180px;
        padding: 0px;
        border:none;
        background: transparent;
        border-bottom: none;
        box-shadow: none;
        transition: width 0.5s ease, padding 0.3s ease;
        font-weight: normal;
        outline: 0;
        height: 20px;
        margin-left:5px;
        font-size: 0.8rem;
    }

    body.rtl #search-bar input{
        margin-left: 0px;
        margin-right: 5px;
    }

    #search-results {
        position: absolute;
        top: 100%; 
        left: 0; 
        right: 0;
        background-color: white; 
        border: 1px solid #ccc; 
        z-index: 10; 
        max-height: 200px;
        overflow-y: auto; 
        display: none; 
        width:100%;
        font-weight: normal;
        font-size: 0.8rem;
    }

    body[system-theme='dark'] #search-results {
        background-color: var(--console-main-background-color); 
        border: 1px solid var(--console-border-color);
    }

    #search-results .result-item {
        padding: 5px;
        cursor: pointer;
    }

    .highlight {
        color: #009265;
        font-weight:bold;
    }

    .form-buttons {
        position: sticky;
        bottom: 0px;
        width: 100%;
        display: flex;
        justify-content: flex-start;
        background-color: #fff;
        margin-bottom: 0;
        padding-bottom: 20px;
        padding-top: 20px;
        padding-left: 15px;
        border: 0;
        box-shadow: 0 -4px 4px -2px rgba(0, 0, 0, 0.1);
    }

    body[system-theme='dark'] .form-buttons {
        background-color: #121212;
        box-shadow: 0 -4px 4px -2px rgba(255, 255, 255, 0.1);
    }

    body.rtl .form-buttons {
        padding-left: initial;
        padding-right: 15px;
    }

    body.rtl {
        left:25px;
        right: initial;
    }

    a#licenseLink, a#sysinfoLink {
        background: var(--console-button-secondary-bg)
    }

    a#licenseLink:hover, a#sysinfoLink:hover {
        background: var(--console-button-secondary-bg-hover)
    }

    div#generalSetup:has(div#header-container > div#system.selected) div.form-buttons {
        display: none;
    } 

    input#jsonpWhitelist[disabled], input#jsonpIPWhitelist[disabled] {
        background-color: var(--console-main-background-color);
        border: 1px solid var(--console-border-color);
        color: var(--console-default-font-color);
        -webkit-text-fill-color: var(--console-default-font-color);
        text-shadow: none;
        opacity: 0.5;
        cursor: not-allowed;
    }
</style>
<div id="nav">
    <div id="nav-title">
        <p><i class="fas fa-cogs" id="search-icon"></i> <fmt:message key='console.header.top.label.settings'/></p>
    </div>
    <div id="nav-body">
        <ul id="nav-list">
            <jsp:include page="subMenu.jsp" flush="true" />
        </ul>
    </div>
</div>

<div id="main">
    <div id="main-title">
        <fmt:message key="console.header.submenu.label.setting.general"/> 
        <div id="search-bar">
            <i class="fas fa-search" id="search-icon"></i>
            <input>
            <div id="search-results" class="results-container"></div>
        </div>
    </div>
    <div id="main-action">
    </div>
    <div id="main-body">
        <div id="generalSetup">
            <form method="post" id="generalSettings" class="blockui" action="${pageContext.request.contextPath}/web/console/setting/general/submit">
            <jsp:include page="/web/json/plugin/org.joget.apps.ext.ConsoleWebPlugin/service?spot=settings" />
            <div id="header-container">
                <div class="main-body-content-subheader" id="uiSetting">
                    <span><fmt:message key="console.setting.general.header.uiSetting"/></span>
                </div>
                <div class="main-body-content-subheader" id="timeSettings">
                    <span><fmt:message key="console.setting.general.header.timeSettings"/></span>
                </div>
                <div class="main-body-content-subheader" id="saSettings">
                    <span><fmt:message key="console.setting.general.header.saSettings"/></span>
                </div>
                <div class="main-body-content-subheader" id="apiAccessSettings">
                    <span><fmt:message key="console.setting.general.header.apiAccessSettings"/></span>
                </div>
                <div class="main-body-content-subheader" id="smtpSettings">
                    <span><fmt:message key="console.setting.general.header.smtpSettings"/></span>
                </div>
            </div>
            <div id="content">
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="defaultUserview"><fmt:message key="console.setting.general.label.defaultUserview"/></label>
                            <span class="form-input">
                                <select id="defaultUserview" name="defaultUserview">
                                    <option value="" <c:if test="${!appExists}">selected</c:if>></option>
                                    <c:set var="prevAppName" value="" />
                                    <c:forEach var="userviewDef" items="${userviewDefinitionList}">
                                        <c:set var="userviewPath" value="${userviewDef.appId}/${userviewDef.id}" />
                                        <c:set var="appName" value="${userviewDef.appDefinition.name}" />
                                        <c:if test="${appName != prevAppName}">
                                            <c:if test="${prevAppName ne ''}">
                                            </optgroup>
                                            </c:if>
                                            <c:set var="prevAppName" value="${appName}" />
                                            <optgroup label="<ui:stripTag html="${prevAppName}"/>">
                                        </c:if>
                                        <c:set var="selected"><c:if test="${appExists && userviewPath == settingMap['defaultUserview']}"> selected</c:if></c:set>
                                        <option value="${userviewPath}" ${selected}><ui:stripTag html="${userviewDef.name}"/></option>
                                    </c:forEach>
                                    </optgroup>
                                </select>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="systemTheme"><fmt:message key="console.setting.general.label.system.theme"/></label>
                            <span class="form-input">
                                <select id="systemTheme" name="systemTheme">
                                    <option value="" <c:if test="${settingMap['systemTheme'] eq ''}">selected</c:if>><fmt:message key="console.setting.general.label.device.theme"/></option>
                                    <option value="light" <c:if test="${settingMap['systemTheme'] eq 'light'}">selected</c:if>><fmt:message key="console.setting.general.label.light.theme"/></option>
                                    <option value="dark" <c:if test="${settingMap['systemTheme'] eq 'dark'}">selected</c:if>><fmt:message key="console.setting.general.label.dark.theme"/></option>
                                </select>
                            </span>
                        </div>
                    </span>
                </div> 
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="landingPage"><fmt:message key="console.setting.general.label.landingPage"/></label>
                            <span class="form-input">
                                <input id="defaultLandingPage" type="text" name="landingPage" value="<c:out value="${settingMap['landingPage']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span><span> /home</span></i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="systemTimeZone"><fmt:message key="console.setting.general.label.systemTimeZone"/></label>
                            <span class="form-input">
                                <select id="systemTimeZone" name="systemTimeZone">
                                    <c:forEach var="timezone" items="${timezones}">
                                        <c:set var="selected"><c:if test="${timezone.key == settingMap['systemTimeZone']}"> selected</c:if></c:set>
                                        <option value="${timezone.key}" ${selected}>${timezone.value}</option>
                                    </c:forEach>
                                </select>
                                <br>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> ${timezones[serverTZ]}</i>
                            </span>
                        </div>
                    </span>
                </div>            
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="systemLocale"><fmt:message key="console.setting.general.label.systemLocale"/></label>
                            <span class="form-input">
                                <select id="systemLocale" name="systemLocale">
                                    <c:forEach var="locale" items="${localeList}">
                                        <c:set var="selected"><c:if test="${locale.key == settingMap['systemLocale']}"> selected</c:if></c:set>
                                        <option value="${locale.key}" ${selected}>${locale.value}</option>
                                    </c:forEach>
                                </select>
                                <br>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> en_US</i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="systemDateFormat"><fmt:message key="console.setting.general.label.systemDateFormat"/></label>
                            <span class="form-input">
                                <input id="systemDateFormat" type="text" name="systemDateFormat" value="<c:out value="${settingMap['systemDateFormat']}"/>"/>
                                <br/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> <fmt:message key="console.setting.general.default.systemDateFormat"/></i>
                            </span>
                        </div>
                    </span>
                </div>            
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="dateFormatFollowLocale"><fmt:message key="console.setting.general.label.dateFormatFollowLocale"/></label>
                            <span class="form-input">
                            <c:set var="checked"></c:set>
                            <c:if test="${settingMap['dateFormatFollowLocale'] == 'true'}">
                                <c:set var="checked">checked</c:set>
                            </c:if>
                            <input type="checkbox" id="dateFormatFollowLocale" name="dateFormatFollowLocale" ${checked} />
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="datepickerFollowLocale"><fmt:message key="console.setting.general.label.datepickerFollowLocale"/></label>
                            <span class="form-input">
                            <c:set var="checked"></c:set>
                            <c:if test="${settingMap['datepickerFollowLocale'] == 'true'}">
                                <c:set var="checked">checked</c:set>
                            </c:if>
                            <input type="checkbox" id="datepickerFollowLocale" name="datepickerFollowLocale" ${checked} />
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="enableUserLocale"><fmt:message key="console.setting.general.label.enableUserLocale"/></label>
                            <span class="form-input">
                            <c:set var="checked"></c:set>
                            <c:if test="${settingMap['enableUserLocale'] == 'true'}">
                                <c:set var="checked">checked</c:set>
                            </c:if>
                            <input type="checkbox" id="enableUserLocale" name="enableUserLocale" ${checked} />
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="userLocale"><fmt:message key="console.setting.general.label.userLocale"/></label>
                            <span class="form-input">
                                <input id="userLocale" type="text" name="userLocale" value="<c:out value="${settingMap['userLocale']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="rightToLeft"><fmt:message key="console.setting.general.label.rightToLeft"/></label>
                            <span class="form-input">
                            <c:set var="checked"></c:set>
                            <c:if test="${settingMap['rightToLeft'] == 'true'}">
                                <c:set var="checked">checked</c:set>
                            </c:if>
                            <input type="checkbox" id="rightToLeft" name="rightToLeft" ${checked} />
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="displayNameFormat"><fmt:message key="console.setting.general.label.displayNameFormat"/></label>
                            <span class="form-input">
                                <select id="displayNameFormat" name="displayNameFormat">
                                    <option value="">{<fmt:message key="console.directory.user.common.label.firstName"/>} {<fmt:message key="console.directory.user.common.label.lastName"/>}</option>
                                    <option value="{lastName} {firstName}" <c:if test="${settingMap['displayNameFormat'] eq '{lastName} {firstName}'}">selected</c:if>>{<fmt:message key="console.directory.user.common.label.lastName"/>} {<fmt:message key="console.directory.user.common.label.firstName"/>}</option>
                                    <option value="{firstName}{lastName}" <c:if test="${settingMap['displayNameFormat'] eq '{firstName}{lastName}'}">selected</c:if>>{<fmt:message key="console.directory.user.common.label.firstName"/>}{<fmt:message key="console.directory.user.common.label.lastName"/>}</option>
                                    <option value="{lastName}{firstName}" <c:if test="${settingMap['displayNameFormat'] eq '{lastName}{firstName}'}">selected</c:if>>{<fmt:message key="console.directory.user.common.label.lastName"/>}{<fmt:message key="console.directory.user.common.label.firstName"/>}</option>
                                </select>
                                <br>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> {<fmt:message key="console.directory.user.common.label.firstName"/>} {<fmt:message key="console.directory.user.common.label.lastName"/>}</i>
                            </span>
                        </div>
                    </span>
                </div> 
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="css"><fmt:message key="console.setting.general.label.css"/></label>
                            <span class="form-input">
                                <input id="css" type="text" name="css" value="<c:out value="${settingMap['css']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> ${pageContext.request.contextPath}/css/new.css</i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="customCss"><fmt:message key="console.setting.general.label.customCss"/></label>
                            <span class="form-input">
                                <textarea rows="15" id="customCss" type="text" name="customCss"><c:out value="${settingMap['customCss']}"/></textarea>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="uiSetting">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="disableListRenderHtml"><fmt:message key="console.setting.general.label.disableListRenderHtml"/></label>
                            <span class="form-input">
                            <c:set var="checked"></c:set>
                            <c:if test="${settingMap['disableListRenderHtml'] == 'true'}">
                                <c:set var="checked">checked</c:set>
                            </c:if>
                            <input type="checkbox" id="disableListRenderHtml" name="disableListRenderHtml" ${checked} />
                            </span>
                        </div>
                    </span>
                </div>            
                <div class="main-body-row" data-header="timeSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="deadlineCheckerInterval"><fmt:message key="console.setting.general.label.deadlineCheckerInterval"/></label>
                            <span class="form-input">
                                <input id="deadlineCheckerInterval" type="text" name="deadlineCheckerInterval" value="<c:out value="${settingMap['deadlineCheckerInterval']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> 0</i>
                            </span>
                        </div>
                    </span>
                </div>
                <c:if test="${isNonceSupported}">
                    <div class="main-body-row" data-header="timeSettings">
                        <span class="row-content">
                            <div class="form-row">
                                <label for="extendNonceCacheTime"><fmt:message key="console.setting.general.label.extendNonceCacheTime"/></label>
                                <span class="form-input">
                                    <input id="extendNonceCacheTime" type="number" min="0" max="12" name="extendNonceCacheTime" value="<c:out value="${settingMap['extendNonceCacheTime']}"/>"/>
                                </span>
                            </div>
                        </span>
                    </div>
                </c:if>              
                <c:if test="${!userSecurity.disableHashLogin}">
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="masterLoginUsername"><fmt:message key="console.setting.general.label.masterLoginUsername"/></label>
                            <span class="form-input">
                                <input id="masterLoginUsername" type="text" name="masterLoginUsername" value="<c:out value="${settingMap['masterLoginUsername']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="masterLoginPassword"><fmt:message key="console.setting.general.label.masterLoginPassword"/></label>
                            <span class="form-input">
                                <input id="masterLoginPassword" type="password" name="masterLoginPassword" value="<c:out value="${settingMap['masterLoginPassword']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.masterLoginHash"/></span><span id="masterLoginHash">-</span></i>
                            </span>
                        </div>
                    </span>
                </div>
                </c:if>
                <c:if test="${!isVirtualHostEnabled}">
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="dataFileBasePath"><fmt:message key="console.setting.general.label.dataFileBasePath"/></label>
                            <span class="form-input">
                                <input id="dataFileBasePath" type="text" name="dataFileBasePath" value="<c:out value="${settingMap['dataFileBasePath']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> <%= new java.io.File(SetupManager.getBaseDirectory()).getAbsolutePath() %></i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="designerwebBaseUrl"><fmt:message key="console.setting.general.label.designerwebBaseUrl"/></label>
                            <span class="form-input">
                                <input id="designerwebBaseUrl" type="text" name="designerwebBaseUrl" value="<c:out value="${settingMap['designerwebBaseUrl']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> <%= AppUtil.getDesignerContextPath() %></i>
                            </span>
                        </div>
                    </span>
                </div>
                </c:if>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="tinymceCloudApiKey"><fmt:message key="console.setting.general.label.tinymceCloudApiKey"/></label>
                            <span class="form-input">
                                <input id="tinymceCloudApiKey" type="text" name="tinymceCloudApiKey" value="<c:out value="${settingMap['tinymceCloudApiKey']}"/>"/>
                                <i><fmt:message key="console.setting.general.label.tinymceCloudApiKey.desc"/></i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="tinymceCloudChannelSelect"><fmt:message key="console.setting.general.label.tinymceCloudChannel"/></label>
                            <span class="form-input">
                                <select id="tinymceCloudChannelSelect">
                                    <c:forEach var="tinymceChannel" items="${tinymceChannels}">
                                        <option value="${tinymceChannel}"><fmt:message key="console.setting.general.label.tinymceCloudChannel.version"/> ${tinymceChannel}<c:if test="${tinymceChannel eq tinymceChannelDefault}"> <fmt:message key="console.setting.general.label.tinymceCloudChannel.recommended"/></c:if></option>
                                    </c:forEach>
                                    <option value="_other"><fmt:message key="console.setting.general.label.tinymceCloudChannel.other"/></option>
                                </select>
                                <input id="tinymceCloudChannelOther" type="text" style="display:none; margin-top:10px;"/>
                                <input id="tinymceCloudChannel" type="hidden" name="tinymceCloudChannel" value="<c:out value="${settingMap['tinymceCloudChannel']}"/>"/>
                                <i><fmt:message key="console.setting.general.label.tinymceCloudChannel.desc"/></i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="deleteProcessOnCompletion"><fmt:message key="console.setting.general.label.processCompletionDataHandling"/></label>
                            <span class="form-input">
                                <select id="deleteProcessOnCompletion" name="deleteProcessOnCompletion">
                                    <option value=""><fmt:message key="console.setting.general.label.retainProcessOnCompletion"/></option>
                                    <option value="true" <c:if test="${'true' eq settingMap['deleteProcessOnCompletion']}"> selected</c:if>><fmt:message key="console.setting.general.label.deleteProcessOnCompletion"/></option>
                                    <option value="archive" <c:if test="${'archive' eq settingMap['deleteProcessOnCompletion']}"> selected</c:if>><fmt:message key="console.setting.general.label.archiveProcessOnCompletion"/></option>
                                </select>
                                <jsp:include page="../monitor/archiveStatus.jsp" flush="true"/>
                                <div class="alert alert-warning" style="margin-top:10px;">
                                    <fmt:message key="console.monitoring.archiveProcessData.warn"/>
                                </div>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="mediumWarningLevel"><fmt:message key="console.setting.general.label.mediumWarningLevel"/></label>
                            <span class="form-input">
                                <input id="mediumWarningLevel" type="text" name="mediumWarningLevel" value="<c:out value="${settingMap['mediumWarningLevel']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> 20</i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="criticalWarningLevel"><fmt:message key="console.setting.general.label.criticalWarningLevel"/></label>
                            <span class="form-input">
                                <input id="criticalWarningLevel" type="text" name="criticalWarningLevel" value="<c:out value="${settingMap['criticalWarningLevel']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> 50</i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="fileSizeLimit"><fmt:message key="console.setting.general.label.fileSizeLimit"/></label>
                            <span class="form-input">
                                <input id="fileSizeLimit" type="text" name="fileSizeLimit" value="<c:out value="${settingMap['fileSizeLimit']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> <fmt:message key="console.setting.general.label.noLimit"/></i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="disablePerformanceAnalyzer"><fmt:message key="console.setting.general.label.disablePerformanceAnalyzer"/></label>
                            <span class="form-input">
                            <c:set var="checked"></c:set>
                            <c:if test="${settingMap['disablePerformanceAnalyzer'] == 'true'}">
                                <c:set var="checked">checked</c:set>
                            </c:if>
                            <input type="checkbox" id="disablePerformanceAnalyzer" name="disablePerformanceAnalyzer" ${checked} />
                            </span>
                        </div>
                    </span>
                </div>            
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="performanceAnalyzerThreshold"><fmt:message key="console.setting.general.label.performanceAnalyzerThreshold"/></label>
                            <span class="form-input">
                                <input id="performanceAnalyzerThreshold" type="text" name="performanceAnalyzerThreshold" value="<c:out value="${settingMap['performanceAnalyzerThreshold']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span><span> 100</span></i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="apiAccessSettings">
                    <span class="row-content">
                        <span class="row-title"><fmt:message key="console.setting.general.label.domainWhitelistControl"/></span>
                    </span>
                </div>
                <div class="main-body-row" data-header="apiAccessSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="useDomainFineControl"><fmt:message key="console.setting.general.label.useFineControl"/></label>
                            <span class="form-input">
                            <c:set var="checked"></c:set>
                            <c:if test="${settingMap['useDomainFineControl'] == 'true'}">
                                <c:set var="checked">checked</c:set>
                            </c:if>
                            <input type="checkbox" id="useDomainFineControl" name="useDomainFineControl" ${checked} />
                            </span>
                        </div>
                    </span>
                </div>      
                <div class="main-body-row" data-header="apiAccessSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="jsonpWhitelist"><fmt:message key="console.setting.general.label.jsonpWhitelist"/></label>
                            <span class="form-input">
                                <input id="jsonpWhitelist" type="text" name="jsonpWhitelist" value="<c:out value="${settingMap['jsonpWhitelist']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row whitelistRulesRow" data-header="apiAccessSettings" id="jsonpWhitelistRulesRow">
                    <span class="row-content">
                        <div class="form-row">
                            <div class="api-rules-container">
                                <table class="api-rules" data-target="jsonpWhitelistRules">
                                    <caption>
                                        <span class="api-rules-caption-title"><fmt:message key="console.setting.general.label.rulesCaption"/></span>
                                        <span class="api-rules-caption-hint"><fmt:message key="console.setting.general.label.domainRulesHint"/> <fmt:message key="console.setting.general.label.rulesPatternHint"/></span>
                                    </caption>
                                    <thead>
                                        <tr>
                                            <th class="col-label"><fmt:message key="console.setting.general.label.ruleLabel"/></th>
                                            <th class="col-pattern"><fmt:message key="console.setting.general.label.ruleUrlPattern"/></th>
                                            <th class="col-value"><fmt:message key="console.setting.general.label.ruleAllowedDomain"/></th>
                                            <th class="col-action"></th>
                                        </tr>
                                    </thead>
                                    <tbody>
                                        <tr class="template" style="display:none;">
                                            <td><input type="text" class="rule-label"/></td>
                                            <td><input type="text" class="rule-pattern"/></td>
                                            <td><input type="text" class="rule-value"/></td>
                                            <td class="col-action"><a class="delete" title="<fmt:message key="console.setting.general.label.deleteRule"/>"><i class="fas fa-trash-alt"></i></a></td>
                                        </tr>
                                        <c:forEach items="${domainWhitelistRules}" var="rule">
                                            <tr class="row">
                                                <td><input type="text" class="rule-label" value="<c:out value="${rule[0]}"/>"/></td>
                                                <td><input type="text" class="rule-pattern" value="<c:out value="${rule[1]}"/>"/></td>
                                                <td><input type="text" class="rule-value" value="<c:out value="${rule[2]}"/>"/></td>
                                                <td class="col-action"><a class="delete" title="<fmt:message key="console.setting.general.label.deleteRule"/>"><i class="fas fa-trash-alt"></i></a></td>
                                            </tr>
                                        </c:forEach>
                                    </tbody>
                                </table>
                                <a class="add-rule"><i class="fas fa-plus"></i> <fmt:message key="console.setting.general.label.addRule"/></a>
                            </div>
                            <input type="hidden" name="jsonpWhitelistRules" value="<c:out value="${settingMap['jsonpWhitelistRules']}"/>"/>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="apiAccessSettings">
                    <span class="row-content">
                        <span class="row-title"><fmt:message key="console.setting.general.label.ipWhitelistControl"/></span>
                    </span>
                </div>
                <div class="main-body-row" data-header="apiAccessSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="useIpFineControl"><fmt:message key="console.setting.general.label.useFineControl"/></label>
                            <span class="form-input">
                            <c:set var="checked"></c:set>
                            <c:if test="${settingMap['useIpFineControl'] == 'true'}">
                                <c:set var="checked">checked</c:set>
                            </c:if>
                            <input type="checkbox" id="useIpFineControl" name="useIpFineControl" ${checked} />
                            </span>
                        </div>
                    </span>
                </div>  
                <div class="main-body-row" data-header="apiAccessSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="jsonpIPWhitelist"><fmt:message key="console.setting.general.label.jsonpIPWhitelist"/></label>
                            <span class="form-input">
                                <input id="jsonpIPWhitelist" type="text" name="jsonpIPWhitelist" value="<c:out value="${settingMap['jsonpIPWhitelist']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row whitelistRulesRow" data-header="apiAccessSettings" id="jsonpIPWhitelistRulesRow">
                    <span class="row-content">
                        <div class="form-row">
                            <div class="api-rules-container">
                                <table class="api-rules" data-target="jsonpIPWhitelistRules">
                                    <caption>
                                        <span class="api-rules-caption-title"><fmt:message key="console.setting.general.label.rulesCaption"/></span>
                                        <span class="api-rules-caption-hint"><fmt:message key="console.setting.general.label.ipRulesHint"/> <fmt:message key="console.setting.general.label.rulesPatternHint"/></span>
                                    </caption>
                                    <thead>
                                        <tr>
                                            <th class="col-label"><fmt:message key="console.setting.general.label.ruleLabel"/></th>
                                            <th class="col-pattern"><fmt:message key="console.setting.general.label.ruleUrlPattern"/></th>
                                            <th class="col-value"><fmt:message key="console.setting.general.label.ruleAllowedIp"/></th>
                                            <th class="col-action"></th>
                                        </tr>
                                    </thead>
                                    <tbody>
                                        <tr class="template" style="display:none;">
                                            <td><input type="text" class="rule-label"/></td>
                                            <td><input type="text" class="rule-pattern"/></td>
                                            <td><input type="text" class="rule-value"/></td>
                                            <td class="col-action"><a class="delete" title="<fmt:message key="console.setting.general.label.deleteRule"/>"><i class="fas fa-trash-alt"></i></a></td>
                                        </tr>
                                        <c:forEach items="${ipWhitelistRules}" var="rule">
                                            <tr class="row">
                                                <td><input type="text" class="rule-label" value="<c:out value="${rule[0]}"/>"/></td>
                                                <td><input type="text" class="rule-pattern" value="<c:out value="${rule[1]}"/>"/></td>
                                                <td><input type="text" class="rule-value" value="<c:out value="${rule[2]}"/>"/></td>
                                                <td class="col-action"><a class="delete" title="<fmt:message key="console.setting.general.label.deleteRule"/>"><i class="fas fa-trash-alt"></i></a></td>
                                            </tr>
                                        </c:forEach>
                                    </tbody>
                                </table>
                                <a class="add-rule"><i class="fas fa-plus"></i> <fmt:message key="console.setting.general.label.addRule"/></a>
                            </div>
                            <input type="hidden" name="jsonpIPWhitelistRules" value="<c:out value="${settingMap['jsonpIPWhitelistRules']}"/>"/>
                        </div>
                    </span>
                </div>
                <c:if test="${isEnterprise && !isVirtualHostEnabled}">
                    <div class="main-body-row" data-header="saSettings"> 
                        <span class="row-content">
                            <div class="form-row">
                                <label for="glowrootUrl"><fmt:message key="apm.glowrootUrl"/></label>
                                <span class="form-input">
                                    <input id="glowrootUrl" type="text" name="glowrootUrl" value="<c:out value="${settingMap['glowrootUrl']}"/>"/>
                                    <i><span class="ftl_label"><fmt:message key="console.setting.general.label.default"/></span> http://localhost:4000</i>
                                </span>
                            </div>
                        </span>
                    </div>
                </c:if>   
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="startProcessId"><fmt:message key="console.setting.general.label.startProcessId"/></label>
                            <span class="form-input">
                                <select id="startProcessId" name="startProcessId">
                                    <option value=""><fmt:message key="console.setting.general.label.startProcessId.UUID"/></option>
                                    <option value="processId" <c:if test="${'processId' == settingMap['startProcessId']}"> selected</c:if>><fmt:message key="console.setting.general.label.startProcessId.processId"/></option>
                                </select>
                            </span>
                        </div>
                    </span>
                </div> 
                <div class="main-body-row" data-header="saSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="environmentName"><fmt:message key="console.setting.general.label.environmentName"/></label>
                            <span class="form-input">
                                <input id="environmentName" type="text" name="environmentName" value="<c:out value="${settingMap['environmentName']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>                
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpHost"><fmt:message key="console.setting.general.label.smtpHost"/></label>
                            <span class="form-input">
                                <input id="smtpHost" type="text" name="smtpHost" value="<c:out value="${settingMap['smtpHost']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpPort"><fmt:message key="console.setting.general.label.smtpPort"/></label>
                            <span class="form-input">
                                <input id="smtpPort" type="text" name="smtpPort" value="<c:out value="${settingMap['smtpPort']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpSecurity"><fmt:message key="console.setting.general.label.smtpSecurity"/></label>
                            <span class="form-input">
                                <select id="smtpSecurity" name="smtpSecurity">
                                    <option value=""></option>
                                    <option value="TLS" <c:if test="${'TLS' == settingMap['smtpSecurity']}"> selected</c:if>><fmt:message key="console.setting.general.label.smtpSecurity.TLS"/></option>
                                    <option value="SSL" <c:if test="${'SSL' == settingMap['smtpSecurity']}"> selected</c:if>><fmt:message key="console.setting.general.label.smtpSecurity.SSL"/></option>
                                </select>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpUsername"><fmt:message key="console.setting.general.label.smtpUsername"/></label>
                            <span class="form-input">
                                <input id="smtpUsername" type="text" name="smtpUsername" value="<c:out value="${settingMap['smtpUsername']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpPassword"><fmt:message key="console.setting.general.label.smtpPassword"/></label>
                            <span class="form-input">
                                <input id="smtpPassword" type="password" name="smtpPassword" value="<c:out value="${settingMap['smtpPassword']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpEmail"><fmt:message key="console.setting.general.label.smtpEmail"/></label>
                            <span class="form-input">
                                <input id="smtpEmail" type="text" name="smtpEmail" value="<c:out value="${settingMap['smtpEmail']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpP12"><fmt:message key="app.emailtool.digitalSignature"/> <fmt:message key="app.emailtool.p12path"/></label>
                            <span class="form-input">
                                <input id="smtpP12" type="text" name="smtpP12" value="<c:out value="${settingMap['smtpP12']}"/>"/>
                                <i><span class="ftl_label"><fmt:message key="app.emailtool.p12path.desc"/></span></i>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpStorepass"><fmt:message key="app.emailtool.digitalSignature"/> <fmt:message key="app.emailtool.storepass"/></label>
                            <span class="form-input">
                                <input id="smtpStorepass" type="password" name="smtpStorepass" value="<c:out value="${settingMap['smtpStorepass']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="smtpIssuerAlias"><fmt:message key="app.emailtool.digitalSignature"/> <fmt:message key="app.emailtool.issuerAlias"/></label>
                            <span class="form-input">
                                <input id="smtpIssuerAlias" type="text" name="smtpIssuerAlias" value="<c:out value="${settingMap['smtpIssuerAlias']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="retryCount"><fmt:message key="app.emailtool.error"/> <fmt:message key="app.emailtool.retryCount"/></label>
                            <span class="form-input">
                                <input id="retryCount" type="number" size="50" name="retryCount" value="<c:out value="${settingMap['retryCount']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
                <div class="main-body-row" data-header="smtpSettings">
                    <span class="row-content">
                        <div class="form-row">
                            <label for="retryInterval"><fmt:message key="app.emailtool.error"/> <fmt:message key="app.emailtool.retryInterval"/></label>
                            <span class="form-input">
                                <input id="retryInterval" type="number" size="50" name="retryInterval" value="<c:out value="${settingMap['retryInterval']}"/>"/>
                            </span>
                        </div>
                    </span>
                </div>
            </div>
            <div class="form-buttons">

                <button class="form-button console-primary" type="submit"><ui:msgEscHTML key="general.method.label.submit"/></button>
            </div>
            </form>
        </div>
    </div>
</div>

<script>
    function getLoginHash(username, password) {
        var callback = {
            success : function(o) {
                try {
                    var o = JSON.parse(o);
                    $('#masterLoginHash').text(o.hash);
                } catch (e) {
                    console.error("Encountered an error in the request: ", e);
                }
            }
        }
        var params = "username=" + username + "&password=" + password;
        ConnectionManager.post('${pageContext.request.contextPath}/web/console/setting/general/loginHash', callback, params);
    }
    $(document).ready(function() {
        // class toggle (not show/hide) so the tab switching logic's .show() cannot re-display the rules row
        $("#useDomainFineControl, #useIpFineControl").on("change", function(){
            $(this).closest(".main-body-row")
                   .nextAll(".whitelistRulesRow").first()
                   .toggleClass("fine-control-hidden", !$(this).is(":checked"));
            $(this).closest(".main-body-row").next().find("input[type='text']").attr('disabled', $(this).is(":checked"));
        }).trigger("change");

        $("table.api-rules").on("click", "a.delete", function(){ $(this).closest("tr").remove(); return false; });
        $("a.add-rule").on("click", function(){
            var table = $(this).closest(".form-row").find("table.api-rules");
            var template = $(table).find("tr.template").html();
            var row = $("<tr class=\"row\">"+template+"</tr>");
            $(table).find("tbody").append(row);
            $(row).find(".rule-label").trigger("focus");
            return false;
        });

        //masterLoginHash
        var loginHashDeliminator = '<%= org.joget.directory.model.User.LOGIN_HASH_DELIMINATOR %>';
        if($('#masterLoginPassword').val() != '' && $('#masterLoginUsername').val() != ''){
            getLoginHash($('#masterLoginUsername').val(), $('#masterLoginPassword').val());
        }
        $('#masterLoginUsername, #masterLoginPassword').keyup(function(){
            if($('#masterLoginPassword').val() != '' && $('#masterLoginUsername').val() != ''){
                getLoginHash($('#masterLoginUsername').val(), $('#masterLoginPassword').val());
            }else{
                $('#masterLoginHash').text("-");
            }
        });
        <c:if test="${param.landingPageError eq 'true'}">
        // the other settings were saved, but the not-saved message replaces the saved toast
        localStorage.removeItem('showFormSavedMessage');
        UI.alert('<ui:msgEscJS key="console.setting.general.error.landingPageNotSaved"/>', {icon: "error"});
        </c:if>
        const savedMessage = localStorage.getItem('showFormSavedMessage');
        if (savedMessage) {
            UI.showConsoleToast(0, '<fmt:message key="general.label.savedMessage"/>', "fas fa-check-circle", 2000, $("div#main"));
            localStorage.removeItem('showFormSavedMessage');
        }

        // Override the form submission to validate the SMTP email
        $("#generalSettings").submit(function(event) {
            event.preventDefault(); // Prevent default form submission
            if (isSelfRedirectingLandingPage($('#defaultLandingPage').val(), window.location.hostname)) {
                // also keep the footer's form.blockui handler from blocking the page, since nothing is submitted
                event.stopPropagation();
                var landingPageHeader = $('#defaultLandingPage').closest('.main-body-row').attr('data-header');
                $("div.main-body-content-subheader[id='" + landingPageHeader + "']").click();
                UI.alert('<ui:msgEscJS key="console.setting.general.error.landingPageLoop"/>', {icon: "error"});
                UI.unblockUI();
                $('#defaultLandingPage').focus();
                return;
            }
            serializeRules();
            validateSMTPEmail();
            localStorage.setItem('showFormSavedMessage', 'true');
            localStorage.setItem('lastOpenedTab', $(".main-body-content-subheader.selected").attr('id'));
        });

        let elementsAfterFirstHeader = $('.main-body-content-subheader').eq(0).nextUntil('#header-container');
        //Insert the elements after the header-container
        elementsAfterFirstHeader.attr('data-header', 'system');
        elementsAfterFirstHeader.prependTo('div#content');
        //Insert the settings header to the header-container
        $('.main-body-content-subheader').eq(0).attr('id', 'system');
        $('.main-body-content-subheader').eq(0).prependTo('#header-container');

        //Header select logic
        $("div.main-body-content-subheader").off('click').on('click', function(){
            if ($(this).hasClass('selected')){
                return;
            }
            var headerId;
            //Remove current selected if exists
            const currentSelected = $('body').find("div.main-body-content-subheader.selected");
            if (currentSelected.length > 0){
                $(currentSelected).removeClass('selected');
                headerId = $(currentSelected).attr('id');
                $("div.main-body-row[data-header='"+ headerId +"']").hide();
            }

            headerId = $(this).attr('id');
            $(this).addClass('selected');
            $("div.main-body-row[data-header='"+ headerId +"']").show();
            $("div.main-body-row[data-header='"+ headerId +"']").last().css({'border': 'none'});
        })
        //Initialize the first subsection
        //Initialize the first subsection
        const lastOpenedTab = localStorage.getItem('lastOpenedTab');
        if (lastOpenedTab) {
            $("div.main-body-content-subheader" + "#" + lastOpenedTab).click();   
            localStorage.removeItem('lastOpenedTab');
        } else {
            $('.main-body-content-subheader').eq(0).click();
        }

        $("body").off('input', '#search-bar input').on('input', '#search-bar input', function(){
                var thisObj = this;
                const filteredResults = $(".main-body-row").filter(function(){
                    return $(this).find('label').text().toLowerCase().includes($(thisObj).val().toLowerCase());
                })
                if(filteredResults && $(thisObj).val() !== ''){
                    $("#search-results").empty();
                    filteredResults.each(function(){
                        let resultText = $(this).find('label').text();
                        let regex = new RegExp($(thisObj).val(), 'gi'); 

                        resultText = resultText.replace(regex, function(match) {
                            return `<span class="highlight">`+match+`</span>`;
                        });

                        $("#search-results").append(`<div class="result-item" data-header="`+ $(this).attr('data-header') +`"">`+ resultText +`</div>`);
                    })
                    $("#search-results").show();
                }else if ($(thisObj).val() === '') {
                    $("#search-results").hide();
                }
        })
        $("body").off('click', '#search-bar .result-item').on('click', '#search-bar .result-item', function(){
            const headerId = $(this).attr('data-header'); 
            const labelText = $(this).text(); 

            $("body").find('.main-body-content-subheader[id=' + headerId + ']').click();
            setTimeout(function() {
                const position = $("body").find('label:contains("' + labelText + '")').offset();
                
                if (position) {
                    const offsetMiddle = position.top - ($(window).height() / 2) + ($("body").find('label:contains("' + labelText + '")').outerHeight() / 2);

                    $('html, body').animate({
                        scrollTop: offsetMiddle
                    }, 500);
                }

                let element = $("body").find('label:contains("' + labelText + '")').parent();

                element.addClass("highlight");

                setTimeout(function() {
                    element.removeClass("highlight")
                }, 3000);

            }, 100);
        })
        $(this).on('click', function(event){
            if (event.target !== $("#search-bar") && $("#search-bar").has(event.target).length === 0){
                $("#search-bar").removeClass('active');
                $("#search-bar").find('#search-results').hide();
                $("#search-bar").find('input').val('');
            }
        })
    });

    // writes each rules grid into its hidden input as CSV, one "label,urlPattern,allowedValues" line per rule
    function serializeRules() {
        $("table.api-rules").each(function() {
            var lines = [];
            $(this).find("tr.row").each(function() {
                var pattern = ($(this).find(".rule-pattern").val() || "").trim();
                var value = ($(this).find(".rule-value").val() || "").trim();
                if (pattern !== "" && value !== "") {
                    lines.push([$(this).find(".rule-label").val(), pattern, value].map(toCsvField).join(","));
                }
            });
            $('input[name="' + $(this).data("target") + '"]').val(lines.join("\n"));
        });
    }

    // quotes a CSV field that contains a comma or a double quote
    function toCsvField(value) {
        value = (value || "").replace(/[\r\n]+/g, " ").trim();
        return /[",]/.test(value) ? '"' + value.replace(/"/g, '""') + '"' : value;
    }

    // mirrors LandingPageResolver on the server, which stays authoritative
    function isSelfRedirectingLandingPage(value, hostname) {
        if (value === undefined || value === null) {
            return false;
        }
        // trim like Java's String.trim(), which keeps a no-break space
        var v = value.replace(/^[\x00-\x20]+|[\x00-\x20]+$/g, '');
        if (v === '') {
            return false;
        }
        var hash = v.indexOf('#');
        if (hash >= 0) {
            v = v.substring(0, hash);
        }
        var query = v.indexOf('?');
        if (query >= 0) {
            v = v.substring(0, query);
        }

        var stripBrackets = function(host) {
            return host.replace(/^\[/, '').replace(/\]$/, '');
        };
        var normalize = function(path) {
            try {
                path = decodeURIComponent(path);
            } catch (e) {
                // malformed escape: compare the path as written
            }
            path = path.replace(/\\/g, '/').replace(/;[^\/]*/g, '').replace(/\/{2,}/g, '/');
            var segments = [];
            var parts = path.split('/');
            for (var i = 0; i < parts.length; i++) {
                if (parts[i] === '' || parts[i] === '.') {
                    continue;
                }
                if (parts[i] === '..') {
                    segments.pop();
                } else {
                    segments.push(parts[i]);
                }
            }
            return '/' + segments.join('/');
        };

        var ctx = '${pageContext.request.contextPath}';
        var p;
        var scheme = /^[A-Za-z][A-Za-z0-9+.-]*:/.exec(v);
        if (scheme) {
            var rest = v.substring(scheme[0].length);
            if (rest.indexOf('//') !== 0) {
                return false;
            }
            rest = rest.substring(2);
            var end = rest.search(/[\/\\]/);
            if (end < 0) {
                end = rest.length;
            }
            // only a full URL to this server's host can lead back here; the port is ignored
            var host = rest.substring(0, end);
            host = host.substring(host.lastIndexOf('@') + 1);
            if (host.charAt(0) === '[') {
                var close = host.indexOf(']');
                if (close >= 0) {
                    host = host.substring(0, close + 1);
                }
            } else {
                var colon = host.indexOf(':');
                if (colon >= 0) {
                    host = host.substring(0, colon);
                }
            }
            if (!hostname || stripBrackets(host).toLowerCase() !== stripBrackets(hostname).toLowerCase()) {
                return false;
            }
            p = end < rest.length ? rest.substring(end) : '/';
        } else if (v.charAt(0) === '/') {
            p = ctx + v;
        } else {
            p = ctx + '/web/' + v;
        }

        p = normalize(p);
        ctx = normalize(ctx).replace(/\/+$/, '');
        if (ctx !== '') {
            if (p === ctx) {
                p = '';
            } else if (p.indexOf(ctx + '/') === 0) {
                p = p.substring(ctx.length);
            } else {
                return false;
            }
        }
        p = p.replace(/\/+$/, '');
        return $.inArray(p, ['', '/index.jsp', '/web', '/web/index', '/web/home']) >= 0;
    }

    function validateSMTPEmail() {
        var valid = true;
        var originalAppId = UI.userview_app_id;
        
        // Call the validateEmail function from ui.js
        UI.validateEmail('#smtpEmail', false, function(isValid) {
            if (!isValid) {
                try {
                    if (UI.userview_app_id === '') {
                        UI.userview_app_id = 'appcenter';
                    }
                    
                    UI.loadMsg(['app.edm.message.invalidEmailFormat'], function(messages) {
                        UI.alert(messages['app.edm.message.invalidEmailFormat'], {icon: "error"});
                    });  
                    valid = false;
                    UI.unblockUI();
                    
                } finally {
                    UI.userview_app_id = originalAppId;
                }
            }

            // Submit the form if everything is valid
            if (valid) {
                $("#generalSettings").off('submit').submit(); // Re-enable form submission and submit
            }
        });
    }
</script>

<script>
    //TinyMCE Cloud version, the dropdown and the "other" textbox both feed one hidden field
    $(function() {
        var $select = $("#tinymceCloudChannelSelect");
        var $other = $("#tinymceCloudChannelOther");
        var $hidden = $("#tinymceCloudChannel");

        var sync = function() {
            if ($select.val() === "_other") {
                $other.css("display", "block");
                $hidden.val($other.val());
            } else {
                $other.css("display", "none");
                $hidden.val($select.val());
            }
        };

        var saved = $hidden.val();
        var isKnown = false;
        $select.find("option").each(function() {
            if (this.value === saved) {
                isKnown = true;
            }
        });

        if (saved === "") {
            $select.val("${tinymceChannelDefault}");
        } else if (isKnown) {
            $select.val(saved);
        } else {
            $select.val("_other");
            $other.val(saved);
        }

        $select.on("change", sync);
        $other.on("keyup change", sync);
        sync();
    });
</script>

<script>
    Template.init("", "#nav-setting-general");
</script>

<commons:footer />
