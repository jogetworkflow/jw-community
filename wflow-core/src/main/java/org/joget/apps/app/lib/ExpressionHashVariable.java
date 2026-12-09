package org.joget.apps.app.lib;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.joget.apps.app.model.DefaultHashVariablePlugin;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.TimeLimitedRegex;
import org.springframework.expression.AccessException;
import org.springframework.expression.BeanResolver;
import org.springframework.expression.ConstructorExecutor;
import org.springframework.expression.ConstructorResolver;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.MethodExecutor;
import org.springframework.expression.MethodResolver;
import org.springframework.expression.Operation;
import org.springframework.expression.OperatorOverloader;
import org.springframework.expression.PropertyAccessor;
import org.springframework.expression.TypeLocator;
import org.springframework.expression.TypedValue;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.ReflectiveMethodResolver;
import org.springframework.expression.spel.support.ReflectivePropertyAccessor;
import org.springframework.expression.spel.support.StandardEvaluationContext;

public class ExpressionHashVariable extends DefaultHashVariablePlugin {
    /** Longest expression body that is parsed. */
    protected static final int MAX_EXPRESSION_LENGTH = 20000;
    /** Deepest nesting of the parsed expression. */
    protected static final int MAX_EXPRESSION_DEPTH = 64;
    /** Method calls and property reads one evaluation may make. */
    protected static final int MAX_OPERATIONS = 10000;
    /** Wall-clock budget of one evaluation, checked at every method call and property read. */
    protected static final long MAX_NANOS = 2_000_000_000L;
    /** Longest string an evaluation may build. */
    protected static final int MAX_STRING_LENGTH = 1000000;
    /** Largest collection, map or array an evaluation may build. */
    protected static final int MAX_COLLECTION_SIZE = 10000;
    /** Most elements an inline list or map may list. */
    protected static final int MAX_INLINE_ELEMENTS = 1000;
    /** Most selections and projections one expression may contain. */
    protected static final int MAX_ITERATIONS = 3;
    /** Total characters and elements one evaluation may build, all values together. */
    protected static final long MAX_TOTAL_SIZE = 4000000L;
    /** Most nodes a result may have, counting every element of every nested collection. */
    protected static final int MAX_RESULT_NODES = 100000;

    protected static StandardEvaluationContext context = null;

    private static final ThreadLocal<Budget> BUDGET = new ThreadLocal<Budget>();

    protected static synchronized StandardEvaluationContext getContext() {
        if (context == null) {
            StandardEvaluationContext c = new StandardEvaluationContext();
            try {
                c.registerFunction("isParsed", ExpressionHashVariable.class.getDeclaredMethod("isParsed", new Class[] { String.class }));

                Method[] methods = Math.class.getMethods();
                for (Method m : methods) {
                    if (Modifier.isStatic(m.getModifiers())) {
                        c.registerFunction(m.getName(), m);
                    }
                }
            } catch (Exception e) {
                LogUtil.error(ExpressionHashVariable.class.getName(), e, "");
            }
            // Secure configuration
            c.setTypeLocator(new NoTypeLocator());
            c.setBeanResolver(new NoBeanResolver());
            c.setConstructorResolvers(List.of((new NoConstructorResolver())));
            c.setMethodResolvers(List.of((new SecureMethodResolver())));
            c.setPropertyAccessors(List.of((new SecurePropertyAccessor())));
            c.setOperatorOverloader(new NoBigNumberPower());
            context = c;
        }
        return context;
    }

    @Override
    public String processHashVariable(String variableKey) {
        Budget previous = BUDGET.get();
        try {
            variableKey = variableKey.replaceAll("\\$(\\w+\\()", "#$1");

            if (variableKey.length() > MAX_EXPRESSION_LENGTH) {
                throw new IllegalArgumentException("Expression is longer than " + MAX_EXPRESSION_LENGTH + " characters");
            }

            ExpressionParser parser = new SpelExpressionParser();
            Expression exp = parser.parseExpression(variableKey);
            checkStructure(exp);
            BUDGET.set(new Budget());
            Object result = exp.getValue(getContext());
            if (result != null) {
                checkValue(result);
                return result.toString();
            } else {
                return "";
            }
        } catch (Exception e) {
            LogUtil.error(ExpressionHashVariable.class.getName(), e, "Invalid expression: " + abbreviate(variableKey));
        } catch (StackOverflowError e) {
            LogUtil.error(ExpressionHashVariable.class.getName(), e, "Expression is nested too deeply: " + abbreviate(variableKey));
        } finally {
            if (previous == null) {
                BUDGET.remove();
            } else {
                BUDGET.set(previous);
            }
        }
        return null;
    }

