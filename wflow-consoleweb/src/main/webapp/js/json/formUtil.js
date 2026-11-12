FormUtil = {
    controlFields : [],
    getValue : function(fieldId, element){
        var value = "";
        var field = FormUtil.getField(fieldId, element);
        if ($(field).length > 0) {
            if ($(field).attr("type") == "checkbox" || $(field).attr("type") == "radio") {
                field = $(field).filter(":checked");
            } else if ($(field).is("select")) {
                field = $(field).find("option:selected");
            }
            
            value = $(field).val();
        }
        return value;
    },
    
    getValues : function(fieldId, element){
        var values = new Array();
        
        if (fieldId.indexOf(".") > 0) { // grid cell values
            values = FormUtil.getGridCellValues(fieldId, element);
        } else {
            var field = FormUtil.getField(fieldId, element);
            if ($(field).length > 0) {
                if ($(field).attr("type") == "checkbox" || $(field).attr("type") == "radio") {
                    field = $(field).filter(":checked");
                } else if ($(field).is("select")) {
                    field = $(field).find("option:selected");
                }

                $(field).each(function() {
                    values.push($(this).val());
                });
            }
        }
        return values;
    },
    
    getField : function(fieldId, element){
        if (element === undefined || $(element).length === 0) {
            element = $(document.body);
        }
        var field = $(element).find("[name="+fieldId+"]:not(form)");
        if ($(field).length == 0) {
            field = $(element).find("[name$=_"+fieldId+"]:not(form)");
        }
        
        //check if the field is in deeper subform and the subform is hidden, remove it
        if ($(field).length > 0) {
            field = $(field).filter(function(index, f) {
                var parent = $(f).closest(".subform-section, .form-section").parent();
                if (parent[0] !== element[0] && $(parent).closest('.section-visibility-hidden').length > 0) {
                    return false;
                }
                return true;
            });
        }
        
        //to prevent return field with similar name, get the field with shorter name (Field in the subform)
        if ($(field).length > 1) {
            var fieldname;
            $(field).each(function(){
                if (fieldname === undefined) {
                    fieldname = $(this).attr("name");
                }
                if ($(this).attr("name").length < fieldname.length) {
                    fieldname = $(this).attr("name");
                }
                field = $("[name="+fieldname+"]:not(form)");
            });
        }
        
        //filter those in hidden section, this should be after the field is found
        field = $(field).filter(':parents(.section-visibility-hidden)');
        
        return field;
    },
    
    getGridCells : function(cellFieldId, element){
        var fieldId = cellFieldId.split(".")[0];
        var cells = null;
        
        var field = FormUtil.getField(fieldId, element);
        var gridDataObject = field.data("gridDataObject");
        if (gridDataObject !== null && gridDataObject !== undefined) {
            var cellId = cellFieldId.split(".")[1];
            
            //build dummy hidden fields for plugins using this method
            cells = new Array();
            for (var i in gridDataObject) {
                var value = gridDataObject[i][cellId];
                var temp = $("<input type='hidden'/>").val(value);
                cells.push(temp);
            }
        } else {
            cellFieldId = cellFieldId.replace(/\./g, '_');
            cells = $(field).find("[name=" + cellFieldId + "], [name$=_" + cellFieldId + "]");
            //filter those in template 
            cells = $(cells).filter(':parents(.grid-row-template)');
        }
        return cells;
    },
    
    getGridCellValues : function (cellFieldId, element) {
        var fieldId = cellFieldId.split(".")[0];
        var values = new Array();
        
        var field = FormUtil.getField(fieldId, element);
        
        var gridDataObject = field.data("gridDataObject");
        if (gridDataObject !== null && gridDataObject !== undefined) {
            var cellId = cellFieldId.split(".")[1];

            for (var i in gridDataObject) {
                var value = gridDataObject[i][cellId];
                values.push(value !== undefined ? value : "");
            }
        } else {
            //each grid-row must contribute exactly one entry, even when the cell has no value,
            //so that the returned array stays index-aligned with FormUtil.getGridCells() and the actual rows
            field.find("tr.grid-row").each(function() {
                var value = "";
                if ($(this).find("textarea[id$=_jsonrow]").length > 0) {
                    var cellId = cellFieldId.split(".")[1];

                    //get json data from hidden textarea
                    var data = $(this).find("textarea[id$=_jsonrow]").val();
                    var dataObj = $.parseJSON(data);

                    if (dataObj[cellId] !== undefined) {
                        value = dataObj[cellId];
                    }
                } else {
                    var cellId = cellFieldId.replace(/\./g, '_');
                    var cell = $(this).find("[name=" + cellId + "], [name$=_" + cellId + "]");
                    if (cell.length > 0) {
                        value = cell.text();
                    }
                }
                values.push(value);
            });
        }
        
        return values;
    },
    
    setControlField : function(fieldId, selector) {
        if (selector !== undefined) {
            $(selector).addClass("control-field");
        } else {
            $("[name='"+fieldId+"']:not(form)").addClass("control-field");
        }
        if (FormUtil.controlFields.indexOf(fieldId) === -1) {
            FormUtil.controlFields.push(fieldId);
        }
    },
    
    isControlField : function(fieldId, field) {
        if (FormUtil.controlFields.indexOf(fieldId) !== -1 || $(field).hasClass("control-field")) {
            return true;
        } else {
            //handle for subform
            for (var i = 0; i < FormUtil.controlFields.length; i++) {
                if (FormUtil.controlFields[i].indexOf("_") === 0 && (fieldId.length >= FormUtil.controlFields[i].length && fieldId.substring(fieldId.length - FormUtil.controlFields[i].length) === FormUtil.controlFields[i])) {
                    return true;
                }
            }
            return false;
        }
    },
    
    getFieldsAsUrlQueryString : function(fields, element) {
        var queryString = "";
        
        if (fields !== undefined) {
            $.each(fields, function(i, v){
                var values = [];
                
                if (v['field'] !== "") {
                    values = FormUtil.getValues(v['field'], element);
                }
                
                if (values.length === 0 && v['defaultValue'] !== "") {
                    values = [v['defaultValue']];
                }
                
                if (values.length === 0) {
                    values = [""];
                }
                
                for (var j in values) {
                    queryString += encodeURIComponent(v['param']) + "=" + encodeURIComponent(values[j]) + "&";
                }
            });
            
            if (queryString !== "") {
                queryString = queryString.substring(0, queryString.length-1);
            }
        }
        
        return queryString;
    },
    
    numberFormat: function(value, options) {
        var numOfDecimal = parseInt(options.numOfDecimal);
        var decimalSeparator = ".";
        var regexDecimalSeparator = "\\\.";
        var thousandSeparator = ",";
        var regexThousandSeparator = ",";
        if (options.format.toUpperCase() === "EURO") {
            decimalSeparator = ",";
            regexDecimalSeparator = ",";
            thousandSeparator = ".";
            regexThousandSeparator = "\\\.";
        }
        var number = value.replace(/\s/g, "");
        number = number.replace(new RegExp(regexThousandSeparator,'g'), '');
        number = number.replace(new RegExp(regexDecimalSeparator,'g'), '.');
        
        if (options.prefix !== "") {
            number = number.replace(options.prefix, "");
        }
        if (options.postfix !== "") {
            number = number.replace(options.postfix, "");
        }
        var exponent = "";
        if (!isFinite(number)) {
            number = 0;
        }
        number = BigNumber(number);

        // Separate the sign from the number
        var sign = number.isLessThan(0) ? "-" : "";
        number = (number.isGreaterThan(0) ? number : number.multipliedBy(-1));

        if (number.isFinite()) {
            if (numOfDecimal !== null) {
                number = number.toFixed(numOfDecimal);
            } else {
                number = number.toFixed(0);
            }
        }

        // Initialize the format to use
        var fmt = {
            decimalSeparator: decimalSeparator,
            groupSeparator: (options.useThousandSeparator.toUpperCase() === "TRUE") ? thousandSeparator : "",
            groupSize: 3
        }
        
        // Format the number to the desired format
        number = BigNumber(number).toFormat(numOfDecimal ? numOfDecimal : 0, fmt);

        var resultString = "";
        if (sign !== "") {
            resultString += sign;
        }
        if (options.prefix !== "") {
            resultString += options.prefix + ' ';
        }
        resultString += number;
        if (exponent !== "") {
            resultString += ' ' + exponent;
        }
        if (options.postfix !== "") {
            resultString += ' ' + options.postfix;
        }
        return resultString;
    },
    
    populateTooltip : function(tooltips) {
        if (tooltips !== undefined && tooltips !== null) {
            $.each(tooltips, function(key, tooltip) {
                var label = null;
                var key = key.substring(8);
                var selector = key.replace(".", "_");
                var subselector = key.substring(key.indexOf(".") + 1);

                // Try exact match first
                if ($("label[field-tooltip='" + selector + "']").length > 0) {
                    label = $("label[field-tooltip='" + selector + "']");
                } else if ($("form#"+ key.substring(0, key.indexOf(".")) +" .form-cell label[field-tooltip='" + subselector + "']").length > 0) {
                    label = $("form#"+ key.substring(0, key.indexOf(".")) +" .form-cell label[field-tooltip='" + subselector + "']");
                } else if ($("form#"+ key.substring(0, key.indexOf(".")) +" [name='" + subselector + "']").length > 0) {
                    label = $("form#"+ key.substring(0, key.indexOf(".")) +" [name='" + subselector + "']").closest(".form-cell").find("label.label");
                } else if ($("[name='" + selector + "']:not(form)").length > 0) {
                    label = $("[name='" + selector + "']:not(form)").closest(".subform-cell").find("label.label");
                } //try postfix match
                else if ($("label[field-tooltip$='_" + selector + "']").length > 0) { 
                    label = $("label[field-tooltip$='_" + selector + "']");
                } else if ($("[name$='_" + selector + "']:not(form)").length > 0) {
                    label = $("[name$='_" + selector + "']:not(form)").closest(".subform-cell").find("label.label");
                } 
                
                if (label !== null && label.find("i.tooltipstered").length === 0) {
                    $(label).append(" <i class=\"fieldtooltip fa fas fa-info-circle\"></i>");
                    $(label).find("i").tooltipster({
                        content: $("<div>" + tooltip + "</div>"),
                        side: 'right',
                        interactive: true
                    });
                }
            });
        }
    },

    /**
     * Moves shared stylesheets rendered by an element template to the head.
     *
     * An element template renders its shared assets only once per request, so the only
     * copy on the page sits inside the markup of the first element of that type. A link
     * or style node stops applying its rules the moment it is detached from the document,
     * so removing that element (e.g. deleting the first row of a subform repeater) leaves
     * every other element of the same type unstyled. Moving the node to the head keeps the
     * styles alive regardless of what happens to the element that rendered them.
     *
     * Call it from within the shared assets block, after the nodes are rendered. Every node
     * must carry a unique id, so that a copy rendered by a later request (an ajax added row
     * renders the block again) is discarded instead of piling up in the head.
     *
     * @param selector Selector of the nodes to move, e.g. "#form-fileupload-dropzone-css"
     */
    moveSharedAssetsToHead : function(selector) {
        //querySelectorAll, not jQuery: a lone "#id" selector takes jQuery's getElementById
        //fast path and returns just the first match, which hides the redundant copies
        document.querySelectorAll(selector).forEach(function(node) {
            if (node.parentNode === document.head) {
                return; //already moved by an earlier element on the page
            }
            if (node.id !== "" && document.head.querySelector("[id='" + node.id + "']") !== null) {
                node.remove(); //a copy is already in the head, this one is redundant
            } else {
                document.head.appendChild(node);
            }
        });
    }
}

//filter parents
jQuery.expr[':'].parents = function(a,i,m){
    return jQuery(a).parents(m[3]).length < 1;
};