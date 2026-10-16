(function($){
    $.fn.extend({
        numberFormatting : function(o){
            var formatValue = function(element, o) {
                var value = $(element).val();
                if (value !== "") {
                    var formatted = FormUtil.numberFormat(value, o);
                    $(element).val(formatted);

                    if ($(element).parent().find(".form-cell-value, .subform-cell-value").length > 0) {
                        $(element).parent().find(".form-cell-value > span, .subform-cell-value > span").text(formatted);
                        $(element).closest(".grid").trigger("change");
                    } else {
                        $(element).trigger("change");
                    }
                }
            };

            this.each(function(){
                var element = $(this);

                $(element).off(".numberFormatting");
                $(element).data('numberFormattingBound', true);

                formatValue(element, o);
                $(element).on("focusout.numberFormatting", function() {
                    formatValue(element, o);
                });
                $(element).on("keypress.numberFormatting", function(e) {
                    if (e.which === 13) {
                        formatValue(element, o);
                    }
                });

                var descriptor = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value');
                var formatting = false;

                // Define value directly on this input, overriding the inherited
                // accessor so programmatic assignments can be detected immediately.
                Object.defineProperty(element[0], 'value', {
                    configurable: true,
                    get: function() {
                        // Preserve the native behavior when the value is read.
                        return descriptor.get.call(this);
                    },
                    set: function(newValue) {
                        var oldValue = this.value;
                        // Apply the new value using the browser's native setter.
                        descriptor.set.call(this, newValue);
                        
                        // formatValue() writes back through this same setter; without a
                        // re-entrancy guard each assignment fires "change" twice.
                        if (formatting || oldValue === newValue) { return; }
                        if (document.activeElement === this) { return; }   

                        formatting = true;
                        try {
                            onProgrammaticChange(this, oldValue, newValue);
                        } finally {
                            formatting = false;
                        }
                    }
                });

                // Custom callback function
                function onProgrammaticChange(element, oldVal, newVal) {
                    formatValue(element, o);
                }
            });
        }
    });
})(jQuery);