    /** An expression can be 20,000 characters of attacker text; log only the start of it. */
    private static String abbreviate(String text) {
        return text.length() <= 200 ? text : text.substring(0, 200) + "... (" + text.length() + " characters)";
    }

    @Override
    public String getName() {
        return "Expression Hash Variable";
    }

    @Override
    public String getPrefix() {
        return "exp";
    }

    @Override
    public String getVersion() {
        return "7.0.0";
    }

    @Override
    public String getDescription() {
        return "";
    }

    @Override
    public String getLabel() {
        return "Expression Hash Variable";
    }

    @Override
    public String getClassName() {
        return this.getClass().getName();
    }

    @Override
    public String getPropertyOptions() {
        return "";
    }

    @Override
    public Collection<String> availableSyntax() {
        Collection <String> list = new ArrayList<String>();

        list.add(getPrefix() + ".EXPRESSION");

        return list;
    }

    public static Boolean isParsed(String input) {
        return !((input.startsWith("#") && input.endsWith("#")) || (input.startsWith("{") && input.endsWith("}")));
    }

    @Override
    public String getPropertyAssistantDefinition() {
        return AppUtil.readPluginResource(getClass().getName(), "/properties/assist/expressionHashVariable.json", null, true, null);
    }

    // Security Classes

    /** What one evaluation may still spend. */
    protected static final class Budget {
        private int operations = 0;
        private long built = 0;

        void charge(long size) throws AccessException {
            built += size;
            if (built > MAX_TOTAL_SIZE) {
                throw new AccessException("Expression builds more than " + MAX_TOTAL_SIZE + " characters and elements in total");
            }
        }
        private final long deadline = System.nanoTime() + MAX_NANOS;

        void spend() throws AccessException {
            if (++operations > MAX_OPERATIONS) {
                throw new AccessException("Expression exceeded " + MAX_OPERATIONS + " operations");
            }
            if (System.nanoTime() - deadline > 0) {
                throw new AccessException("Expression exceeded its time limit");
            }
        }
    }

    private static void spend() throws AccessException {
        Budget budget = BUDGET.get();
        if (budget != null) {
            budget.spend();
        }
    }

    /** Time one regular expression match may take. */
    private static final long REGEX_MILLIS = 200L;
    private static final java.util.regex.Pattern REGEX_META = java.util.regex.Pattern.compile("[\\\\^$.|?*+()\\[\\]{}]");

    private static final Set<String> STRING_METHODS = Set.of("length", "isEmpty", "isBlank", "charAt", "codePointAt",
            "substring", "indexOf", "lastIndexOf", "contains", "startsWith", "endsWith", "equals", "equalsIgnoreCase",
            "compareTo", "compareToIgnoreCase", "toUpperCase", "toLowerCase", "trim", "strip", "stripLeading",
            "stripTrailing", "concat", "replace", "repeat", "toCharArray", "split", "replaceAll", "replaceFirst", "matches",
            "hashCode", "toString");
    private static final Set<String> NUMBER_METHODS = Set.of("intValue", "longValue", "doubleValue", "floatValue",
            "shortValue", "byteValue", "compareTo", "equals", "hashCode", "toString", "isNaN", "isInfinite");
    private static final Set<String> BOOLEAN_METHODS = Set.of("booleanValue", "compareTo", "equals", "hashCode", "toString");
    private static final Set<String> CHARACTER_METHODS = Set.of("charValue", "compareTo", "equals", "hashCode", "toString");
    private static final Set<String> DATE_METHODS = Set.of("getTime", "before", "after", "compareTo", "equals", "hashCode", "toString");
    private static final Set<String> COLLECTION_METHODS = Set.of("size", "isEmpty", "contains", "containsAll", "get",
            "getFirst", "getLast", "indexOf", "lastIndexOf", "subList", "equals", "hashCode", "toString");
    private static final Set<String> MAP_METHODS = Set.of("size", "isEmpty", "get", "getOrDefault", "containsKey",
            "containsValue", "keySet", "values", "entrySet", "equals", "hashCode", "toString");
    private static final Set<String> ENTRY_METHODS = Set.of("getKey", "getValue", "equals", "hashCode", "toString");

