// Run by ScriptSandbox on every fresh scope before a tenant script, with the time limit and allocation budget already
// active. Rhino's built-in functions run in Java and never reach the instruction observer, so a single call on a huge
// array-like, string or nested structure could run or allocate without bound. Every built-in that loops over its input
// or builds a result from it is wrapped here so that it never sees a script-controlled object: strings are coerced to
// plain strings once and measured, array methods run on a real array (an array-like is copied once, reading its length
// once), and argument lists are copied the same way, so a getter cannot report a small size to the check and a huge one
// to the built-in. Inputs and results above MAX are refused. The built-ins that recurse into nested values are
// reimplemented here in script, where the observer sees every step. The originals stay inside this function, and the
// wrappers only call functions captured here, so a script cannot reach an original or redirect a wrapper.
(function (global) {
    var MAX = 1000000;
    var MAX_OUTPUT = 10000000;
    var rapply = Reflect.apply, rconstruct = Reflect.construct;
    var toNumber = Number, toObject = Object, stringOf = String, floor = Math.floor, isArray = Array.isArray;
    var StringObject = String, NumberObject = Number;
    var numberValueOf = Number.prototype.valueOf, booleanValueOf = Boolean.prototype.valueOf;
    var arrayJoin = Array.prototype.join, objectCreate = Object.create;
    var defineProperty = Object.defineProperty, getOwnPropertyNames = Object.getOwnPropertyNames;
    var getOwnPropertyDescriptor = Object.getOwnPropertyDescriptor;
    var objectToString = Object.prototype.toString, regExpExec = RegExp.prototype.exec;
    var stringValueOf = String.prototype.valueOf;
    var iteratorSymbol = Symbol.iterator, spreadableSymbol = Symbol.isConcatSpreadable;
    var Refused = RangeError, NotCallable = TypeError;
    // Java classes for telling wrapped Java values apart, captured before any tenant code runs
    var JavaObject = java.lang.Object, JavaNumber = java.lang.Number, JavaBoolean = java.lang.Boolean, JavaCharSequence = java.lang.CharSequence;
    // compiles and runs eval and Function sources in Java, exactly as checked there (see ScriptSandbox.compile)
    var sourceRun = global.__sandboxSourceRun;
    delete global.__sandboxSourceRun;
    // whether a locale tag names a locale the server provides (see guardLocales)
    var knownLocaleTag = global.__sandboxKnownLocaleTag;
    delete global.__sandboxKnownLocaleTag;

    function tooLarge() {
        throw new Refused('Value too large for a sandboxed script');
    }

    function check(n, max) {
        if (n > (max || MAX)) {
            tooLarge();
        }
        return n;
    }

    function toLength(v) {
        var n = toNumber(v);
        return n > 0 ? floor(n) : 0;
    }

    function isObject(v) {
        return v !== null && (typeof v === 'object' || typeof v === 'function');
    }

    // a real RegExp: the native exec throws for anything else, whatever its prototype or own properties say. Run on
    // '' (instant for any pattern), restoring lastIndex, which a real RegExp holds as a plain data property.
    function isRegExp(v) {
        if (!isObject(v)) {
            return false;
        }
        var lastIndex;
        try {
            lastIndex = v.lastIndex;
            rapply(regExpExec, v, ['']);
        } catch (e) {
            return false;
        }
        v.lastIndex = lastIndex;
        return true;
    }

    // a primitive for an object argument (valueOf, then toString), like the built-ins' own conversion; functions and
    // real RegExps are passed on as they are, and a wrapped Java value becomes the number, boolean or string Rhino
    // would convert it to
    function primitive(v) {
        if (!isObject(v) || typeof v === 'function' || isRegExp(v)) {
            return v;
        }
        if (v instanceof JavaObject) {
            if (v instanceof JavaNumber) {
                return toNumber(v);
            }
            if (v instanceof JavaBoolean) {
                return stringOf(v) === 'true';
            }
            return stringOf(v);
        }
        // a String object holding a long lazily concatenated string is measured first: its valueOf would build the
        // whole string in one step. Whatever the object reports, the primitive it converts to is measured again.
        if (toNumber(v.length) > MAX) {
            tooLarge();
        }
        var valueOf = v.valueOf, toStr = v.toString;
        if (typeof valueOf !== 'function' && typeof toStr !== 'function') {
            return v;
        }
        var p = (typeof valueOf === 'function') ? rapply(valueOf, v, []) : v;
        if (isObject(p) && typeof toStr === 'function') {
            p = rapply(toStr, v, []);
        }
        if (isObject(p)) {
            throw new NotCallable('Cannot convert object to primitive value');
        }
        return p;
    }

    // the value of a string or String object (whose value cannot change), or undefined for anything else
    function stringValue(v) {
        if (typeof v === 'string') {
            return v;
        }
        if (!isObject(v)) {
            return undefined;
        }
        // measured before valueOf, which would build a long lazily concatenated string in one step (an object of any
        // kind reporting more than MAX is refused)
        if (toNumber(v.length) > MAX) {
            tooLarge();
        }
        try {
            return rapply(stringValueOf, v, []);
        } catch (e) {
            return undefined;
        }
    }

    // arguments passed on unchanged, with every string or String object among them measured
    function measureStrings(self, args) {
        var s = stringValue(self);
        if (s !== undefined) {
            check(s.length);
        }
        for (var k = 0; k < args.length; k++) {
            s = stringValue(args[k]);
            if (s !== undefined) {
                check(s.length);
            }
        }
        return args;
    }

    // a plain, measured string. A string is measured before anything reads it as a whole: String() of a long lazily
    // concatenated string would build it in one step.
    function plainString(v) {
        var p = primitive(v);
        if (typeof p === 'string') {
            check(p.length);
            return p;
        }
        var s = stringOf(p);
        check(s.length);
        return s;
    }

    // arguments as primitives, strings measured
    function plainArgs(args) {
        var out = [];
        for (var k = 0; k < args.length; k++) {
            var p = primitive(args[k]);
            if (typeof p === 'string') {
                check(p.length);
            }
            out[k] = p;
        }
        return out;
    }

    // a real array: itself, or a copy of an array-like made reading its length once
    function realArray(v) {
        if (isArray(v)) {
            check(v.length);
            return v;
        }
        var o = toObject(v);
        var n = check(toLength(o.length));
        var a = [];
        a.length = n;
        for (var k = 0; k < n; k++) {
            if (k in o) {
                a[k] = o[k];
            }
        }
        return a;
    }

    function setValue(owner, name, value) {
        var d = getOwnPropertyDescriptor(owner, name);
        defineProperty(owner, name, {
            value: value,
            writable: d ? d.writable : true,
            enumerable: d ? d.enumerable : false,
            configurable: d ? d.configurable : true
        });
    }

    // replaces owner[name] with make(original, name) when it is a writable function (ScriptSandbox's own fixed
    // String.prototype entry is left alone)
    function replace(owner, name, make) {
        var d = getOwnPropertyDescriptor(owner, name);
        if (d && typeof d.value === 'function' && d.writable !== false) {
            setValue(owner, name, make(d.value, name));
        }
    }

    function replaceAll(owner, make, skip) {
        var names = getOwnPropertyNames(owner);
        for (var k = 0; k < names.length; k++) {
            if (names[k] !== 'constructor' && !(skip && skip.hasOwnProperty(names[k]))) {
                replace(owner, names[k], make);
            }
        }
    }

    function remove(owner, name) {
        if (owner !== null && owner !== undefined) {
            try {
                delete owner[name];
            } catch (e) {
                // non-configurable: leave it
            }
        }
    }

    // Rhino and legacy extensions a format or condition never needs: source decompilers, E4X, Java adapters,
    // continuations, typed arrays (one call allocates a buffer of any size), Proxy (a trap could answer a size check
    // one way and the built-in another), BigInt (arithmetic is one uninterruptible call) and the legacy Iterator (a
    // native for…in over any object)
    var removed = ['uneval', 'isXMLName', 'XML', 'XMLList', 'Namespace', 'QName', 'Script', 'Continuation',
        'JavaAdapter', 'getClass', 'ArrayBuffer', 'SharedArrayBuffer', 'DataView', 'Atomics', 'Int8Array', 'Uint8Array',
        'Uint8ClampedArray', 'Int16Array', 'Uint16Array', 'Int32Array', 'Uint32Array', 'Float32Array', 'Float64Array',
        'BigInt64Array', 'BigUint64Array', 'Proxy', 'BigInt', 'Iterator', 'StopIteration'];
    var i;
    for (i = 0; i < removed.length; i++) {
        remove(global, removed[i]);
    }
    // toSource recurses into nested values in Java. The LiveConnect package roots are skipped: reading a property of
    // one looks up a Java package or class of that name.
    var javaRoots = {Packages: 1, java: 1, javax: 1, org: 1, com: 1, edu: 1, net: 1, JavaImporter: 1, JavaException: 1};
    var globals = getOwnPropertyNames(global);
    for (i = 0; i < globals.length; i++) {
        if (javaRoots.hasOwnProperty(globals[i])) {
            continue;
        }
        var g = global[globals[i]];
        if (g !== null && (typeof g === 'object' || typeof g === 'function')) {
            remove(g, 'toSource');
            if (typeof g === 'function' && g.prototype !== null && typeof g.prototype === 'object') {
                remove(g.prototype, 'toSource');
            }
        }
    }
    remove(Object.prototype, 'toSource');

    var AP = Array.prototype, SP = String.prototype;
    var joining = [];

    function isJoining(o) {
        for (var k = 0; k < joining.length; k++) {
            if (joining[k] === o) {
                return true;
            }
        }
        return false;
    }

    // Array.prototype.join in script: each element's toString runs as script, and a cyclic reference joins as '' (as
    // in other engines; Rhino's own join repeats one level first)
    function join(sep, local) {
        var o = toObject(this);
        if (isJoining(o)) {
            return '';
        }
        var n = check(toLength(o.length));
        sep = (sep === undefined) ? ',' : plainString(sep);
        joining[joining.length] = o;
        try {
            var out = '';
            for (var k = 0; k < n; k++) {
                if (k > 0) {
                    out += sep;
                }
                var v = o[k];
                if (v !== null && v !== undefined) {
                    v = local ? v.toLocaleString() : v;
                    out += (typeof v === 'string') ? v : stringOf(v);
                }
                check(out.length, MAX_OUTPUT);
            }
            return out;
        } finally {
            joining.length = joining.length - 1;
        }
    }

    function flatInto(out, src, depth) {
        var n = check(toLength(src.length));
        for (var k = 0; k < n; k++) {
            if (k in src) {
                var v = src[k];
                if (depth > 0 && isArray(v)) {
                    flatInto(out, v, depth - 1);
                } else {
                    out[out.length] = v;
                    check(out.length);
                }
            }
        }
        return out;
    }

    // every other Array.prototype method runs on a real array: the array itself, or a copy of an array-like. A method
    // that changes its array changes the copy, which is then written back to the array-like, so it sees the change as
    // it would without the guard (Array.prototype.shift.call(arguments), say).
    // 2: the native method also sets length
    var mutators = {push: 2, pop: 2, shift: 2, unshift: 2, splice: 2, reverse: 1, sort: 1, fill: 1, copyWithin: 1};
    function writeBack(o, a, before, setsLength) {
        'use strict';
        // strict, so a frozen object or a string throws as the native method would
        var n = check(a.length);
        for (var k = 0; k < n; k++) {
            if (k in a) {
                o[k] = a[k];
            } else {
                delete o[k];
            }
        }
        for (k = n; k < before; k++) {
            delete o[k];
        }
        if (setsLength) {
            o.length = n;
        }
    }
    replaceAll(AP, function (orig, name) {
        var mutates = mutators.hasOwnProperty(name), setsLength = mutates && mutators[name] === 2;
        return function () {
            if (!mutates || isArray(this)) {
                return rapply(orig, realArray(this), arguments);
            }
            var o = toObject(this), a = realArray(o), before = a.length;
            var result = rapply(orig, a, arguments);
            writeBack(o, a, before, setsLength);
            return (result === a) ? o : result;
        };
    });
    // array iterators in script: a native one re-reads the length on every step, so an iterator taken from a small
    // array whose length is then raised would let a native consumer drain billions of entries in one call
    function arrayIterator(o, kind) {
        var index = 0, done = false, it = {};
        it.next = function next() {
            if (!done) {
                var n = toLength(o.length);
                if (index < n) {
                    check(index + 1);
                    var k = index++;
                    return {value: (kind === 0) ? k : (kind === 1) ? o[k] : [k, o[k]], done: false};
                }
                done = true;
            }
            return {value: undefined, done: true};
        };
        it[iteratorSymbol] = function () {
            return this;
        };
        return it;
    }
    setValue(AP, 'keys', function keys() {
        return arrayIterator(toObject(this), 0);
    });
    setValue(AP, 'values', function values() {
        return arrayIterator(toObject(this), 1);
    });
    setValue(AP, 'entries', function entries() {
        return arrayIterator(toObject(this), 2);
    });
    setValue(AP, iteratorSymbol, AP.values);
    setValue(AP, 'join', function join_(sep) {
        return rapply(join, this, [sep, false]);
    });
    setValue(AP, 'toLocaleString', function toLocaleString() {
        return rapply(join, this, [',', true]);
    });
    setValue(AP, 'toString', function toString() {
        var f = this.join;
        return (typeof f === 'function') ? rapply(f, this, []) : rapply(objectToString, this, []);
    });
    setValue(AP, 'flat', function flat(depth) {
        var d = (depth === undefined) ? 1 : toNumber(depth);
        return flatInto([], toObject(this), (d === d) ? d : 0);
    });
    setValue(AP, 'flatMap', function flatMap(fn, thisArg) {
        if (typeof fn !== 'function') {
            throw new NotCallable('flatMap callback is not a function');
        }
        var o = toObject(this), out = [];
        var n = check(toLength(o.length));
        for (var k = 0; k < n; k++) {
            if (k in o) {
                var r = rapply(fn, thisArg, [o[k], k, o]);
                if (isArray(r)) {
                    flatInto(out, r, 0);
                } else {
                    out[out.length] = r;
                    check(out.length);
                }
            }
        }
        return out;
    });
    setValue(AP, 'concat', function concat() {
        var out = [], items = [toObject(this)];
        for (var k = 0; k < arguments.length; k++) {
            items[items.length] = arguments[k];
        }
        for (k = 0; k < items.length; k++) {
            var item = items[k];
            var spread = false;
            if (isObject(item)) {
                var flag = item[spreadableSymbol];
                spread = flag !== undefined ? !!flag : isArray(item);
            }
            if (spread) {
                var a = realArray(item), base = out.length;
                check(base + a.length);
                for (var j = 0; j < a.length; j++) {
                    if (j in a) {
                        out[base + j] = a[j];
                    }
                }
                out.length = base + a.length;
            } else {
                out[out.length] = item;
                check(out.length);
            }
        }
        return out;
    });

    // every String.prototype method gets a plain, measured string as this and primitive, measured arguments
    replaceAll(SP, function (orig) {
        return function () {
            return rapply(orig, plainString(this), plainArgs(arguments));
        };
    }, {repeat: 1, padStart: 1, padEnd: 1, replace: 1, replaceAll: 1, concat: 1, valueOf: 1, toString: 1});
    replace(SP, 'repeat', function (orig) {
        return function repeat(count) {
            var s = plainString(this), c = toNumber(count);
            check(s.length * (c > 0 ? c : 0), MAX_OUTPUT);
            return rapply(orig, s, [c]);
        };
    });
    function guardPad(orig) {
        return function (length, fill) {
            var s = plainString(this), target = toNumber(length);
            check(target, MAX_OUTPUT);
            return rapply(orig, s, (fill === undefined) ? [target] : [target, plainString(fill)]);
        };
    }
    replace(SP, 'padStart', guardPad);
    replace(SP, 'padEnd', guardPad);
    function guardReplace(orig) {
        return function (pattern, replacement) {
            var s = plainString(this);
            pattern = isRegExp(pattern) ? pattern : plainString(pattern);
            if (typeof replacement !== 'function') {
                replacement = plainString(replacement);
                // at most n + 1 matches, each replaced by at most the replacement's length plus the match
                check(s.length + (s.length + 1) * replacement.length, MAX_OUTPUT);
            }
            return rapply(orig, s, [pattern, replacement]);
        };
    }
    replace(SP, 'replace', guardReplace);
    replace(SP, 'replaceAll', guardReplace);
    replace(SP, 'concat', function (orig) {
        return function concat() {
            var s = plainString(this), args = [], total = s.length;
            for (var k = 0; k < arguments.length; k++) {
                args[k] = plainString(arguments[k]);
                total += args[k].length;
            }
            check(total, MAX_OUTPUT);
            return rapply(orig, s, args);
        };
    });

    // the legacy Array.join(array, ...) / String.replace(string, ...) generics delegate to the guarded methods above;
    // the other statics get primitive, measured arguments
    function guardStatics(ctor, proto) {
        var names = getOwnPropertyNames(ctor);
        for (var k = 0; k < names.length; k++) {
            var name = names[k];
            var d = getOwnPropertyDescriptor(ctor, name);
            if (!d || typeof d.value !== 'function') {
                continue;
            }
            var method = proto[name];
            if (typeof method === 'function' && name !== 'constructor') {
                setValue(ctor, name, (function (m) {
                    return function () {
                        var args = [];
                        for (var a = 1; a < arguments.length; a++) {
                            args[args.length] = arguments[a];
                        }
                        return rapply(m, arguments[0], args);
                    };
                })(method));
            } else if (name !== 'isArray' && name !== 'of') {
                replace(ctor, name, function (orig) {
                    return function () {
                        return rapply(orig, this, plainArgs(arguments));
                    };
                });
            }
        }
    }
    guardStatics(Array, AP);
    guardStatics(String, SP);
    setValue(String, 'raw', function raw(template) {
        var strings = realArray(toObject(toObject(template).raw)), out = '';
        for (var k = 0; k < strings.length; k++) {
            out += plainString(strings[k]);
            if (k + 1 < strings.length && k + 1 < arguments.length) {
                out += plainString(arguments[k + 1]);
            }
            check(out.length, MAX_OUTPUT);
        }
        return out;
    });
    setValue(Array, 'from', function from(items, fn, thisArg) {
        if (fn !== undefined && typeof fn !== 'function') {
            throw new NotCallable('Array.from mapper is not a function');
        }
        var out = [], k = 0, v;
        var iter = isObject(items) || typeof items === 'string' ? toObject(items)[iteratorSymbol] : undefined;
        if (typeof iter === 'function') {
            var it = rapply(iter, items, []);
            for (var step = it.next(); !step.done; step = it.next()) {
                v = step.value;
                out[k] = fn ? rapply(fn, thisArg, [v, k]) : v;
                check(++k);
            }
            return out;
        }
        var a = realArray(items);
        for (k = 0; k < a.length; k++) {
            v = a[k];
            out[k] = fn ? rapply(fn, thisArg, [v, k]) : v;
        }
        return out;
    });

    // Object and Reflect statics walk an object's own keys, which for a String object means one key per character
    function guardKeyWalkers(owner) {
        replaceAll(owner, function (orig) {
            return function () {
                return rapply(orig, this, measureStrings(undefined, arguments));
            };
        }, {apply: 1, construct: 1});
    }
    guardKeyWalkers(Object);
    guardKeyWalkers(Reflect);
    // a for…in loop reads each prototype as it gets there, so a long String object put on a chain while the loop runs
    // is refused here (ScriptSandbox's for…in check walks the new prototype's chain)
    var forInCheck = ''['#sandboxForIn'];
    function guardSetPrototype(orig) {
        return function (o, proto) {
            forInCheck(proto);
            return rapply(orig, this, [o, proto]);
        };
    }
    replace(Object, 'setPrototypeOf', guardSetPrototype);
    replace(Reflect, 'setPrototypeOf', guardSetPrototype);
    var objectKeys = Object.keys;

    // built-ins that drain an iterable in Java get a real array drained here in script, step by step under the
    // observer, so no native iterator is ever run to its end inside one call
    function drain(iterable) {
        if (iterable === null || iterable === undefined) {
            return iterable;
        }
        var iter = toObject(iterable)[iteratorSymbol];
        if (typeof iter !== 'function') {
            return iterable;
        }
        var it = rapply(iter, iterable, []), out = [], k = 0;
        for (var step = it.next(); !step.done; step = it.next()) {
            out[k] = step.value;
            check(++k);
        }
        return out;
    }
    function drainFirst(args) {
        var out = [];
        for (var k = 0; k < args.length; k++) {
            out[k] = (k === 0) ? drain(args[0]) : args[k];
        }
        return out;
    }
    var promiseCombinators = ['all', 'race', 'allSettled', 'any'];
    for (i = 0; i < promiseCombinators.length; i++) {
        replace(Promise, promiseCombinators[i], function (orig) {
            return function (iterable) {
                return rapply(orig, this, [drain(iterable)]);
            };
        });
    }
    replace(Object, 'fromEntries', function (orig) {
        return function fromEntries(iterable) {
            return rapply(orig, this, [drain(iterable)]);
        };
    });
    var groupers = [Object, typeof Map === 'function' ? Map : null];
    for (i = 0; i < groupers.length; i++) {
        if (groupers[i]) {
            replace(groupers[i], 'groupBy', function (orig) {
                return function groupBy(items, fn) {
                    return rapply(orig, this, [drain(items), fn]);
                };
            });
        }
    }

    // argument lists are copied to a real array before a built-in reads them
    replace(Function.prototype, 'apply', function (orig) {
        return function apply(thisArg, args) {
            return rapply(orig, this, (args === null || args === undefined) ? [thisArg] : [thisArg, realArray(args)]);
        };
    });
    replace(Reflect, 'apply', function () {
        return function apply(target, thisArg, args) {
            return rapply(target, thisArg, realArray(args));
        };
    });
    replace(Reflect, 'construct', function () {
        return function construct(target, args, newTarget) {
            return (arguments.length > 2) ? rconstruct(target, realArray(args), newTarget) : rconstruct(target, realArray(args));
        };
    });

    // the reviver walk runs here in script: the native one lists each object's keys in one step, and a reviver can
    // put a long String object into a holder before the walk reaches it
    // as CreateDataProperty: an own data property, whatever setters or read-only properties the prototypes have; a
    // property that cannot be defined is left as it is
    function createData(o, k, v) {
        try {
            defineProperty(o, k, {value: v, writable: true, enumerable: true, configurable: true});
        } catch (e) {
            // non-configurable or not extensible
        }
    }
    function revive(holder, key, reviver) {
        var val = holder[key];
        if (isObject(val)) {
            var k, v;
            if (isArray(val)) {
                var n = check(toLength(val.length));
                for (k = 0; k < n; k++) {
                    v = revive(val, stringOf(k), reviver);
                    if (v === undefined) {
                        delete val[k];
                    } else {
                        createData(val, stringOf(k), v);
                    }
                }
            } else {
                var keys = objectKeys(val);
                for (var j = 0; j < keys.length; j++) {
                    v = revive(val, keys[j], reviver);
                    if (v === undefined) {
                        delete val[keys[j]];
                    } else {
                        createData(val, keys[j], v);
                    }
                }
            }
        }
        return rapply(reviver, holder, [key, val]);
    }
    replace(JSON, 'parse', function (orig) {
        return function parse(text, reviver) {
            var value = rapply(orig, this, [plainString(text)]);
            if (typeof reviver !== 'function') {
                return value;
            }
            return revive({'': value}, '', reviver);
        };
    });
    // A property list controls traversal order and includes inherited and non-enumerable keys. A filtering replacer
    // cannot preserve that contract; traverse in script so shared/deep graphs still reach the instruction observer.
    function stringifyListed(orig, value, list, space) {
        var chunks = [], ancestors = [], total = 0, visited = 0, gap = '';
        if (typeof space === 'number') {
            for (var n = 0; n < 10 && n < floor(space); n++) { gap += ' '; }
        } else if (typeof space === 'string') {
            gap = space;
        }
        function emit(s) {
            total = check(total + s.length, MAX_OUTPUT);
            defineProperty(chunks, stringOf(chunks.length), {value: s, writable: true, enumerable: true, configurable: true});
        }
        function quote(s) {
            check(s.length);
            return rapply(orig, JSON, [s]);
        }
        function write(holder, key, indent, depth, prefix) {
            check(++visited);
            check(depth, 256);
            var v = holder[key];
            if (isObject(v)) {
                var toJSON = v.toJSON;
                if (typeof toJSON === 'function') { v = rapply(toJSON, v, [key]); }
            }
            var sv = stringValue(v);
            if (sv !== undefined) {
                v = sv;
            } else if (v instanceof JavaCharSequence || v instanceof JavaNumber || v instanceof JavaBoolean) {
                // a wrapped Java string, number or boolean is a plain value, as in the unlisted path
                v = primitive(v);
            } else if (isObject(v)) {
                try { v = rapply(numberValueOf, v, []); }
                catch (numberError) {
                    try { v = rapply(booleanValueOf, v, []); }
                    catch (booleanError) { /* ordinary object */ }
                }
            }
            var type = typeof v;
            if (type === 'undefined' || type === 'function' || type === 'symbol') { return false; }
            emit(prefix);
            if (v === null || type === 'number' || type === 'boolean' || type === 'string') {
                emit(type === 'string' ? quote(v) : rapply(orig, JSON, [v]));
                return true;
            }
            for (var a = 0; a < ancestors.length; a++) {
                if (ancestors[a] === v) { throw new NotCallable('Cyclic value'); }
            }
            defineProperty(ancestors, stringOf(ancestors.length), {value: v, writable: true, enumerable: true, configurable: true});
            var array = isArray(v), length = array ? check(toLength(v.length)) : list.length;
            var nextIndent = indent + gap, count = 0;
            emit(array ? '[' : '{');
            for (var i = 0; i < length; i++) {
                var name = array ? stringOf(i) : list[i];
                var lead = (count ? ',' : '') + (gap ? '\n' + nextIndent : '');
                if (!array) { lead += quote(name) + (gap ? ': ' : ':'); }
                if (write(v, name, nextIndent, depth + 1, lead)) {
                    count++;
                } else if (array) {
                    emit(lead + 'null'); count++;
                }
            }
            if (count && gap) { emit('\n' + indent); }
            emit(array ? ']' : '}');
            ancestors.length--;
            return true;
        }
        return write({'': value}, '', '', 0, '') ? rapply(arrayJoin, chunks, ['']) : undefined;
    }
    replace(JSON, 'stringify', function (orig) {
        return function stringify(value, replacer, space) {
            var fn = (typeof replacer === 'function') ? replacer : null;
            var list = null;
            if (isArray(replacer)) {
                list = [];
                var seen = objectCreate(null);
                var a = realArray(replacer);
                for (var k = 0; k < a.length; k++) {
                    var key = a[k];
                    if (typeof key === 'string' || typeof key === 'number' || key instanceof StringObject
                            || key instanceof NumberObject) {
                        key = plainString(key);
                        if (!getOwnPropertyDescriptor(seen, key)) {
                            defineProperty(seen, key, {value: true});
                            defineProperty(list, stringOf(list.length), {value: key, writable: true, enumerable: true, configurable: true});
                        }
                    }
                }
            }
            space = primitive(space);
            if (typeof space === 'string') {
                space = space.substring(0, 10);
            }
            if (list) { return stringifyListed(orig, value, list, space); }
            var total = 0;
            // the native stringify calls this for every key, so every step of a deep or shared structure runs as
            // script and the output size is counted as it grows
            return rapply(orig, this, [value, function (key, v) {
                // a hole in an array arrives as Rhino's not-found marker, which a script cannot read
                if (isArray(this) && !(key in this)) {
                    v = undefined;
                }
                if (fn) {
                    v = rapply(fn, this, [key, v]);
                }
                if (list && key !== '' && !isArray(this)) {
                    var listed = false;
                    for (var k = 0; k < list.length; k++) {
                        if (list[k] === key) {
                            listed = true;
                            break;
                        }
                    }
                    if (!listed) {
                        return undefined;
                    }
                }
                var sv = stringValue(v);
                if (sv !== undefined) {
                    v = sv;
                }
                total += stringOf(key).length + ((typeof v === 'string') ? v.length : 16);
                check(total, MAX_OUTPUT);
                return v;
            }, space]);
        };
    });

    // Date#toLocale* copy an array of locales and match each entry against every locale the server knows in one call,
    // and the JDK caches formatting data per locale for good: the array gets at most MAX_LOCALES entries, and only tags
    // of locales the server provides reach the original (any other locale argument is left out, and the date formats
    // as if no locale were given)
    var MAX_LOCALES = 100;
    function localeTag(v) {
        var s = plainString(v);
        return knownLocaleTag(s) ? s : undefined;
    }
    function guardLocales(orig) {
        return function () {
            var args = [];
            for (var k = 0; k < arguments.length; k++) {
                var v = arguments[k];
                if (k === 0 && isArray(v)) {
                    var n = check(v.length, MAX_LOCALES), list = [];
                    for (var j = 0; j < n; j++) {
                        var tag = localeTag(v[j]);
                        if (tag !== undefined) {
                            defineProperty(list, list.length, {value: tag, writable: true, enumerable: true, configurable: true});
                        }
                    }
                    v = (list.length > 0) ? list : undefined;
                } else if (k === 0 && v !== undefined) {
                    v = localeTag(v);
                }
                args[k] = v;
            }
            return rapply(orig, this, args);
        };
    }
    replace(Date.prototype, 'toLocaleString', guardLocales);
    replace(Date.prototype, 'toLocaleDateString', guardLocales);
    replace(Date.prototype, 'toLocaleTimeString', guardLocales);

    // global functions: plain, measured arguments; eval and Function sources are compiled and checked in Java
    var globalFunctions = ['decodeURI', 'decodeURIComponent', 'encodeURI', 'encodeURIComponent', 'escape', 'unescape',
        'parseInt', 'parseFloat', 'isNaN', 'isFinite'];
    for (i = 0; i < globalFunctions.length; i++) {
        replace(global, globalFunctions[i], function (orig) {
            return function () {
                return rapply(orig, this, plainArgs(arguments));
            };
        });
    }
    replace(global, 'eval', function (orig) {
        return function (source) {
            if (typeof source !== 'string') {
                return source;
            }
            check(source.length);
            return sourceRun(source, false);
        };
    });
    replaceAll(RegExp.prototype, function (orig) {
        return function () {
            return rapply(orig, this, plainArgs(arguments));
        };
    });

    // Function(...) and new RegExp(...) compile their arguments in Java. With build, the guarded constructor returns
    // what build makes of the arguments instead of calling the original.
    function guardConstructor(name, convert, build) {
        var Orig = global[name];
        var Guarded = function () {
            return build ? build(arguments) : rconstruct(Orig, convert(arguments));
        };
        var statics = getOwnPropertyNames(Orig);
        for (var k = 0; k < statics.length; k++) {
            var s = statics[k];
            if (s !== 'prototype' && s !== 'length' && s !== 'name' && s !== 'arguments' && s !== 'caller'
                    && s !== 'arity') {
                (function (p) {
                    try {
                        defineProperty(Guarded, p, {
                            get: function () {
                                return Orig[p];
                            },
                            set: function (v) {
                                Orig[p] = v;
                            },
                            configurable: true
                        });
                    } catch (e) {
                        // leave it out
                    }
                })(s);
            }
        }
        Guarded.prototype = Orig.prototype;
        setValue(Orig.prototype, 'constructor', Guarded);
        setValue(global, name, Guarded);
    }
    var collections = ['Set', 'Map', 'WeakSet', 'WeakMap'];
    for (i = 0; i < collections.length; i++) {
        if (typeof global[collections[i]] === 'function') {
            guardConstructor(collections[i], drainFirst);
        }
    }
    // the source is built as Rhino's own Function constructor builds it, and compiled from exactly that text, which
    // must be one function expression
    guardConstructor('Function', null, function (args) {
        var out = [], total = 0;
        for (var k = 0; k < args.length; k++) {
            out[k] = plainString(args[k]);
            total += out[k].length;
        }
        check(total);
        var params = '';
        for (k = 0; k < out.length - 1; k++) {
            params += (k > 0 ? ',' : '') + out[k];
        }
        return sourceRun('(function anonymous(' + params + ') {' + (out.length > 0 ? out[out.length - 1] : '') + '\n})', true);
    });
    // the generator function constructor is no global, but every generator function's prototype chain reaches it, and
    // it compiles its source itself: it builds and compiles its source as the Function constructor above does
    var generatorPrototype = Object.getPrototypeOf(function* () {});
    if (typeof generatorPrototype.constructor === 'function') {
        var GuardedGenerator = function () {
            var out = [], total = 0;
            for (var k = 0; k < arguments.length; k++) {
                out[k] = plainString(arguments[k]);
                total += out[k].length;
            }
            check(total);
            var params = '';
            for (k = 0; k < out.length - 1; k++) {
                params += (k > 0 ? ',' : '') + out[k];
            }
            return sourceRun('(function* anonymous(' + params + ') {' + (out.length > 0 ? out[out.length - 1] : '') + '\n})', true);
        };
        GuardedGenerator.prototype = generatorPrototype;
        setValue(generatorPrototype, 'constructor', GuardedGenerator);
        // Rhino also keeps the original constructor as a global of its own
        delete global.__GeneratorFunction;
        // and the generator functions' prototype has apply, call and bind of its own: it gets the guarded ones
        var functionMethods = ['apply', 'call', 'bind'];
        for (var m = 0; m < functionMethods.length; m++) {
            if (getOwnPropertyDescriptor(generatorPrototype, functionMethods[m])) {
                setValue(generatorPrototype, functionMethods[m], Function.prototype[functionMethods[m]]);
            }
        }
    }
    guardConstructor('RegExp', function (args) {
        var out = [];
        for (var k = 0; k < args.length; k++) {
            out[k] = (k === 0 && isRegExp(args[k])) ? args[k] : (args[k] === undefined ? undefined : plainString(args[k]));
        }
        return out;
    });
})(this);
