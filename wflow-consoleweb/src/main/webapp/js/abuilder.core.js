AppBuilder = {
    
    /*
     * Intialize the builder, called from CustomBuilder.initBuilder
     */
    initBuilder: function (callback) {
        var self = AppBuilder;
        
        $("#design-btn").attr("title", get_cbuilder_msg('abuilder.builders')).find("span").text(get_cbuilder_msg('abuilder.builders'));
        $("#design-btn").after('<a class="btn btn-light" title="'+self.msg('versions')+'" id="versions-btn" type="button" data-bs-toggle="button" aria-pressed="false" data-cbuilder-view="versions" href="'+CustomBuilder.contextPath+'/web/console/app/'+CustomBuilder.appId+'/versioning" data-cbuilder-action="switchView" data-hide-tool=""><i class="la la-list-ol"></i> <span>'+self.msg('versions')+'</span></a>');
        
        $("#save-btn").parent().after('<div class="btn-group me-1 float-end" style="margin-top:-16px;" role="group"><button class="btn btn-secondary btn-icon" title="'+self.msg('export')+'" id="export-btn" data-cbuilder-action="exportApp"><i class="las la-file-export"></i> <span>'+self.msg('export')+'</span></button></div>');
        
        $('#save-btn').hide();
        $('#save-btn').after(' <button class="btn btn-secondary btn-icon" style="display:none;" title="'+self.msg('unpublish')+'" id="unpublish-btn" data-cbuilder-action="unpublishApp"><i class="las la-cloud-download-alt"></i> <span>'+self.msg('unpublish')+'</span></button>\
            <button class="btn btn-primary btn-icon" style="display:none;" title="'+self.msg('publish')+'" id="publish-btn" data-cbuilder-action="publishApp"><i class="las la-cloud-upload-alt"></i> <span>'+self.msg('publish')+'</span></button>');
        
        var appInfo = self.msg('appInfo');
        if (appInfo !== "") {
            $("#builderToolbar").append('<span id="app-info">'+appInfo+'</div>');
        }
        
        $("#builder_canvas").off("click", " li.item a.item-link");
        $("#builder_canvas").on("click", " li.item a.item-link", function(){
            CustomBuilder.ajaxRenderBuilder($(this).attr("href"));
            return false;
        });
        $("#builder_canvas").off("click", " li.item a.delete");
        $("#builder_canvas").on("click", " li.item a.delete", function(){
            HelpGuide.hide();
            
            AppBuilder.deleteItem($(this).closest(".item"));
            return false;
        });
        $("#builder_canvas").off("mouseenter", " li.item a.delete")
        .on("mouseenter", " li.item a.delete", function(){
            $(this).closest("li.item").addClass("delete-highlight");
        })
        .off("mouseleave", " li.item a.delete")
        .on("mouseleave", " li.item a.delete", function(){
            $(this).closest("li.item").removeClass("delete-highlight");
        });
        $("#builder_canvas").off("click", " li.item a.launch");
        $("#builder_canvas").on("click", " li.item a.launch", function(){
            if (!$(this).hasClass("disabled")) {
                window.open(CustomBuilder.contextPath+'/web/userview/'+CustomBuilder.appId+'/'+$(this).closest(".item").attr("data-id"));
            }
            return false;
        });
        $("#builder_canvas").off("click", " li.item a.runprocess");
        $("#builder_canvas").on("click", " li.item a.runprocess", function(){
            HelpGuide.hide();
            
            if (!$(this).hasClass("disabled")) {
                var url = CustomBuilder.contextPath + '/web/client/app' + CustomBuilder.appPath + '/process/' + $(this).closest(".item").attr("data-id");
                if ($('body').attr('builder-theme') === undefined){
                    url += "?__a_="+CustomBuilder.appId+"&__u_=_builder_classic_mode";
                }
                if ($('body').attr('builder-theme') === "light") {
                    url += "?__a_="+CustomBuilder.appId+"&__u_=_builder_light_mode";
                }
                //dark mode
                if ($('body').attr('builder-theme') === "dark") {
                    url += "?__a_="+CustomBuilder.appId+"&__u_=_builder_dark_mode";
                }
                JPopup.show("runProcessDialog", url, {}, "");
            }
            return false;
        });
        $("#builder_canvas").off("click", ".addnew");
        $("#builder_canvas").on("click", ".addnew", function(e){
            //let the browser open the link in a new tab/window
            if (e.ctrlKey || e.metaKey || e.shiftKey || e.which > 1) {
                e.stopPropagation();
                return;
            }
            HelpGuide.hide();
            
            var type = $(this).data("builder-type");
            if (type === "process") {
                if ($(this).closest(".builder-process").find("li.item").length > 0) {
                    localStorage.setItem("addNewProcess", true);
                }
                CustomBuilder.ajaxRenderBuilder(CustomBuilder.contextPath + '/web/console/app' + CustomBuilder.appPath + '/process/builder');
            } else {
                var url = CustomBuilder.contextPath + '/web/console/app' + CustomBuilder.appPath + '/';
                if (type === "form" || type === "datalist" || type === "userview") {
                    url += type + '/create?builderMode=true';
                } else {
                    url += "cbuilder/" + type + "/create?builderMode=false";
                }
                JPopup.show("navCreateNewDialog", url, {}, "");
            }
            return false;
        });
        
        AppBuilder.view = getUrlParam('view');
        AppBuilder.addNew = decodeURIComponent(getUrlParam('addNew'));
        
        CustomBuilder.cachedAjax({
            type: "POST",
            url: CustomBuilder.contextPath + '/web/json/console/app'+CustomBuilder.appPath+'/builders/overviewTools',
            dataType : "json",
            beforeSend: function (request) {
               request.setRequestHeader(ConnectionManager.tokenName, ConnectionManager.tokenValue);
            },
            success: function(response) {
                if (response !== undefined && response.length > 0) {
                    for (var i in response) {
                        $("#builderToolbar #hide-advanced-tools-btn").before('<button class="btn btn-light" title="'+response[i].label+'" id="'+response[i].className.replace(/\./g, '_')+'" type="button" data-cbuilder-view="overview" data-bs-toggle="button" aria-pressed="false" data-overview="'+response[i].className+'">'+response[i].icon+'</button>');
                    }
                    $("#builderToolbar #hide-advanced-tools-btn").before('<button class="btn btn-light" title="'+get_cbuilder_msg('abuilder.overviewMap')+'" id="overviewmap-btn" type="button" data-bs-toggle="button" aria-pressed="false" data-cbuilder-view="overviewMap" data-cbuilder-action="switchView" data-view-control><i class="las la-sitemap"></i> </button>');
        
                    $("#builderToolbar [data-overview]").off("click").on("click", function(){
                        CustomBuilder.switchView();
                        AppBuilder.showOverview($(this).data("overview"));
                        
                        $("[data-cbuilder-view]").removeClass("active-view active");
                        $(this).addClass("active-view");
                        
                        return false;
                    });
                }
        
                callback();
            }
        });
    },
    
    /*
     * Load and render data, called from CustomBuilder.loadJson
     */
    load: function (data) {
        if (CustomBuilder.appPublished !== "true") {
            $("#unpublish-btn").hide();
            $("#publish-btn").show();
        } else {
            $("#unpublish-btn").show();
            $("#publish-btn").hide();
        }
        
        $("#builder_canvas").css("opacity", "0.3");
        CustomBuilder.getBuilderItems(AppBuilder.renderBuilders);
        
        $(".canvas-header .error.missingplugin").remove();
        
        if (AppBuilder.view !== "") {
            setTimeout(function(){
                $("[data-cbuilder-view='"+AppBuilder.view+"']").trigger("click");
                AppBuilder.view = "";
            }, 1500);
        }

        // Ensure version warning check runs after builders are loaded
        setTimeout(function(){
            try { AppBuilder.showVersionWarning(); } catch (e) { /* swallow errors */ }
        }, 200);

    },
    
    /*
     * Render builder and its items to canvas
     */
    renderBuilders: function(data) {
        var self = AppBuilder;
        
        $("#builder_canvas").html('<div><div class="canvas-header"><div><div class="search-container"><input class="form-control form-control-sm component-search" placeholder="'+get_cbuilder_msg('cbuilder.search')+'" type="text"><button class="clear-backspace"><i class="la la-close"></i></button> <ul class="search-suggestion"></ul> </div> <a href="" id="showTags"><i class="las la-tags"></i> <span>'+self.msg('showTag')+'</span></a></div></div><div id="builders"><div id="builders-seperator"></div></div></div>');

        var $searchSuggestion = $("#builder_canvas").find(".search-suggestion");
        var $searchSuggestionChildren = $searchSuggestion.find("li");
        var $searchContainer = $("#builder_canvas").find(".search-container");

        $("#builder_canvas").find('.search-container input').off("focusout.search").on("focusout.search", function(){ 
            $searchSuggestion.removeClass("show");
        });

        $("#builder_canvas").off("keydown input focusin", ".search-container input").on("keydown input focusin", ".search-container input", function(e){
            // Check if usages mode is active and prevent input
            if ($("body").hasClass("show-usages-mode")) {
                e.preventDefault();
                $(this).blur();
                UI.alert(get_cbuilder_msg("abuilder.usageModeInputDisabled"));
                return false;
            }
            
            // Control keydown for traversing with keyboard
            
            // Store previous value for backspace detection
            var currentValue = $(this).val();
            
            // Hide suggestion results that do not match
            var searchText = currentValue.toLowerCase();

            $searchSuggestionChildren.each(function(){
                $(this).toggleClass("hidden", !$(this).text().toLowerCase().includes(searchText));
            })
            
            if ($searchSuggestionChildren.length !== $searchSuggestionChildren.filter("li.hidden").length) {
                var pos = $(this).position();
                $searchSuggestion.css({'left' : pos.left + 'px'});
                $searchSuggestion.addClass("show");
                $searchSuggestion.find(".options").removeClass("hidden");
            } else {
                $searchSuggestion.removeClass("show");
            }

            var direction = 0;
            var $items = $searchSuggestion.children().children();
            
            if ($(this).closest(".sub-search").is(".tag")) {
                $searchSuggestion.find(".options").addClass("hidden");
                $searchSuggestion.find(".tag-options").removeClass("hidden");
                $items = $searchSuggestion.find(".tag-options").children();
            } else if ($(this).closest(".sub-search").length > 0) {
                $searchSuggestion.removeClass("show");
            } else {
                $searchSuggestion.find(".options").removeClass("hidden");
                $searchSuggestion.find(".tag-options").addClass("hidden");
            }

            // Calculate index after determining the correct $items set
            var index = $items.filter("li.highlight").index();
                        
            var total = $items.length;
            var skip = false;

            switch (e.key) {
                case "ArrowUp": // Up
                    direction = -1;
                    e.preventDefault();
                    break;
                case "ArrowDown": // Down
                    direction = 1;
                    e.preventDefault();
                    break;
                case 'Enter':
                    skip = true;
                    $searchSuggestion.find("li.highlight").trigger("mousedown");
                    e.preventDefault();
                    break;
                default:
                    return;
            }

            if (skip) { 
                $searchSuggestion.find("li.highlight").removeClass("highlight") 
            } else if (index === -1) {
                $items.eq(0).addClass("highlight");
            } else {
                $items.eq(index).removeClass("highlight");

                var nextIndex = index + direction;

                if (nextIndex < 0) nextIndex = total - 1;
                if (nextIndex >= total) nextIndex = 0;

                $items.eq(nextIndex).addClass("highlight");
            }

            var $highlighted = $searchSuggestion.find("li.highlight");

            if ($highlighted.length > 0) {
                $highlighted[0].scrollIntoView({
                    block: "nearest",
                    behavior: "auto"
                });
            }
        });

        function parseSearch(query) {
            const filters = {};
            var terms = "";

            query.toLowerCase().split(/\s+/).forEach(token => {
                if (!token) return;

                if (token.includes(":")) {
                    const [key, value] = token.split(":");

                    if (key && value) {
                        (filters[key] ||= []).push(value);
                    }
                } else {
                    terms += token;
                }
            });

            return { filters, terms };
        }

        $("body").off("mousedown.reset", ".advanced-tools > button").on("mousedown.reset", ".advanced-tools > button", function(){
            setTimeout(function(){
                $("#builder_canvas").find(".search-container > input").trigger("change");
            }, 300)
        })

        function searchItem(searchText, tagsArr = [], $input) { 
            function updateResultMsg() {
                $("#builder_canvas").find(".builder-type").each(function () {
                    const $builder = $(this);
                    const $ul = $builder.find(".ul-wrapper > ul");

                    const visibleItems = $builder.find("li.item").filter(function(){
                        return $(this).css('display') !== 'none';
                    }).length;

                    const noItem = $builder.find("li.message").length;
                    const hasMsg = $ul.find(".no-result-message").length;

                    if (visibleItems === 0 && !hasMsg && !noItem    ) {
                        $ul.append('<li class="no-result-message">' + get_cbuilder_msg('abuilder.noSearchResult') + '</li>');
                    } else if (visibleItems > 0) {
                        $ul.find(".no-result-message").remove();
                    }
                });
            }

            var searchQuery = "";
            const $inputContainer = $input.parent();

            searchQuery += $input.val();

            //Get all the filters
            $inputContainer.find(".sub-search").each(function(){
                if ($(this).hasClass("tag") && !$(this).find(".nv-tag").length) {}
                else {
                    var bType = $(this).data("builder-type");
                    var val = $(this).find("input").val();
                    if ($(this).hasClass("tag")) {
                        bType = "tag";

                        const classes = $(this).find(".nv-tag")[0].className.split(/\s+/);
                        const colorClass = classes.find(c => c.startsWith("tag-") && c !== "tag");
                        val = colorClass;
                    } 
                    searchQuery += " " + bType + ":" + val;    
                }
            })

            const { filters, terms } = parseSearch(searchQuery);

            var $items = $("#builder_canvas li.item");
            if ($("body").hasClass("overview_view")) {
                $items = $("#builder_canvas li.item").not(".no_overview_data");
            }
            
            if (searchQuery !== "") {
                $items.each(function () {
                    const $item = $(this);
                    let match = false;

                    if ($("body").hasClass("overview_view")) { //overview tool search
                        $(this).find('.overview_data.active_data').each(function(){
                            if ($(this).text().toLowerCase().indexOf(terms) > -1) {
                                $(this).removeClass("search_hide").show();
                            } else {
                                $(this).addClass("search_hide").hide();
                            }
                        });
                    }

                    $item.find("span.item-label, span.item-id").each(function () {
                        const text = $(this).text().toLowerCase();

                        // Normal text search
                        if (!match && terms !== "") {
                            match = text.includes(terms);
                        }

                        const builderType = $item.data("builder-type");

                        if (!match && filters[builderType] !== undefined) {
                            match = filters[builderType].some(t => text.includes(t));
                        }
                    });

                    // If tag
                    if (!match && filters['tag'] && $(this).find(".nv-tag").length) {
                        $(this).find(".nv-tag").each(function(){
                            const classes = $(this)[0].className.split(/\s+/);
                            const colorClass = classes.find(c => c.startsWith("tag-") && c !== "tag");
                            
                            match = filters['tag'].some(t => t === colorClass);

                            // End early if match found
                            if (match) return false;
                        })
                    }

                    $item.toggleClass("search_hide", !match);
                });
            } else {
                $("#builder_canvas li.item").removeClass("search_hide");
            }

            updateResultMsg();
            $("body").trigger("resize");
        }

        function debounce(callback, delay=250) {
            let timer
            return function() {
                clearTimeout(timer)
                timer = setTimeout(() => {
                callback();
                }, delay)
            }
        }

        let prevSearchText = "";
        $("#builder_canvas").find('.search-container input').off("keyup change");
        $("#builder_canvas").find('.search-container input').on("keyup change", function(e){
            // Check if usages mode is active and prevent input
            if ($("body").hasClass("show-usages-mode")) {
                e.preventDefault();
                $(this).blur();
                UI.alert(get_cbuilder_msg("abuilder.usageModeInputDisabled"));
                return false;
            }

            var searchText = $(this).val().toLowerCase();

            if (searchText !== "") {
                var tags = "";
                if (searchText.indexOf("#") === 0) {
                    tags = searchText;
                    searchText = "";
                } else if (searchText.indexOf("#") > 0) {
                    tags = searchText.substring(searchText.indexOf("#"));
                    searchText = searchText.substring(0, searchText.indexOf("#") - 1);
                }
                
                searchText = searchText.trim();
                var tagsArr = [];
                if (tags !== "") {
                    var temp = tags.split("#");
                    for (var i in temp) {
                        var t = temp[i].trim();
                        if (t !== "") {
                            tagsArr.push(t);
                        }
                    }
                }

                debounce(searchItem(searchText, tagsArr, $searchContainer.find("> input")), 1000);
            } else {
                debounce(searchItem(searchText, tagsArr, $searchContainer.find("> input")), 1000);
                $("#builder_canvas").find("li.item .overview_data.active_data.search_hide").removeClass("search_hide").show();
                $searchSuggestionChildren.removeClass("hidden")
            }
            
            // Detect if backspace key was pressed on empty input
            if ((e.which === 8 || e.keyCode === 8) && $(this).is('.component-search')) {
                // Only remove filter if input was already empty before backspace (not deleting last character)
                if (prevSearchText === '' && $(this).prev().length > 0) {
                    $(this).prev().find(".remove-filter").click();
                }
            }
            
            if ($(this).is('.component-search')) prevSearchText = searchText;

            if (this.value !== "") {
                $(this).next("button").show();
            } else {
                $(this).next("button").hide();
            }
            
            AppBuilder.resizeBuilders();
        });

        $("#builder_canvas").find('.search-container .clear-backspace').off("click");
        $("#builder_canvas").find('.search-container .clear-backspace').on("click", function(){
            $(this).hide();
            $(this).prev("input").val("");
            $("#builder_canvas").find("li.item").removeClass("search_hide").show();
            $("#builder_canvas").find("li.item .overview_data.active_data.search_hide").removeClass("search_hide").show();
            
            AppBuilder.resizeBuilders();
        });
        
        var container = $("#builder_canvas #builders");
        for (var i in data) {
            var builder = data[i];
            if (builder.value === "app") {
                continue;
            }
            var addNewUrl = CustomBuilder.contextPath + '/web/console/app' + CustomBuilder.appPath + '/builders?addNew=' + encodeURIComponent(builder.value);
            var builderDiv = $('<div class="builder-type builder-' + builder.value + '" data-builder-type="' + builder.value + '"><div class="builder-title"><span class="icon" style="color: ' + builder.color + '" ><i class="' + builder.icon + '"></i></span> ' + builder.label + ' <a class="addnew" data-builder-type="' + builder.value + '" href="' + addNewUrl + '" title="' + get_cbuilder_msg("cbuilder.addnew") + '"><i class="las la-plus"></i></a></div><div class="ul-wrapper"><ul></ul></div></div>');
            
            if (builder.elements && builder.elements.length > 0) {
                for (var j in builder.elements) {
                    var action = "";
                    var actionClass= "";
                    var actionTitle= "";
                    var subLabel = "";
                    var itemClass = "";
                    if (CustomBuilder.appPublished !== "true") {
                        actionClass = "not_publish disabled";
                        actionTitle = ' ' +get_cbuilder_msg('abuilder.appNotPublished');
                    }
                    if (builder.value === "userview") {
                        action = '<a class="launch '+actionClass+'" title="'+self.msg('launch')+actionTitle+'"><i class="zmdi zmdi-play"></i></a>';
                    } else if (builder.value === "process") {
                        action = '<a class="runprocess '+actionClass+'" title="'+self.msg('runProcess')+actionTitle+'"><i class="zmdi zmdi-play"></i></a>';
                    }
                    if (builder.elements[j].subLabel !== undefined) {
                        itemClass = "has-sublabel";
                        subLabel = '<span class="item-sublabel">'+UI.escapeHTML(builder.elements[j].subLabel)+'</span>';
                    }
            
                    var actionsBtn = '<button class="item-actions-btn" aria-label="Actions"><i class="fas fa-ellipsis-vertical"></i></button>' +
                                '<div class="item-actions-dropdown"></div>';
            
                    var elementId = UI.escapeHTML(builder.elements[j].id);
                    // names and urls are plain text from the server (process names are not stripped),
                    // so they are escaped like the id; quotes too for the href attribute
                    var elementLabel = UI.escapeHTML(builder.elements[j].label);
                    var elementUrl = UI.escapeHTML(builder.elements[j].url).replace(/"/g, '&quot;');
                    var addedBuilder = '<li class="item '+itemClass+'" data-builder-type="'+builder.value+'" data-id="'+elementId.replace(/"/g, '&quot;')+'"><a class="item-link" href="'+elementUrl+'" target="_self"><span class="item-label">'+elementLabel+'</span><span class="item-id">'+elementId+'</span>'+subLabel+'</a><div class="builder-actions">'+action+ actionsBtn + '</div></li>';
                    
                    $(builderDiv).find("ul").append(addedBuilder);
                }
            } else {
                $(builderDiv).find("ul").append('<li class="message">'+self.msg('addNewMessage')+'</li>');
            }
            container.append(builderDiv);
            $("#builders-seperator").append("<span></span>");
        }

        // Add the builders to the list
        function enableAutoGrow($input) {
            const styles = window.getComputedStyle($input[0]);

            const paddingLeft = parseFloat(styles.paddingLeft) || 0;
            const paddingRight = parseFloat(styles.paddingRight) || 0;
            const borderLeft = parseFloat(styles.borderLeftWidth) || 0;
            const borderRight = parseFloat(styles.borderRightWidth) || 0;

            const extra =
                paddingLeft + paddingRight +
                borderLeft + borderRight + 2;

            const $mirror = $("<span>").css({
                position: "absolute",
                top: "-9999px",
                left: "-9999px",
                whiteSpace: "pre",
                visibility: "hidden",
                fontSize: styles.fontSize,
                fontFamily: styles.fontFamily,
                fontWeight: styles.fontWeight,
                letterSpacing: styles.letterSpacing
            }).appendTo(document.body);

            function resize() {
                const value = $input.val() || $input.attr("placeholder") || "";
                $mirror.text(value);

                const width = Math.max(
                    $mirror[0].offsetWidth + extra,
                    40 // minimum so caret is visible
                );

                $input[0].style.width = width + "px";
            }

            $input.on("input", resize);

            // initialize
            resize();
        }
        
        $searchSuggestion.append("<div class='options'></div>");
        $searchSuggestion.append("<div class='tag-options'></div>");
        $searchSuggestion.find('.tag-options').append("");
        
        $("body").off("mousedown", ".tag-options li").on("mousedown", ".tag-options li", function() {
            var $subSearch = $(this).closest(".search-container").find(".sub-search.tag.active");
            $subSearch.find("input").hide();

            const $cloneLi = $(this).clone();

            $cloneLi.find(".nv-tag").append("<i class='fas fa-xmark'> </i>");

            $cloneLi.find("i").on("click", function(){
                $(this).closest("li").remove();
                $subSearch.find("input").show();
                $subSearch.find("input").focus();

                if ($(this).closest(".sub-search").siblings(".sub-search").length === 0) {
                    $("#builder_canvas").find("li.item").removeClass("search_hide");
                }   

                debounce(searchItem("", [], $searchContainer.find("> input")), 1000);
            })

            $subSearch.find("input").before($cloneLi);
            
            $searchContainer.find("> input.component-search").focus();

            const classes = $cloneLi.find(".nv-tag").attr("class").split(/\s+/);

            const colorClass = classes.find(c => c.startsWith("tag-") && c !== "tag");
            
            debounce(searchItem(colorClass, [], $searchContainer.find("> input")), 1000);
        });

        const $tagOptions = $searchSuggestion.find(".tag-options");
        $searchSuggestion.off("mousedown", "li.tag").on("mousedown", "li.tag", function(){
            var obj = this;

            $searchSuggestion.parent().addClass("hidden");

            Nav.toggleInfo();

            setTimeout(function(){
                Nav.showInfo();

                var tags = Nav.getTagOptions();

                $tagOptions.children().remove(); 
                
                $(tags).each(function () {
                    var $clone = $(this).clone().find("div.nv-tag");
                    $clone.find("i.check").remove();
                    
                    $tagOptions.append(
                        $("<li>").append($clone)
                    );
                });
                
                $tagOptions.removeClass("hidden"); 
                $tagOptions.parent().siblings("options").addClass("hidden");
                setTimeout(function(){
                    $searchSuggestion.scrollTop(0);
                }, 150)

                const $sub = $('<div class="sub-search tag"><span>' + get_cbuilder_msg('cbuilder.tag') + '</span>:<input class="form-control form-control-sm component-search"><i class="fas fa-xmark remove-filter"></i></div>');
                
                $sub.find(".remove-filter").off("click").on("click", function(){
                    $(this).parent().remove();
                    $searchSuggestion.removeClass("show");
                    debounce(searchItem("", [], $searchContainer.find("> input")), 1000);
                })

                $sub.find("input").off("keydown input").on("keydown input", function(e){
                    if ((e.key === 'Delete' || e.key === 'Backspace') && $(this).val() === "") {
                        $(this).siblings(".remove-filter").click();
                    }
                })

                $sub.find("input").off("focusin").on("focusin", function(e){
                    $searchSuggestion.addClass("show");
                    $(this).parent().addClass("active");

                    $searchSuggestion.find(".options").addClass("hidden");
                    $searchSuggestion.find(".tag-options").removeClass("hidden");
                })

                $sub.find("input").off("blur").on("blur", function(e){
                    $searchSuggestion.removeClass("show");
                    $(this).parent().removeClass("active");

                    $searchSuggestion.find(".tag-options").addClass("hidden");
                })

                $searchContainer.find(" > input.component-search").before($sub);

                $sub.find("input").focus();
            }, 300)
        })

        $("#builder_canvas").find("div.builder-title").each(function(){
            const classIdentifier = $(this)
                                    .closest(".builder-type")
                                    .attr("class")
                                    .split(/\s+/)
                                    .filter(c => c !== "builder-type")
                                    .join(" ");

            const bType = $(this).find(".addnew").data("builder-type");

            $searchSuggestion.find('.options').append('<li data-builder-type="' + bType + '">' + $(this).text() + '</li>');
            $searchSuggestion.find('.options').children().last()
            .off("mousedown")
            .on("mousedown", function (e) {
                e.preventDefault();

                $(this).addClass("hidden");

                const builderIcon = "<i class='fas fa-magnifying-glass'></i>";

                const $sub = $('<div class="sub-search" data-builder-type="' + $(this).data("builder-type") + '"><span>' + builderIcon + ' ' + $(this).data("builder-type").charAt(0).toUpperCase() + $(this).data("builder-type").slice(1) + '</span>:<input data-builder="' + classIdentifier + '" class="form-control form-control-sm component-search"><i class="fas fa-xmark remove-filter"></i></div>');

                $sub.find(".remove-filter").off("click").on("click", function(){
                    $(this).parent().remove();
                    debounce(searchItem("", [], $searchContainer.find("> input")), 1000);
                })

                $sub.find("input").off("keydown input").on("keydown input", function(e){
                    if ((e.key === 'Delete' || e.key === 'Backspace') && $(this).val() === "") {
                        $(this).siblings(".remove-filter").click();
                    } else if ($(this).val().trim() !== "") {
                        debounce(searchItem($(this).val().trim().toLowerCase(),[], $searchContainer.find("> input")), 1000);
                    } 
                })

                $searchContainer.children("input.component-search").before($sub);

                enableAutoGrow($sub.find("input"));

                $sub.find("input").focus();
            });
        })
        $searchSuggestionChildren = $searchSuggestion.find("li");

        $searchSuggestion.find('.options').append('<li class="tag">' + get_cbuilder_msg('cbuilder.tagTitle') + '</li>');
        
        //add marketplace seemless install link
        container.append('<div class="builder-type builder-marketplace"><a class="marketplaceLink btn btn-link" onclick="CustomBuilder.Builder.loadSeamlessMarketplace()">' + get_cbuilder_msg("cbuilder.seamless.marketplace.more.plugin") + '</a></div>');
        $("#builders-seperator").append("<span></span>");
        $("#builder_canvas").css("opacity", "1");
        
        Nav.refresh();
        AppBuilder.resizeBuilders();
        
        if (AppBuilder.addNew !== undefined && AppBuilder.addNew !== "") {
            var addNewType = AppBuilder.addNew;
            AppBuilder.addNew = "";
            
            //remove the param from the URL so a refresh doesn't open the popup again
            var cleanUrl = window.location.href.replace(/([?&])addNew=[^&#]*&?/, "$1").replace(/[?&](#|$)/, "$1");
            history.replaceState(history.state, "", cleanUrl);
            
            var isPopupCssReady = function() {
                var probe = $('<div class="boxy-wrapper" style="visibility:hidden"></div>').appendTo(document.body);
                var ready = probe.css("position") === "absolute";
                probe.remove();
                return ready;
            };
            //if the popup had to open before its stylesheet, center it again once the stylesheet is applied
            var recenterWhenReady = function() {
                if (!isPopupCssReady()) {
                    window.requestAnimationFrame(recenterWhenReady);
                    return;
                }
                if (JPopup.dialogboxes["navCreateNewDialog"]) {
                    UI.adjustPopUpDialog(JPopup.dialogboxes["navCreateNewDialog"]);
                }
            };
            var openAddNew = function(tries) {
                if (!isPopupCssReady() && tries < 600) {
                    window.requestAnimationFrame(function(){
                        openAddNew(tries + 1);
                    });
                    return;
                }
                $("#builder_canvas .addnew").filter(function(){
                    return $(this).data("builder-type") === addNewType;
                }).trigger("click");
                if (!isPopupCssReady()) {
                    recenterWhenReady();
                }
            };
            window.requestAnimationFrame(function(){
                openAddNew(0);
            });
        }
        
        $(window).off("resize.appbuilder");
        $(window).on("resize.appbuilder",  AppBuilder.resizeBuilders);
        
        setTimeout(function(){
            $.ajax({
                type: "POST",
                url: CustomBuilder.contextPath + '/web/json/console/app' + CustomBuilder.appPath + '/builders/missingAndupdateAvailablePlugins',
                dataType : "json",
                beforeSend: function (request) {
                   request.setRequestHeader(ConnectionManager.tokenName, ConnectionManager.tokenValue);
                },
                success: function(response) {
                    if (response !== undefined && response.update !== undefined && response.update.length > 0) {
                        let updateMsg = get_cbuilder_msg('cbuilder.seamless.marketplace.updateAvailable');
                        if (response.update.length > 1) {
                            updateMsg = get_cbuilder_msg('cbuilder.seamless.marketplace.updatesAvailable');
                        }
                        $(".canvas-header").prepend('<div class="alert alert-warning error updateplugin" role="alert">'+updateMsg+'<ul></ul></div>');
                        for (var i in response.update) {
                            $(".canvas-header .updateplugin ul").append('<li>'+response.update[i]+'</li>');
                        }
                        if ($(".canvas-header .updateplugin .marketplace-plugin").length > 0) {
                            $(".canvas-header .updateplugin").append('<button class="downloadFromMarketplace btn btn-warning">'+get_cbuilder_msg('cbuilder.seamless.marketplace.downloadFromMarketplace')+'</button>');
                            
                            $(".canvas-header .updateplugin .downloadFromMarketplace").off("click").on("click", function(){
                                AppBuilder.downloadFromMarketplace($(this));
                            });
                        }
                    }
                    if (response !== undefined && response.missing !== undefined && response.missing.length > 0) {
                        $(".canvas-header").prepend('<div class="alert alert-warning error missingplugin" role="alert">'+response.error+'<ul></ul></div>');
                        for (var i in response.missing) {
                            $(".canvas-header .missingplugin ul").append('<li>'+response.missing[i]+'</li>');
                        }
                        if ($(".canvas-header .missingplugin .marketplace-plugin").length > 0) {
                            $(".canvas-header .missingplugin").append('<button class="downloadFromMarketplace btn btn-warning">'+get_cbuilder_msg('cbuilder.seamless.marketplace.downloadFromMarketplace')+'</button>');
                            
                            $(".canvas-header .missingplugin .downloadFromMarketplace").off("click").on("click", function(){
                                AppBuilder.downloadFromMarketplace($(this));
                            });
                        }
                    }
                }
            });
        },1);

        // Check for missing environment variables
        setTimeout(function(){
            CustomBuilder.cachedAjax({
                type: "POST",
                url: CustomBuilder.contextPath + '/web/json/console/app' + CustomBuilder.appPath + '/builders/missingEnvVars',
                dataType : "json",
                beforeSend: function (request) {
                   request.setRequestHeader(ConnectionManager.tokenName, ConnectionManager.tokenValue);
                },
                success: function(response) {
                    if (response !== undefined && response.result !== undefined && response.result.length > 0) {
                        $(".canvas-header").prepend('<div class="alert alert-warning error missingenvvars" role="alert">'+response.error+'<ul></ul></div>');
                        for (var i in response.result) {
                            $(".canvas-header .missingenvvars ul").append('<li>'+response.result[i]+'</li>');
                        }
                    }
                }
            });
        },1);

        // Check for missing environment variables
        setTimeout(function(){
            CustomBuilder.cachedAjax({
                type: "POST",
                url: CustomBuilder.contextPath + '/web/json/console/app' + CustomBuilder.appPath + '/builders/missingEnvVars',
                dataType : "json",
                beforeSend: function (request) {
                   request.setRequestHeader(ConnectionManager.tokenName, ConnectionManager.tokenValue);
                },
                success: function(response) {
                    if (response !== undefined && response.result !== undefined && response.result.length > 0) {
                        $(".canvas-header").prepend('<div class="alert alert-warning error missingenvvars" role="alert">'+response.error+'<ul></ul></div>');
                        for (var i in response.result) {
                            $(".canvas-header .missingenvvars ul").append('<li>'+response.result[i]+'</li>');
                        }
                    }
                }
            });
        }, 2); // Slightly delayed to avoid conflicts

        AppBuilder.itemActions = [
            {
                label: get_cbuilder_msg("abuilder.duplicate"),
                icon: '<i class="las la-copy"></i>',
                action: "duplicate",
                handler: function(item) {
                    AppBuilder.openDuplicateDialog(item);
                }
            },
            {
                label: get_cbuilder_msg("abuilder.edit"),
                icon: '<i class="las la-edit"></i>',
                action: "edit",
                handler: function(item) {
                    $(item).find(".item-link").trigger("click");
                }
            },
            {
                label: get_cbuilder_msg('cbuilder.findUsages'),
                icon: '<i class="la la-binoculars"></i>',
                action: "findUsage",
                handler: function(item) {
                    function handleUsage() {
                        var currentBuilder = item;

                        $("#builder_canvas").find(".search-container .sub-search .remove-filter").click();
                        $("body").removeClass("show-usages-mode");

                        Usages.getUsages(
                            $(currentBuilder).data("id"),
                            $(currentBuilder).data("builder-type"),
                            {
                                appId: CustomBuilder.appId,
                                appVersion: CustomBuilder.appVersion,
                                builder: $(currentBuilder).data("builder-type"),
                                contextPath: CustomBuilder.contextPath,
                                id: $(currentBuilder).data("id")
                            },
                            function(data){ 
                                var usages = data.usages;
                                
                                $("body").addClass("show-usages-mode");
                                $("body").find("div.builder-type li.item").addClass("usage_hide");
                                $("body").find("div.builder-type li.item[data-id='" + $(item).data("id") + "']").removeClass("usage_hide");

                                if (parseInt(data.size) > 0) {
                                    for (var i = 0; i < usages.length; i++) {
                                        var usage = usages[i];
                                        var builderType = usage.type;
                                        var builderId = usage.where;

                                        if (builderType.includes('process_')) {
                                            builderType = "process";
                                            builderId = builderId.split("::")[0];
                                        }

                                        var $items = $("div.builder-type[data-builder-type='" + builderType + "'] li.item");

                                        $items.filter("[data-id='" + builderId + "']")
                                            .removeClass("usage_hide");
                                    }
                                }

                                $("body").find(".builder-type").each(function(){
                                    if ($(this).find(".item").length > 0 && $(this).find(".item").length === $(this).find(".item.usage_hide").length) $(this).find(".ul-wrapper > ul").append('<li class="no-result-message">' + get_cbuilder_msg('abuilder.noSearchResult') + '</li>');
                                })
                                
                                var currentId = $(item).find(".item-label").text();
                                var builderIcon = "<i class='la la-binoculars'></i>";
                                var builderTitle = $(item).closest(".builder-type").data("builder-type");
                                var builderStyle = "style='background-color:" + $(item).closest(".builder-type").find(".builder-title .icon").css('color') + ";'";

                                const $sub = $('<div class="sub-search usage" ' + builderStyle + '><span>' + builderIcon + " " + builderTitle.charAt(0).toUpperCase() + builderTitle.slice(1) + '</span> : <b>' + UI.escapeHTML(currentId) + '</b><i class="fas fa-xmark remove-filter"></i></div>');

                                $sub.find(".remove-filter").off("click").on("click", function(){
                                    $("body").removeClass("show-usages-mode");
                                    $("body").find("div.builder-type li.item").removeClass("usage_hide");
                                    $("body").find(".builder-type .no-result-message").remove()
                                    $(this).parent().remove();
                                })

                                $("body").find(".search-container > input").before($sub);
                            }
                        );
                    }
                    
                    if ($searchContainer.find(".sub-search").length > 0) {
                        UI.confirm(get_cbuilder_msg("abuilder.usageConfirmation"), handleUsage);
                    } else {
                        handleUsage();
                    }
                       
                }
            },
            {
                label: get_cbuilder_msg("abuilder.delete"),
                icon: '<i class="las la-trash-alt"></i>',
                action: "delete",
                handler: function(item) {
                    AppBuilder.deleteItem(item);
                },
                isDelete: true
            }
        ];
       
        /* Remove previous handlers to avoid duplicate binding */
        $("#builder_canvas").off("click", ".item-actions-btn");
       
        /* Three-dot button click handler */
        $("#builder_canvas").on("click", ".item-actions-btn", function (e) {
            e.stopPropagation();
       
            var $item = $(this).closest(".item");
            var $dropdown = $item.find(".item-actions-dropdown");
            var builderType = $item.data("builder-type");
       
            /* Build dropdown only once */
            if ($dropdown.children().length === 0) {
           
                AppBuilder.itemActions.forEach(function (action) {
               
                    // Hide Duplicate for Userview
                    if (builderType === "userview" && action.action === "duplicate") {
                        return;
                    }
               
                    // Allow Duplicate ONLY for form & datalist
                    if (
                        action.action === "duplicate" &&
                        builderType !== "form" &&
                        builderType !== "datalist"
                    ) {
                        return;
                    }

                    if (action.isDelete && $item.data("builder-type") === "process") {
                        return;
                    }

                    var $action = $("<div class='dropdown-action'></div>")
                        .html((action.icon ? action.icon + " " : "") + action.label)
                        .on("click", function (ev) {
                            ev.stopPropagation();
                            action.handler($item);
                            $dropdown.hide();
                        });
                   
                    /* Delete highlighting */
                    if (action.isDelete) {
                        $action.addClass("dropdown-action-delete");
                        $action
                            .on("mouseenter", function () {
                                $item.addClass("delete-highlight");
                            })
                            .on("mouseleave", function () {
                                $item.removeClass("delete-highlight");
                            });
                    }
               
                    $dropdown.append($action);
                });
            }
       
            /* Toggle dropdown visibility */
            if ($dropdown.is(":visible")) {
                $dropdown.hide();
                $dropdown.removeClass("active");
            } else {
                $(".item-actions-dropdown").hide(); // close others
                $dropdown.css({ display: "block" });
                $dropdown.addClass("active");
            }
        });
       
        /* Hide dropdown when mouse leaves item */
        $("#builder_canvas")
            .off("mouseleave.itemDropdown")
            .on("mouseleave.itemDropdown", ".item", function () {
                $(this).find(".item-actions-dropdown").hide();
                $(this).find(".item-actions-dropdown").removeClass("active");
            });
       
        /* Hide dropdown on outside click */
        $(document)
            .off("click.itemDropdown")
            .on("click.itemDropdown", function () {
                $(".item-actions-dropdown").hide();
                $(this).find(".item-actions-dropdown").removeClass("active");
            });
    },

     openDuplicateDialog : function(item) {
        // Determine whether the clicked item is a form or datalist
        var type = $(item).data("builder-type");
        if (type !== "form" && type !== "datalist") {
            return;
        }
        // Extract original ID, name, and table/subLabel from the item
        var defaults = AppBuilder.buildDuplicateDefaults(type, {
            id : $(item).data("id") || "",
            name : $(item).find(".item-label").text().trim(),
            subLabel : $(item).find(".item-sublabel").text().trim()
        });
        // Reuse the existing creation dialog but prefill it with duplicate values
        var url = CustomBuilder.contextPath + '/web/console/app' + CustomBuilder.appPath + '/' + (type === "datalist" ? "datalist" : "form") + '/create?builderMode=true';
        JPopup.show("navCreateNewDialog", url, {}, "");
        // Wait a short time for the iframe to be injected into the DOM, then bind to load
        setTimeout(function(){
            var frame = $("#navCreateNewDialog");
            if (frame.length === 0) {
                return;
            }
            $(frame).css("visibility", "hidden");
            frame.off("load.builderDuplicate").on("load.builderDuplicate", function(){
                var header = $(frame).contents().find("#main-body-header");
                if (type === "form") {
                    var newText = get_cbuilder_msg("abuilder.duplicate.form");
                    if (header.length) {
                        header.text(newText);
                        
                        $(frame).css("visibility", "visible");
                    }
                } else if (type === "datalist") {
                    var newText = get_cbuilder_msg("abuilder.duplicate.datalist");
                    if (header.length) {
                        header.text(newText);
                        $(frame).css("visibility", "visible");
                    }
                }

                AppBuilder.prefillDuplicateDialog(type, defaults);
            });
        }, 30);
    },


    prefillDuplicateDialog : function(type, defaults) {
        var frame = $("#navCreateNewDialog")[0];
        if (!frame || !frame.contentWindow) {
            return;
        }
    
        // wrapper for iframe document
        var doc = $(frame.contentWindow.document);
        
        // Prefill form fields
        var idInput = doc.find("input[name='id']");
        if (idInput.length && defaults.newId !== "") {
            idInput.val(defaults.newId);
        }
        var nameInput = doc.find("input[name='name']");
        if (nameInput.length && defaults.newName !== "") {
            nameInput.val(defaults.newName);
        }
        if (defaults.description !== undefined && defaults.description !== null && defaults.description !== "" && doc.find("textarea[name='description']").length) {
            doc.find("textarea[name='description']").val(defaults.description);
        }
        if (type === "form") {
            var tableInput = doc.find("input[name='tableName']");
            if (tableInput.length && defaults.newTableName !== "") {
                tableInput.val(defaults.newTableName);
            }
        }
        // Autoselect the current app
        var copyApp = doc.find("#copyAppId");
        if (copyApp.length) {
            copyApp.val(CustomBuilder.appId).trigger("change").trigger("chosen:updated");
        }
        // Autoselect the current form or datalist as source
        var attempts = 0;
        var trySelectTarget = function(){
            var copySelect = doc.find(type === "form" ? "#copyFormId" : "#copyListId");
            if (!copySelect.length) {
                // Select element not ready yet, keep polling
                return false;
            }
            var option = copySelect.find('option[value="'+defaults.sourceId+'"]');


            //  try matching by label text by stripping the _2 from name if value doesn't match
            if (!option.length && defaults.newName) {
                var originalName = (defaults.newName || "").replace(/_2$/, "").toLowerCase();
                if (originalName) {
                    option = copySelect.find("option").filter(function(){
                        var text = ($(this).text() || "").toLowerCase();
                        return text.indexOf(originalName) !== -1;
                    }).first();
                }
            }
            if (option.length) {
                copySelect.val(option.val()).trigger("change").trigger("chosen:updated");
                // Manually sync Chosen display text, in case plugin UI does not refresh automatically
                var chosenContainer = copySelect.next('.chosen-container');
                if (chosenContainer.length) {
                    chosenContainer.find('.chosen-single span').text(option.text());
                }
                return true;
            }
            return false;
        };
        var poller = setInterval(function(){
            attempts++;
            if (trySelectTarget() || attempts > 25) {
                clearInterval(poller);
            }
        }, 200);
    },


    buildDuplicateDefaults : function(type, meta) {
        var suffix = 1;  // Suffix to append for duplicates
        // Helper to clean and trim strings
        var clean = function(value) {
            return (value && typeof value === "string") ? value.trim() : "";
        };
        // Helper to increment an existing numeric suffix, or append _2 if none
        var incrementSuffix = function(value) {
            value = clean(value);
            if (!value) {
                return "";
            }
            
            $("body")
            .find("li[data-builder-type='" + type + "'][data-id^='" + sourceId + "_']")
            .each(function () {
                var id = $(this).attr("data-id");
                var match = id.match(/_(\d+)$/);
                if (match) {
                    var num = parseInt(match[1], 10);
                    if (num > suffix) {
                        suffix = num;
                    }
                }
            });

            return value + "_" + (suffix + 1);
        };
        // Extract original values
        var sourceId = clean(meta.id);
        var label = clean(meta.name) || sourceId;
        var subLabel = clean(meta.subLabel);
        var tableBase = subLabel || sourceId;
        if (tableBase.indexOf("app_fd_") === 0) {
            tableBase = tableBase.substring(7);
        }
        // Build new values
        var newId = sourceId ? incrementSuffix(sourceId) : "";
        var newName = label ? incrementSuffix(label) : "";
        var newTable = (type === "form") ? (tableBase ? incrementSuffix(tableBase) : "") : "";
        return {
            sourceId : sourceId,
            newId : newId,
            newName : newName,
            newTableName : newTable,
            description : clean(meta.description)
        };
    },
    
    /*
     * Delete the selected item 
     */
    deleteItem : function(item) {
        UI.confirm(get_cbuilder_msg("abuilder.deleteConfirmation"),
            () => {
                var id = $(item).attr("data-id");
                var type = $(item).attr("data-builder-type");
                
                Usages.delete(id, type, {
                    contextPath: CustomBuilder.contextPath,
                    appId: CustomBuilder.appId,
                    appVersion: CustomBuilder.appVersion,
                    id: id,
                    builder: type,
                    confirmMessage: get_advtool_msg('dependency.usage.confirmDelete'),
                    confirmLabel: get_advtool_msg('dependency.usage.confirmLabel'),
                    cancelLabel: get_advtool_msg('dependency.usage.cencelLabel')
                }, function () {
                    var callback = {
                        success: function () {
                            //delete from admin bar menu too
                            $(".menu-"+type + " ul li[data-id='"+id+"']").remove();
                            
                            $(item).remove();
                            
                            //delete tags
                            Nav.deleteItem(id, type);
                            
                            CustomBuilder.showMessage(UI.escapeHTML($(item).attr("data-id")) + get_cbuilder_msg('ubuilder.message.delete.toast.message'), "success", true);
                        }
                    }
                    
                    var urlType = type;
                    if (type !== "userview" && type !== "form" && type !== "datalist") {
                        urlType = "cbuilder/" + type
                    }
                    ConnectionManager.post(CustomBuilder.contextPath+'/web/console/app'+CustomBuilder.appPath+'/'+urlType+'/delete', callback, 'ids=' + id);        
                });
            }
        );
    },
    
    /*
     * Get the data for properties editing view
     */
    getBuilderProperties: function() {
        return CustomBuilder.data;
    },
    
    /*
     * Auto save the properties data to server
     */
    saveBuilderProperties: function(container, properties) {
        var builderProperties = CustomBuilder.getBuilderProperties();
        builderProperties = $.extend(builderProperties, properties);
        CustomBuilder.update();
    },

    /*
     * Show the properties view and bind its save button to save the app
     */
    propertiesViewInit: function(view) {
        CustomBuilder.propertiesViewInit(view);

        //bound after the property editor is rendered on view show
        $(view).on("builder-view-show", function(){
            //apply the latest field values before saving, every click
            $(view).find(".page-button-save").off("click").on("click", function(){
                var editor = $(view).data("editor");
                editor.validation(function(data) {
                    editor.saveCallback(data);
                    CustomBuilder.save();
                }, function(errors) {
                    editor.saveFailureCallback(errors);
                });
            });
        });
    },
    
    /*
     * Update the app name if changed
     */
    builderSaved: function() {
        //update app name
        var name = CustomBuilder.data.name + " v" + CustomBuilder.appVersion;
        $("#builderElementName > .title > span").text(name);
    },
    
    /*
     * Action implementation of top panel to publish the app
     */
    publishApp: function() {
        UI.confirm(AppBuilder.msg('publishConfirm'),
            () => {
                var callback = {
                    success : function(data) {
                        try {
                            data = JSON.parse(data);
                        } catch (e) {
                            CustomBuilder.showMessage(get_cbuilder_msg("abuilder.invalidServerResponse"), "danger", false)
                            console.error("Unable to parse data as JSON");
                            return; 
                        }
                        if (data.status) {
                            AppBuilder.updatePublishButton(CustomBuilder.appVersion, false);
                        } else {
                            CustomBuilder.showMessage(get_cbuilder_msg("abuilder.appLimitExceeded"), "danger", false)
                        }
                    }
                };
                ConnectionManager.post(CustomBuilder.contextPath+'/web/console/app'+CustomBuilder.appPath+'/publish', callback, '');
            }, {
                confirmButtonClass: 'dialog-btn-primary',
            }
        );
    },
    
    /*
     * Action implementation of top panel to unpublish the app
     */
    unpublishApp: function() {
        UI.confirm(AppBuilder.msg('unpublishConfirm'),
            () => {
                var callback = {
                    success : function() {
                        AppBuilder.updatePublishButton(CustomBuilder.appVersion, true);
                    }
                };
                ConnectionManager.post(CustomBuilder.contextPath+'/web/console/app'+CustomBuilder.appPath+'/unpublish', callback, '');
            }, {
                confirmButtonClass: 'dialog-btn-primary',
            }
        );       
    },
    
    updatePublishButton: function(version, isUnpublish) {
        if ((isUnpublish && CustomBuilder.appVersion === version) || // is current app version unpublish or
                (!isUnpublish && CustomBuilder.appVersion !== version)) { //other app version publish
            $("#publish-btn").show();
            $("#unpublish-btn").hide();
            CustomBuilder.appPublished = "false";
            $("#builderElementName .title .published").remove();
        } else if (!isUnpublish && CustomBuilder.appVersion === version) { //current app version publish
            $("#unpublish-btn").show();
            $("#publish-btn").hide();
            CustomBuilder.appPublished = "true";
            $("#builderElementName .title .published").remove();
            $("#builderElementName .title").append('<small class="published">('+AppBuilder.msg('published')+')</small>');
        }
        
        if (!isUnpublish && CustomBuilder.appVersion !== version) { //publish other version
            CustomBuilder.ajaxRenderBuilder(CustomBuilder.contextPath+'/web/console/app/'+CustomBuilder.appId+'/'+version+'/builders');
        } else {
            AppBuilder.reloadVersions();
            AppBuilder.renderBuilders(CustomBuilder.builderItems);
        }
    },
    
    /*
     * reload the versions view after publish/unpublish App
     */
    reloadVersions: function() {
        if ($("#versionsView").length > 0) {
            $("#versionsView iframe")[0].contentWindow.location.reload(true);
        }
    },
    
    /*
     * Action implementation of top panel to show export app dialog
     */
    exportApp: function() {
        JPopup.show("exportAppDialog", CustomBuilder.contextPath + "/web/console/app"+CustomBuilder.appPath+"/exportconfig?", {}, "");
    },
    
    /*
     * Convinient method to retrieve message
     */
    msg: function(key) {
        return CustomBuilder.config.msg[key];
    },
    
    resizeBuilders: function(){
        var builders = $('#builders')[0];
        // Check because in cases where e.g. Form Builder is being loaded, #builders won't be there
        if (!(builders instanceof Element)) {
            console.warn("resizeBuilders: #builders not found or not a valid DOM element.");
            return;
        }

        var rowHeight = ($(window).height() - 270) / 2;
        if ($(window).width() <= 1290) {
            rowHeight = 200;
        }
        var rowGap = parseInt(window.getComputedStyle(builders).getPropertyValue('grid-row-gap'));
        
        $(builders).find("> .builder-type").each(function(){
            var item = this;
            item.style.removeProperty('gridRowEnd');
            var height = $(item).find('ul').outerHeight() + 80;
            var rowSpan = Math.ceil((height+rowGap)/(rowHeight+rowGap));
            item.style.gridRowEnd = "span "+(rowSpan);
        });
    },
    
    showOverview : function(tool, callback) {
        
        $("#undefinedView").html('<i class="dt-loading las la-spinner la-3x la-spin" style="opacity:0.3; margin:30px;"></i>');
        if ($(".item .overview_container").length === 0) {
            $.ajax({
                type: "POST",
                url: CustomBuilder.contextPath + '/web/json/console/app' + CustomBuilder.appPath + '/builders/overview',
                dataType : "json",
                beforeSend: function (request) {
                   request.setRequestHeader(ConnectionManager.tokenName, ConnectionManager.tokenValue);
                },
                success: function(data) {
                    if (data !== undefined && data !== null) {
                        var keys = Object.getOwnPropertyNames(data);
                        for (var i = 0; i < keys.length; i++) {
                            AppBuilder.renderOverview(keys[i], data[keys[i]].data);
                        }
                        
                        //render a toogle for show/hide no data record
                        $("#builder_canvas .canvas-header").append(' <a id="toogle_no_overview_data"><i class="las la-check-square"></i> '+get_cbuilder_msg('abuilder.hideNoDataItems')+'</a>');

                        $("#toogle_no_overview_data").off("click").on("click", function(){
                            $("#builders").toggleClass("show_overview_no_data");
                            $(this).find("i.las").toggleClass("la-check-square").toggleClass("la-stop");
                            
                            setTimeout(function(){
                                AppBuilder.resizeBuilders();
                            }, 10);
                            return false;
                        });
                        
                        //show details in popup dialog with edit link
                        var codeEditorField;
                        var showDetail = function(detailLink) {
                            var frameBody = $($("iframe#overview_data_more_detail")[0].contentWindow.document).find("body");
                            
                            //set title with builder name & item name
                            var title = $(detailLink).closest('.builder-type').find("> .builder-title").text() + " : ";
                            title += $(detailLink).closest(".item").find("> .item-link > .item-label").text() + " ";
                            $(frameBody).find("#main-body-header").text(title);
                            
                            //edit link
                            var pathLink = $(detailLink).prev().attr("href");
                            $(frameBody).find("#main-body-header").append(' <a class="btn edit_link" style="margin:0px 15px;padding:5px 10px; font-size:70%; vertical-align: middle; line-height: normal;"><i class="fas fa-pen-to-square" aria-hidden="true"></i> '+get_cbuilder_msg('ubuilder.edit')+'</a>');
                            $(frameBody).find("#main-body-header .edit_link").on("click", function(){
                                CustomBuilder.ajaxRenderBuilder(pathLink);
                                return false;
                            });
                            
                            //adjust width & height
                            var width = UI.getPopUpWidth("");
                            var height = UI.getPopUpHeight("");
                            $("iframe#overview_data_more_detail").css("width", width + "px");
                            $("iframe#overview_data_more_detail").css("height", height + "px");
                            $(frameBody).find("#main-body-content")[0].style.setProperty("height", (height - 53) + "px", "important");
                            
                            if (codeEditorField) {
                                codeEditorField.destroy();
                                codeEditorField = null;
                            }

                            //create code editor to show code
                            $(frameBody).find("#main-body-content").html('<div id="code_detail" name="code_detail" class="code-editor" style="width:100%; height:100%"></div>');

                            var $codeDetail = $(frameBody).find("#main-body-content #code_detail");
                            var content = $(detailLink).find(".more_detail_content").text();
                            var frameWindow = $("iframe#overview_data_more_detail")[0].contentWindow;
                            var isDark = CustomBuilder.systemTheme === 'dark';
                            codeEditorField = frameWindow.initCM6Editor($codeDetail[0], content, "html", isDark);
                            codeEditorField.dispatch({
                                effects: frameWindow.cm.StateEffect.appendConfig.of(
                                    frameWindow.cm.EditorState.readOnly.of(true)
                                )
                            });
                            //show the popup
                            JPopup.dialogboxes["overview_data_more_detail"].show();
                            UI.adjustPopUpDialog(JPopup.dialogboxes["overview_data_more_detail"]);

                            // Add necessary padding
                            var headerHeight = $(frameBody).find("#main-body-header").outerHeight();
                            var mainBodyHeight = $(frameBody).find("#main-body-content").outerHeight() - headerHeight;
                            $(frameBody).css("padding-top", headerHeight + 'px');
                            codeEditorField.refresh();
                        };
                        
                        $("#builders")
                            .off("click.overviewDetail", ".overview_data .more_detail")
                            .on("click.overviewDetail", ".overview_data .more_detail", function(){
                                var detailLink = $(this);
                                if ($("iframe#overview_data_more_detail").length === 0) {
                                    JPopup.create("overview_data_more_detail", "", "", "");
                                    $("iframe#overview_data_more_detail")[0].src = CustomBuilder.contextPath+'/builder/popup.jsp';
                                    $("iframe#overview_data_more_detail").on("load", function(){
                                        var frameHtml = $($("iframe#overview_data_more_detail")[0].contentWindow.document).find("html");
                                        var frameBody = $($("iframe#overview_data_more_detail")[0].contentWindow.document).find("body");
                                        $(frameBody).find("#main-body-content").css("padding", "0px");
                                        
                                        //Set builder theme
                                        const theme = $("body").attr("builder-theme");
                                        $(frameBody).attr('builder-theme', theme);
                                        $(frameHtml).attr('builder-theme', theme);

                                        var frameWindow = $("iframe#overview_data_more_detail")[0].contentWindow;
                                        if (typeof frameWindow.initCM6Editor === "function") {
                                            showDetail(detailLink);
                                        }
                                    });
                                } else {
                                    showDetail(detailLink);
                                }
                            });
                        
                        if (callback) {
                            callback();
                        } else {
                            AppBuilder.afterRenderOverview(tool);
                        }
                    }
                }
            });
        } else {
            if (callback) {
                callback();
            } else {
                AppBuilder.afterRenderOverview(tool);
            }
        }
    },
    
    renderOverview : function(key, data) {
        var ids = key.split(":"); // bulderType:id
        var item = $('.item[data-builder-type="'+ids[0]+'"][data-id="'+ids[1]+'"]');
        
        $(item).find('.overview_container').remove();
        
        $(item).append('<ul class="overview_container"></ul>');
        var container = $(item).find(".overview_container");
        
        //clear search
        $(".clear-backspace").hide();
        $(".clear-backspace").prev("input").val("");
        $("#builder_canvas").find("li.item").show();
        $("#builder_canvas").find("li.item .overview_data").removeClass("active_data search_hide").show();
        
        var url = $(item).find('.item-link').attr("href");
        
        for (var i = 0; i < data.length; i++) {
            var li = $('<li class="overview_data" data-tool="'+data[i].tool+'"></li>');
            var label = data[i].label;
            if (label === undefined || label === null || label === "") {
                if (data[i].content.indexOf("\n") === -1) {
                    label = data[i].content;
                    data[i].content = "";
                } else {
                    var tempContent = data[i].content.trim();
                    var index = tempContent.indexOf("\n"); //show only first line
                    if (index !== -1) {
                        label = tempContent.substring(0, index);
                    }
                    if (label === "") {
                        label = tempContent.substring(0, 80);
                    } else if (label.length > 80) {
                        label = label.substring(0, 80);
                    }
                }
            }
            
            var pathUrl = url;
            if (pathUrl.indexOf("#") !== -1) {
                pathUrl = pathUrl.substring(0, pathUrl.indexOf("#")) + '?overview_path='+encodeURIComponent(data[i].path) + pathUrl.substring(pathUrl.indexOf("#"));
            } else {
                pathUrl += '?overview_path='+encodeURIComponent(data[i].path);
            }
            
            var badge = "";
            if (data[i].badge !== null && data[i].badge !== undefined && data[i].badge !== "") {
                var badgeColor = (data[i].badgeColor !== null && data[i].badgeColor !== undefined && data[i].badgeColor !== "")?data[i].badgeColor:"#17a2b8";
                
                badge = '<span class="badge" style="border:1px solid;font-size:60%;display:inline-block;font-weight:900;vertical-align:middle; color:'+badgeColor+';border-color:'+badgeColor+';">'+UI.escapeHTML(data[i].badge)+'</span> ';
            }
            
            li.append('<a class="path_link" href="'+pathUrl+'" target="_self">'+ badge + UI.escapeHTML(label)+'</a>');
            
            if (data[i].content !== undefined && data[i].content !== null && data[i].content !== "" && data[i].content !== label) {
                li.append('<a class="more_detail"><i class="las la-comment"></i><div class="more_detail_content" style="max-height:500px;">'+UI.escapeHTML(data[i].content)+'</div></a>');
            }
            if (data[i].isError) {
                li.addClass("error");
            }
            
            container.append(li);
        }
        
        container.append('<li class="overview_data no_record">'+get_cbuilder_msg('abuilder.noDataFound')+'</li>');
    },
    
    /**
     * Convert space, newline & tab char to HTML
     */
    prettyFormat : function (content) {
        content = content.replaceAll('\n', '<br/>');
        content = content.replaceAll(' ', '&nbsp;');
        content = content.replaceAll('\t', '&nbsp;&nbsp;&nbsp;&nbsp;');
        
        return content;
    },
    
    afterRenderOverview : function (tool) {
        $("#undefinedView").remove();
        
        $("body").addClass("overview_view");
        $('.item .overview_container .overview_data').hide();
        
        $('.item .overview_container').each(function(){
            if ($(this).find('.overview_data[data-tool="'+tool+'"]').length > 0) {
                $(this).find('.overview_data[data-tool="'+tool+'"]').addClass("active_data").show();
            } else {
                $(this).find('.overview_data.no_record').show();
                $(this).closest(".item").addClass("no_overview_data");
            }
        });
        
        $(".item .overview_container").show();
        
        AppBuilder.resizeBuilders();
    },
    
    overviewViewBeforeClosed : function() {
        $("#undefinedView").remove();
        $('.item').removeClass("no_overview_data");
        $(".item .overview_container").hide();
        $('.item .overview_container .overview_data').hide();
        $("body").removeClass("overview_view");
        
        //clear search
        $(".clear-backspace").hide();
        $(".clear-backspace").prev("input").val("");
        $("#builder_canvas").find("li.item").show();
        $("#builder_canvas").find("li.item .overview_data").removeClass("active_data search_hide").show();
        
        setTimeout(function(){
            AppBuilder.resizeBuilders();
        }, 100);
    },
    
    overviewMapViewInit : function(view) {
        var header = $(view).prev();
        $(header).html("");
        $(header).append('<i class="dt-loading las la-spinner la-3x la-spin" style="opacity:0.3; position:absolute; z-index:2000; margin:30px;"></i>');
        $(header).append('<div class="sticky-buttons" style="z-index:3;"><button id="mmCollapseAll" class="btn button btn-secondary">'+get_cbuilder_msg('cbuilder.collapseAll')+'</button> <button id="mmExpandAll" class="btn button btn-secondary">'+get_cbuilder_msg('cbuilder.expandAll')+'</button> <button id="mmScreenshot" class="btn button btn-secondary" style="display:none;">'+get_cbuilder_msg('cbuilder.screenshot')+'</button></div>');
            
            $(view).html("");
            $(view).attr("id", "jsmind_container");
            $(view).css("overflow", "auto");
            $(view).css("padding", "0px");
            
            loadCSS(CustomBuilder.contextPath + "/js/jsmind/jsmind.css");
            loadScript(CustomBuilder.contextPath + "/js/jsmind/dom-to-image.min.js");
        loadScript(CustomBuilder.contextPath + "/js/jsmind/jsmind.js", function(){
            loadScript(CustomBuilder.contextPath + "/js/jsmind/jsmind.screenshot.js", function(){
                //load overview data first before render the map
                AppBuilder.showOverview("", function(){
                    setTimeout(function(){
                        $('.item .overview_container .overview_data').hide();
                        var name = $("#builderElementName .title").text();

                        var childs = [];

                        //loop all builders
                        $("#builders .builder-type").each(function(){
                            if ($(this).find('.ul-wrapper ul li.item').length > 0) {
                                var id = $(this).data("builder-type");
                                var title = $(this).find('.builder-title').text();
                                var color = $(this).find('.builder-title .icon').css("background-color");
                                if (CustomBuilder.systemTheme === 'light' || CustomBuilder.systemTheme === 'dark') { //support builder theme
                                    color = $(this).find('.builder-title .icon').css("color");
                                }
                                var icon = $(this).find('.builder-title .icon').html().replace('<i', '<i style="color:'+color+';"');

                                var items = [];
                                
                                //loop items
                                $(this).find('.ul-wrapper ul li.item').each(function(){
                                    var item = $(this);
                                    var itemId = id + "_" + $(this).data("id");
                                    var itemTitle = $(this).find('.item-label').text();
                                    var itemUrl = $(this).find('a.item-link').attr("href");
                                    
                                    var nodes = [];

                                    //loop overview plugins
                                    $("#builderToolbar .advanced-tools [data-overview]").each(function(){
                                        var overviewId = itemId + $(this).attr("id");
                                        var overviewClass = $(this).data("overview");
                                        var overviewTitle = $(this).html() + " " + $(this).attr("title");
                                        if ($(item).find('.overview_container .overview_data[data-tool="'+overviewClass+'"]').length > 0) {
                                            var overviews = [];
                                            
                                            //loop overview data
                                            var i = 0;
                                            $(item).find('.overview_container .overview_data[data-tool="'+overviewClass+'"]').each(function(){
                                                var dataLabel = $(this).find('a.path_link').html();
                                                var dataUrl = $(this).find('a.path_link').attr("href");
                                                
                                                overviews.push({
                                                    "id" : overviewId+"_"+i++,
                                                    "topic" : '<a href="'+dataUrl+'">' + dataLabel + '</a>',
                                                    "data" : {},
                                                    "direction" : "right",
                                                    "expanded" : false
                                                });
                                            });

                                            nodes.push({
                                                "id" : overviewId,
                                                "topic" : overviewTitle,
                                                "data" : {},
                                                "direction" : "right",
                                                "children" : overviews,
                                                "expanded" : false
                                            });
                                        }
                                    });

                                    items.push({
                                        "id" : itemId,
                                        "topic" : icon + ' <a href="'+UI.escapeHTML(itemUrl).replace(/"/g, '&quot;')+'">' + UI.escapeHTML(itemTitle) + '</a>',
                                        "data" : {},
                                        "direction" : "right",
                                        "children" : nodes,
                                        "expanded" : false
                                    });
                                });

                                var node = {
                                    "id" : id,
                                    "topic" : icon + title,
                                    "data" : {},
                                    "direction" : "right",
                                    "children" : items,
                                    "expanded" : false
                                };
                                
                                childs.push(node);
                            }
                        });
                        
                        var mind = {
                            "meta":{
                                "name":CustomBuilder.appId,
                                "author":"joget.com",
                                "version":"0.2"
                            },
                            "format":"node_tree",
                            "data":{
                                "id" : CustomBuilder.appId,
                                "topic" : name,
                                "children" : childs
                            }
                        };
                        
                        var options = {                     
                            container:'jsmind_container',   
                            editable:true,                  
                            theme:'clouds',
                            view:{
                                hmargin:200,
                                vmargin:100,
                                line_width:1
                            },
                            layout:{
                                hspace:50
                            }
                        };
                        if (CustomBuilder.systemTheme === 'dark') { //support builder theme
                            options['theme'] = 'asphalt';
                        }
                        var jm = new jsMind(options);
                        jm.show(mind);

                        //buttons handling
                        $("#mmCollapseAll").off("click").on("click", function(){
                            jm.collapse_all();
                        });

                        $("#mmExpandAll").off("click").on("click", function(){
                            jm.expand_all();
                        });

                        //prepare for screenshot
                        //Note: screenshot is an experimental feature of jsmind
                        $("#mmScreenshot").off("click").on("click", function(){
                            jm.shoot();
                        });
                        $("#mmScreenshot").show();

                        //disable further editing
                        jm.disable_edit();

                        //remove loading icon
                        $(header).find(".dt-loading").remove();
                    }, 200);    
                });
            });
        });
    },
    
    /*
     * remove dynamically added items    
     */            
    unloadBuilder : function() {
        $(".advanced-tools [data-overview], #overviewmap-btn").remove();
        $("#unpublish-btn, #publish-btn, #versions-btn, #app-info").remove();
        $("#design-btn").attr("title", get_cbuilder_msg("cbuilder.design")).find("span").text(get_cbuilder_msg("cbuilder.design"));
        $("#export-btn").parent().remove();
        $('#save-btn').show();
        $('.btn-group.tool').css('display', 'inline-block');
        $("#builder_canvas").css("opacity", "1");
        $(window).off("resize.appbuilder");
    },
    
    /*
     * download all the missing plugins from marketplace 
     */
    downloadFromMarketplace : function(btn) {
        var container = $(btn).closest(".error");
        if ($(container).find(".marketplace-plugin").length > 0) {
            UI.confirm(get_cbuilder_msg('cbuilder.seamless.marketplace.confirmPluginInstallation'),
                () => {
                    $(btn).prop("disabled", true).append(' <i class="las la-spinner la-spin" ></i>');
                    $(container).find(".marketplace-plugin").append(' <i class="las la-spinner la-spin" ></i>');
                    
                    var installUrl = CustomBuilder.contextPath + "/web/json/apps/install";
                    $(container).find(".marketplace-plugin").each(function(){
                        var link = $(this);
                        
                        var installCallback = {
                            success: function (data) {
                                CustomBuilder.showMessage(get_cbuilder_msg('cbuilder.seamless.marketplace.installed', [$(link).text()]), "success");
                                $(link).parent().remove();
                                if ($(container).find(".marketplace-plugin").length === 0) {
                                    $(btn).remove();
                                }
                                if ($(container).find("ul li").length === 0) {
                                    $(container).remove();
                                }
                            },
                            error: function (data) {
                                CustomBuilder.showMessage(get_cbuilder_msg('cbuilder.seamless.marketplace.fail', [$(link).text()]), "danger");
                                $(link).find('i.la-spinner').remove();
                            }
                        };

                        // invoke installation
                        var installParams = "url=" + encodeURIComponent(CustomBuilder.config.builder.options['marketplaceUrl']+"/jw/web/json/plugin/org.joget.marketplace.ProtectedAppUpload/service?action=download&id=" + link.data('id'));
                        ConnectionManager.post(installUrl, installCallback, installParams);
                    }); 
                }, {
                    confirmButtonClass: 'dialog-btn-primary',
                }
            );             
        }
    },

    /*
     * Show a warning when a newer version of this app exists than the one being edited
     */
    showVersionWarning: function () {
        // Get current app ID and version from App Builder context
        var appId = CustomBuilder.appId;
        var currentVersion = CustomBuilder.appVersion;

        // Fetch all versions of the current app
        $.getJSON(
            CustomBuilder.contextPath + '/web/json/console/app/' + appId + '/version/list',
            function (resp) {
                // Exit if API response is invalid or empty
                if (!resp || !resp.data || !resp.data.length) return;

                // Store the highest version number (published or not)
                var latest = resp.data[0];
                var latestVersion = resp.data[0].version;

                // Find the latest version (latest)
                for (var i = 0; i < resp.data.length; i++) {
                    if (parseInt(resp.data[i].version) > parseInt(latestVersion)) {
                        latest = resp.data[i];
                        latestVersion = resp.data[i].version;
                    }
                }

                // No latest found
                if (!latest) return;

                // User is on the latest version
                if (latest.version === currentVersion) return;

                // User chose "Do not remind me again" for this exact version
                if (AppBuilder.isVersionWarningMuted(latest)) return;

                // Remove existing version warning to avoid duplicates
                $('#version-global-banner').remove();

                // "published" is "" for unpublished versions, so only say "unpublished" when it is true
                var messageKey = latest.published ? "abuilder.warning.version.message" : "abuilder.warning.version.message.unpublished";
                var closeLabel = get_cbuilder_msg("cbuilder.close");

                // Create the warning dialog: header (icon, title, close), message, footer (checkbox, button)
                var banner = $(
                    '<div id="version-global-banner">' +
                        '<div class="version-warning-dialog" role="alertdialog" aria-modal="true" tabindex="-1" aria-labelledby="version-warning-title" aria-describedby="version-warning-text">' +
                            '<div class="version-warning-header">' +
                                '<i class="fas fa-exclamation-triangle" aria-hidden="true"></i>' +
                                '<strong id="version-warning-title">' + get_cbuilder_msg("abuilder.warning.version") + '</strong>' +
                                '<button type="button" id="dismiss-version-alert" title="' + closeLabel + '" aria-label="' + closeLabel + '"><i class="las la-times" aria-hidden="true"></i></button>' +
                            '</div>' +
                            '<p id="version-warning-text">' + get_cbuilder_msg(messageKey).replace("{0}", latest.version) + '</p>' +
                            '<div class="version-warning-footer">' +
                                '<label><input type="checkbox" id="version-warning-mute"/> ' + get_cbuilder_msg("abuilder.warning.version.dontRemind") + '</label>' +
                                '<button type="button" id="open-latest-version-btn">' + get_cbuilder_msg("abuilder.warning.version.latest") + '</button>' +
                            '</div>' +
                        '</div>' +
                    '</div>'
                );

                // Append the warning to the page
                $('body').append(banner);

                banner.find('.version-warning-dialog').trigger('focus');

                $('#version-warning-mute').val(AppBuilder.getVersionWarningMuteValue(latest));

                // Handle click on "Latest" button to navigate to newest version
                $('#open-latest-version-btn').on('click', function () {
                    AppBuilder.rememberVersionWarningChoice();
                    $('#version-global-banner').remove();
                    window.location.href =
                        CustomBuilder.contextPath +
                        '/web/console/app/' +
                        appId +
                        '/' +
                        latest.version +
                        '/builders';
                });
            }
        ).fail(function(jqXHR, textStatus, errorThrown) {
            // Remove existing version warning to avoid duplicates
            $('#version-global-banner').remove();

            var closeLabel = get_cbuilder_msg("cbuilder.close");
            var banner = $(
                '<div id="version-global-banner" class="error">' +
                    '<div class="version-warning-dialog" role="alertdialog" aria-modal="true" tabindex="-1" aria-labelledby="version-warning-title">' +
                        '<div class="version-warning-header">' +
                            '<i class="fas fa-exclamation-triangle" aria-hidden="true"></i>' +
                            '<strong id="version-warning-title">' + get_cbuilder_msg("abuilder.warning.version.error") + '</strong>' +
                            '<button type="button" id="dismiss-version-alert" title="' + closeLabel + '" aria-label="' + closeLabel + '"><i class="las la-times" aria-hidden="true"></i></button>' +
                        '</div>' +
                    '</div>' +
                '</div>'
            );

            // Append the warning to the page
            $('body').append(banner);

            banner.find('.version-warning-dialog').trigger('focus');
        }).always(function() {
            // Handle dismiss button to save the "Do not remind me again" choice, then hide and remove the warning
            $('#dismiss-version-alert').on('click', function () {
                AppBuilder.rememberVersionWarningChoice();
                $('#version-global-banner').fadeOut(150, function () {
                    $(this).remove();
                });
            });
        });
    },

    /*
     * Identify one specific version: its number plus creation date, so a re-created number does not match
     */
    getVersionWarningMuteValue: function (latest) {
        return latest.version + "|" + latest.dateCreated;
    },

    /*
     * Local storage key for the version warning's "Do not remind me again", one per app
     */
    getVersionWarningMuteKey: function () {
        return "customBuilder_app.versionWarningMuted." + CustomBuilder.appId;
    },

    /*
     * Check whether the user muted the version warning for this exact version (number + creation date)
     */
    isVersionWarningMuted: function (latest) {
        try {
            return $.localStorage.getItem(AppBuilder.getVersionWarningMuteKey()) === AppBuilder.getVersionWarningMuteValue(latest);
        } catch (e) {
            return false;
        }
    },

    /*
     * Save the "Do not remind me again" choice when its checkbox is ticked
     */
    rememberVersionWarningChoice: function () {
        var checkbox = $('#version-warning-mute');
        if (checkbox.is(':checked')) {
            try {
                $.localStorage.setItem(AppBuilder.getVersionWarningMuteKey(), checkbox.val());
            } catch (e) {
                // storage blocked: the warning still closes, it just shows again next time
            }
        }
    }
};