    /**
     * The methods an expression may call on a value, by the value's type. Anything else, including every
     * method that reaches a {@code Class}, a {@code Method} or the JVM (static methods called on an instance
     * included), is refused. Null means the value's type is not allowed at all.
     */
    private static Set<String> allowedMethods(Object target) {
        if (target instanceof String) {
            return STRING_METHODS;
        }
        if (target instanceof BigInteger || target instanceof BigDecimal) {
            return null;
        }
        if (target instanceof Integer || target instanceof Long || target instanceof Short || target instanceof Byte
                || target instanceof Double || target instanceof Float) {
            return NUMBER_METHODS;
        }
        if (target instanceof Boolean) {
            return BOOLEAN_METHODS;
        }
        if (target instanceof Character) {
            return CHARACTER_METHODS;
        }
        if (target instanceof Date) {
            return DATE_METHODS;
        }
        if (target instanceof Collection && target.getClass().getName().startsWith("java.util.")) {
            return COLLECTION_METHODS;
        }
        if (target instanceof Map && target.getClass().getName().startsWith("java.util.")) {
            return MAP_METHODS;
        }
        if (target instanceof Map.Entry && target.getClass().getName().startsWith("java.util.")) {
            return ENTRY_METHODS;
        }
        return null;
    }

    private static boolean isAllowedValueType(Object value) {
        return value == null || value instanceof String || value instanceof Boolean || value instanceof Character
                || value instanceof Date
                || (value instanceof Number && !(value instanceof BigInteger) && !(value instanceof BigDecimal))
                || (value instanceof Collection && value.getClass().getName().startsWith("java.util."))
                || (value instanceof Map && value.getClass().getName().startsWith("java.util."))
                || (value instanceof Map.Entry && value.getClass().getName().startsWith("java.util."))
                || (value.getClass().isArray() && (value.getClass().getComponentType().isPrimitive()
                        || value instanceof Object[]));
    }

    /** Refuses a value an expression must not hold (a Class, a Method, a ClassLoader...) or must not build (too large). */
    protected static void checkValue(Object value) throws AccessException {
        if (!isAllowedValueType(value)) {
            throw new AccessException("Expression result of type " + value.getClass().getName() + " is forbidden");
        }
        if (value instanceof String && ((String) value).length() > MAX_STRING_LENGTH) {
            throw new AccessException("Expression builds a string longer than " + MAX_STRING_LENGTH);
        }
        if (value instanceof Object[]) {
            for (Object element : (Object[]) value) {
                if (!isAllowedValueType(element) || (element != null && element.getClass().isArray())) {
                    throw new AccessException("Expression result element of type " + element.getClass().getName() + " is forbidden");
                }
            }
        }
        int size = value instanceof Collection ? ((Collection<?>) value).size()
                : value instanceof Map ? ((Map<?, ?>) value).size()
                : value != null && value.getClass().isArray() ? java.lang.reflect.Array.getLength(value) : 0;
        if (size > MAX_COLLECTION_SIZE) {
            throw new AccessException("Expression builds a collection larger than " + MAX_COLLECTION_SIZE);
        }
        Budget budget = BUDGET.get();
        if (budget != null) {
            budget.charge(value instanceof String ? ((String) value).length() : size);
        }
        if (value instanceof Collection || value instanceof Map) {
            // A projection can list the same sub-list twice, so a small value can hold billions of elements.
            if (countNodes(value, new int[1], 0) > MAX_RESULT_NODES) {
                throw new AccessException("Expression result holds more than " + MAX_RESULT_NODES + " elements");
            }
        }
    }

