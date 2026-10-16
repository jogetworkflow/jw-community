<#if includeMetaData>
    <div class="form-cell" ${elementMetaData!}>
        <#if element.properties.hidden! != 'true'>
            <label class="label">${element.properties.label}</label>
            <div class="form-cell-value"><span>@@form.idgeneratorfield.auto@@</span></div>
        </#if>
    </div>
<#else>
    <#if element.properties.hidden! == 'true'>
        <#if value?? ><input id="${elementParamName!}" name="${elementParamName!}" type="hidden" value="${value!?html}" /></#if>
    <#else>
        <div class="form-cell" ${elementMetaData!}>
            <label field-tooltip="${elementParamName!}" class="label">${element.properties.label}</label>
            <div class="form-cell-value"><span>${value!?html}<#if !value?? || value == ''>@@form.idgeneratorfield.auto@@</#if></span></div>
            <#if value?? ><input id="${elementParamName!}" name="${elementParamName!}" type="hidden" value="${value!?html}" /></#if>
        </div>
    </#if>
</#if>