    /** Counts every element of a value and its nested collections, stopping once past the limit. */
    private static int countNodes(Object value, int[] count, int depth) {
        if (count[0] > MAX_RESULT_NODES || depth > MAX_EXPRESSION_DEPTH) {
            count[0] = MAX_RESULT_NODES + 1;
            return count[0];
        }
        count[0]++;
        if (value instanceof Collection) {
            for (Object element : (Collection<?>) value) {
                countNodes(element, count, depth + 1);
                if (count[0] > MAX_RESULT_NODES) {
                    break;
                }
            }
        } else if (value instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                countNodes(entry.getKey(), count, depth + 1);
                countNodes(entry.getValue(), count, depth + 1);
                if (count[0] > MAX_RESULT_NODES) {
                    break;
                }
            }
        }
        return count[0];
    }

    /** Refuses a parsed expression that can be made to loop or nest without bound. */
    protected static void checkStructure(Expression exp) {
        if (exp instanceof SpelExpression) {
            int[] iterations = new int[1];
            checkNode(((SpelExpression) exp).getAST(), 0, false, iterations);
        }
    }

    private static void checkNode(SpelNode node, int depth, boolean insideIteration, int[] iterations) {
        if (depth > MAX_EXPRESSION_DEPTH) {
            throw new IllegalArgumentException("Expression is nested deeper than " + MAX_EXPRESSION_DEPTH);
        }
        String type = node.getClass().getSimpleName();
        // A variable assignment lets an expression keep a collection and iterate it inside itself without
        // making any call the budget could count.
        if ("Assign".equals(type) || "OpInc".equals(type) || "OpDec".equals(type)) {
            throw new IllegalArgumentException("Assignment is forbidden");
        }
        // The 'matches' operator runs Spring's own regex with no time limit; String.matches(..) is the guarded form.
        if ("OperatorMatches".equals(type)) {
            throw new IllegalArgumentException("The matches operator is forbidden; use .matches(..)");
        }
        // new long[n] is an array constructor that does not go through the constructor resolver.
        if ("ConstructorReference".equals(type)) {
            throw new IllegalArgumentException("Constructors are forbidden");
        }
        if (("InlineList".equals(type) || "InlineMap".equals(type)) && node.getChildCount() > MAX_INLINE_ELEMENTS) {
            throw new IllegalArgumentException("An inline list or map may list at most " + MAX_INLINE_ELEMENTS + " elements");
        }
        boolean iteration = "Selection".equals(type) || "Projection".equals(type);
        if (iteration && ++iterations[0] > MAX_ITERATIONS) {
            throw new IllegalArgumentException("More than " + MAX_ITERATIONS + " selections or projections");
        }
        if (iteration && insideIteration) {
            throw new IllegalArgumentException("A selection or projection inside another is forbidden");
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            checkNode(node.getChild(i), depth + 1, insideIteration || iteration, iterations);
        }
    }

    public static class NoTypeLocator implements TypeLocator {
        @Override
        public Class<?> findType(String typeName) throws EvaluationException {
            throw new EvaluationException("Access to types is forbidden");
        }
    }

    public static class SecureMethodResolver extends ReflectiveMethodResolver {
        @Override
        public MethodExecutor resolve(EvaluationContext context, Object targetObject, String name,
                List<org.springframework.core.convert.TypeDescriptor> argumentTypes) throws AccessException {
            spend();
            Set<String> allowed = allowedMethods(targetObject);
            if (allowed == null || !allowed.contains(name)) {
                throw new AccessException("Method " + name + " is not allowed on "
                        + (targetObject == null ? "null" : targetObject.getClass().getName()));
            }
            MethodExecutor executor = super.resolve(context, targetObject, name, argumentTypes);
            return executor == null ? null : new BoundedMethodExecutor(executor, name);
        }
    }

    /** Checks a call before it runs (the size it can build) and its result after. */
    private static class BoundedMethodExecutor implements MethodExecutor {
        private final MethodExecutor delegate;
        private final String name;

        BoundedMethodExecutor(MethodExecutor delegate, String name) {
            this.delegate = delegate;
            this.name = name;
        }

        @Override
        public TypedValue execute(EvaluationContext context, Object target, Object... arguments) throws AccessException {
            spend();
            Set<String> allowed = allowedMethods(target);
            if (allowed == null || !allowed.contains(name)) {
                throw new AccessException("Method " + name + " is not allowed");
            }
            if (target instanceof String) {
                checkStringGrowth((String) target, arguments);
                if ("matches".equals(name)) {
                    // A regex can backtrack without end on a short input; the guarded matcher stops it.
                    Boolean matched = arguments.length == 1 && arguments[0] instanceof String
                            ? TimeLimitedRegex.matches((String) target, (String) arguments[0], REGEX_MILLIS) : null;
                    if (matched == null) {
                        throw new AccessException("Regular expression refused or timed out");
                    }
                    return new TypedValue(matched);
                }
            }
            TypedValue result = delegate.execute(context, target, arguments);
            checkValue(result.getValue());
            return result;
        }

        private void checkStringGrowth(String target, Object[] arguments) throws AccessException {
            long length = target.length();
            if (("split".equals(name) || "replaceAll".equals(name) || "replaceFirst".equals(name))
                    && (arguments.length == 0 || !(arguments[0] instanceof String)
                        || REGEX_META.matcher((String) arguments[0]).find())) {
                // Only a plain-text pattern: the regex engine has no time limit on these, and a pattern with
                // nested repeats can run for minutes on a short value.
                throw new AccessException("Only a plain text pattern is allowed in " + name);
            }
            if ("replaceAll".equals(name) || "replaceFirst".equals(name)) {
                length = (length + 1) * Math.max(1, arguments.length > 1 && arguments[1] != null
                        ? String.valueOf(arguments[1]).length() : 1);
            } else if ("repeat".equals(name)) {
                // Spring converts a quoted count ('100000000', '0x3') to int after this check, so read it the same way
                long count;
                Object arg = arguments.length == 1 ? arguments[0] : null;
                try {
                    count = (arg instanceof Number) ? ((Number) arg).longValue()
                            : org.springframework.util.NumberUtils.parseNumber((String) arg, Long.class);
                } catch (RuntimeException e) {
                    throw new AccessException("repeat takes a number");
                }
                length = length * Math.min(Math.max(0L, count), Integer.MAX_VALUE + 1L);
            } else if ("replace".equals(name) && arguments.length == 2 && arguments[1] != null) {
                // The longest result: every character (or, for an empty target, every gap) replaced.
                length = (length + 1) * Math.max(1, String.valueOf(arguments[1]).length());
            } else if ("concat".equals(name) && arguments.length == 1 && arguments[0] != null) {
                length += String.valueOf(arguments[0]).length();
            }
            if (length > MAX_STRING_LENGTH) {
                throw new AccessException("Expression builds a string longer than " + MAX_STRING_LENGTH);
            }
        }
    }

    public static class SecurePropertyAccessor extends ReflectivePropertyAccessor {
        private boolean permitted(Object target, String name) {
            if (target != null && target.getClass().isArray()) {
                return "length".equals(name);
            }
            Set<String> allowed = allowedMethods(target);
            if (allowed == null || name == null || name.isEmpty()) {
                return false;
            }
            String capitalised = Character.toUpperCase(name.charAt(0)) + name.substring(1);
            return allowed.contains(name) || allowed.contains("get" + capitalised) || allowed.contains("is" + capitalised);
        }

        @Override
        public boolean canRead(EvaluationContext context, Object target, String name) throws AccessException {
            if (!permitted(target, name)) {
                return false;
            }
            return super.canRead(context, target, name);
        }

        @Override
        public TypedValue read(EvaluationContext context, Object target, String name) throws AccessException {
            spend();
            if (!permitted(target, name)) {
                throw new AccessException("Access to property " + name + " is forbidden");
            }
            TypedValue result = super.read(context, target, name);
            checkValue(result.getValue());
            return result;
        }
    }

    /** The power operator on big numbers is the one single operation whose cost grows with its operands. */
    public static class NoBigNumberPower implements OperatorOverloader {
        @Override
        public boolean overridesOperation(Operation operation, Object leftOperand, Object rightOperand) throws EvaluationException {
            return operation == Operation.POWER
                    && (leftOperand instanceof BigInteger || leftOperand instanceof BigDecimal
                        || rightOperand instanceof BigInteger || rightOperand instanceof BigDecimal);
        }

        @Override
        public Object operate(Operation operation, Object leftOperand, Object rightOperand) throws EvaluationException {
            throw new EvaluationException("The power operator is forbidden on big numbers");
        }
    }

    public static class NoBeanResolver implements BeanResolver {
        @Override
        public Object resolve(EvaluationContext context, String beanName) throws AccessException {
            throw new AccessException("Access to beans is forbidden");
        }
    }

    public static class NoConstructorResolver implements ConstructorResolver {
        @Override
        public ConstructorExecutor resolve(EvaluationContext context, String typeName,
                List<org.springframework.core.convert.TypeDescriptor> argumentTypes) throws AccessException {
            throw new AccessException("Access to constructors is forbidden");
        }
    }
}
