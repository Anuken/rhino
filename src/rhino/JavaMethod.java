/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import rhino.lc.member.ExecutableBox;
import rhino.lc.type.ParameterizedTypeInfo;
import rhino.lc.type.TypeInfo;
import rhino.lc.type.TypeInfoFactory;
import rhino.lc.type.VariableTypeInfo;

/** Calls one Java method or constructor from {@link TreeFunction} code. */
final class JavaMethod extends JavaMember {
    private static final int VOID = 0,
            BOOLEAN = 1,
            INT = 2,
            SMALL_INT = 3,
            CHAR = 4,
            LONG = 5,
            FLOAT = 6,
            DOUBLE = 7,
            OBJECT = 8;

    /** Arrays of successive register numbers, which start at the index of the array. */
    private static final int[][] REGISTERS = new int[64][];

    private static final int MAX_ARGS = 32;

    // problems with arguments
    private static final int NOT_CONVERTED = 1, NOT_MATCHING = 2;

    /** After that many different overloads, a call no longer guesses which one is next. */
    private static final int MAX_MISSES = 16;

    // on iOS, reading fields of other classes checks if they're initialized
    private static final Object NUMBER = TreeNode.NUMBER,
            INTEGER = TreeNode.INTEGER,
            JAVA = TreeNode.JAVA,
            TRUE = TreeNode.TRUE,
            FALSE = TreeNode.FALSE,
            UNDEFINED = TreeNode.UNDEFINED;
    private static final Class<?> DOUBLE_CLASS = Double.class,
            INTEGER_CLASS = Integer.class,
            STRING_CLASS = String.class,
            FUNCTION_CLASS = JSFunction.class,
            BOOLEAN_CLASS = Boolean.class,
            OBJECT_CLASS = Object.class;

    private final ExecutableBox method;
    private final TypeInfo[] types;
    private final Class<?>[] classes;
    // the last classes of arguments that were instances of these
    private final Class<?>[] lastClasses;
    private final byte[] kinds;
    // the number of parameters up to the last one that takes an object
    private final int objectEnd;
    private final TypeInfo returnType;
    private final int returnKind;
    private final boolean isStatic, varArgs;
    private final Class<?> targetClass;

    /** What the caller needs for this method, or 0 to use reflection. */
    private final long handle;
    private final MethodCaller caller;
    // whether type parameters of the class can change the types
    private final boolean generic;

    private JavaMethod(ExecutableBox method) {
        this.method = method;
        types = method.getArgTypeArray();
        returnType = method.getReturnType();
        returnKind = kind(returnType.asClass());
        isStatic = method.isStatic();
        varArgs = method.isVarArgs();
        targetClass = method.getDeclaringClass();
        kinds = new byte[types.length];
        classes = new Class<?>[types.length];
        lastClasses = new Class<?>[types.length];
        boolean generic = false;
        int objectEnd = 0;
        for (int i = 0; i < types.length; i++) {
            classes[i] = types[i].asClass();
            kinds[i] = (byte) kind(classes[i]);
            if (kinds[i] == OBJECT) {
                objectEnd = i + 1;
            }
            generic |= types[i] instanceof VariableTypeInfo || types[i].isArray();
        }
        this.generic = generic;
        this.objectEnd = objectEnd;
        caller = MethodCaller.instance;
        if (caller == null) {
            handle = 0;
        } else {
            handle =
                    method.isMethod()
                            ? caller.prepare(method.asMethod())
                            : caller.prepareConstructor(method.asConstructor());
        }
    }

    static {
        for (int i = 0; i < REGISTERS.length; i++) {
            REGISTERS[i] = new int[MAX_ARGS + 1];
            for (int j = 0; j <= MAX_ARGS; j++) {
                REGISTERS[i][j] = i + j;
            }
        }
    }

    private static int kind(Class<?> cl) {
        if (!cl.isPrimitive()) {
            return OBJECT;
        } else if (cl == void.class) {
            return VOID;
        } else if (cl == boolean.class) {
            return BOOLEAN;
        } else if (cl == int.class) {
            return INT;
        } else if (cl == float.class) {
            return FLOAT;
        } else if (cl == double.class) {
            return DOUBLE;
        } else if (cl == long.class) {
            return LONG;
        }
        return cl == char.class ? CHAR : SMALL_INT;
    }

    private static JavaMethod of(ExecutableBox method) {
        JavaMethod result = (JavaMethod) method.invoker;
        if (result == null) {
            result = new JavaMethod(method);
            method.invoker = result;
        }
        return result;
    }

    /** What the next call from the same place probably calls. */
    private static final class Likely {
        final ExecutableBox[] methods;
        final JavaMethod method;
        final boolean isSuper;
        // of the arguments if there are overloads, with only one class for all numbers
        final Class<?>[] types;

        Likely(NativeJavaMethod function, JavaMethod method, ResolvedOverload overload) {
            methods = function.methods;
            this.method = method;
            isSuper = function.isSuper();
            types = methods.length == 1 ? null : overload.types.clone();
            for (int i = 0; types != null && i < types.length; i++) {
                if (types[i] == INTEGER_CLASS) {
                    types[i] = DOUBLE_CLASS;
                }
            }
        }
    }

    /** What one call in the source remembers. */
    static final class Site {
        private Likely likely;
        private int misses;
        private ResolvedOverload overload;
        // only set by compiled code
        private ExecutableBox[] methods;
        private TypeInfo mappedType;
        private Map<VariableTypeInfo, TypeInfo> mapping;
    }

    /** Calls a method of the object in {@link TreeFrame#javaObject}. */
    static Object call(TreeFrame f, NativeJavaMethod function, TreeNode[] args, Site site) {
        Object target = f.javaObject;
        NativeJavaObject wrapper = f.javaWrapper;
        PlainClass type = f.javaClass;
        // the first register is for the target
        int count = args.length, start = f.registers + 1;
        Likely likely = site.likely;
        if (likely != null && likely.methods == function.methods && start < REGISTERS.length) {
            JavaMethod java = likely.method;
            if (java.evaluateRegisters(f, args, start, likely.types)) {
                return java.callRegisters(f, target, start, !likely.isSuper);
            }
        } else {
            evaluate(f, args, start);
        }
        return call(f, function, target, wrapper, type, start, count, site);
    }

    private static Object call(
            TreeFrame f,
            NativeJavaMethod function,
            Object target,
            NativeJavaObject wrapper,
            PlainClass type,
            int start,
            int count,
            Site site) {
        ExecutableBox method = select(f, function, start, count, site);
        if (method != null) {
            JavaMethod java = of(method);
            if (java.types.length == count && !java.varArgs) {
                Map<VariableTypeInfo, TypeInfo> mapping = null;
                if (java.generic) {
                    mapping =
                            wrapper != null
                                    ? wrapper.getConsolidationMapping(f.topLevel())
                                    : mapping(f, type.type, site);
                }
                if (java.handle != 0 && start < REGISTERS.length && count <= MAX_ARGS) {
                    if (!java.generic && site.misses < MAX_MISSES) {
                        site.misses++;
                        site.likely = new Likely(function, java, site.overload);
                    }
                    java.convertRegisters(f, start, mapping);
                    return java.callRegisters(f, target, start, !function.isSuper());
                }
                Object[] values = java.convert(f, start, mapping);
                return java.call(f, function, target, values);
            }
        }

        Object[] values = takeArguments(f, start, count);
        Object thisObj = wrapper;
        if (wrapper == null) {
            thisObj = type.wrap(f.topLevel(), target);
        }
        return function.call(f.cx, f.scope, thisObj, values);
    }

    /** Creates an object of a Java class, returning it like {@link TreeNode#evalJava}. */
    static Object construct(TreeFrame f, NativeJavaClass type, TreeNode[] args, Site site) {
        int count = args.length, start = f.registers + 1;
        evaluate(f, args, start);
        ExecutableBox constructor =
                type.isConstructable() ? select(f, type.members.ctors, start, count, site) : null;
        if (constructor != null) {
            JavaMethod java = of(constructor);
            if (java.types.length == count && !java.varArgs) {
                Object object;
                if (java.handle != 0 && start < REGISTERS.length && count <= MAX_ARGS) {
                    java.convertRegisters(f, start, null);
                    object = java.createFromRegisters(f, start);
                } else {
                    Object[] values = java.convert(f, start, null);
                    object = constructor.newInstance(values);
                    Arrays.fill(values, null);
                }
                return java.toScriptObject(f, object);
            }
        }
        return type.construct(f.cx, f.scope, takeArguments(f, start, count));
    }

    private Object toScriptObject(TreeFrame f, Object object) {
        PlainClass plain = plainClass;
        WrapFactory factory = f.cx.getWrapFactory();
        if (plain != null && plain.factory == factory) {
            f.java = object;
            f.javaClass = plain;
            return JAVA;
        }
        Scriptable wrapped = factory.wrapNewObject(f.cx, f.topLevel(), object);
        if (PlainClass.isPlain(wrapped, object)) {
            plainClass = new PlainClass(factory, (NativeJavaObject) wrapped, TypeInfo.NONE);
        }
        return wrapped;
    }

    /** Evaluates arguments to registers. */
    private static void evaluate(TreeFrame f, TreeNode[] args, int start) {
        int base = f.registers;
        f.reserveRegisters(start + args.length);
        for (int i = 0; i < args.length; i++) {
            Object value = args[i].evalJava(f);
            int register = start + i;
            if (value == NUMBER || value == INTEGER) {
                value = NUMBER;
                f.registerNums[register] = f.num;
            } else if (value == JAVA) {
                value = f.java;
                // tells objects that aren't script values apart
                f.registerNums[register] = 1;
            } else {
                f.registerNums[register] = 0;
            }
            f.registerValues[register] = value;
        }
        f.registers = base;
    }

    /**
     * Evaluates arguments to registers and converts them like {@link #convertRegisters}. If types
     * is not null, the arguments must match it like {@link ResolvedOverload#types}. If they don't,
     * this returns false, with registers as {@link #evaluate} leaves them.
     */
    private boolean evaluateRegisters(TreeFrame f, TreeNode[] args, int start, Class<?>[] types) {
        int base = f.registers;
        f.reserveRegisters(start + args.length);
        int problems = 0;
        for (int i = 0; i < args.length; i++) {
            Object value = args[i].evalJava(f);
            int kind = kinds[i];
            if (value == NUMBER) {
                if (kind >= FLOAT
                        && kind != OBJECT
                        && (types == null || types[i] == DOUBLE_CLASS)) {
                    f.registerNums[start + i] = f.num;
                    f.registerValues[start + i] = value;
                    continue;
                }
            } else if (value == INTEGER) {
                if (kind == INT && (types == null || types[i] == DOUBLE_CLASS)) {
                    f.registerNums[start + i] = f.num;
                    f.registerLongs[start + i] = (int) f.num;
                    f.registerValues[start + i] = NUMBER;
                    continue;
                }
            } else if (value == JAVA && kind == OBJECT) {
                Object object = f.java;
                Class<?> type = object.getClass();
                if (type == lastClasses[i] && (types == null || types[i] == type)) {
                    f.registerNums[start + i] = 1;
                    f.registerValues[start + i] = object;
                    continue;
                }
            }
            problems |= putRegister(f, value, i, start + i, types);
        }
        f.registers = base;
        if (problems == NOT_CONVERTED) {
            convertRegisters(f, start, null);
        }
        return problems <= NOT_CONVERTED;
    }

    /** Stores an argument in a register, and returns whether there was a problem with it. */
    private int putRegister(
            TreeFrame f, Object value, int index, int register, Class<?>[] expected) {
        int kind = kinds[index];
        boolean converted, matches = true;
        Class<?> type;
        double raw = 0;
        if (value == NUMBER || value == INTEGER) {
            double num = f.num;
            raw = num;
            value = NUMBER;
            type = DOUBLE_CLASS;
            if (kind == INT && JavaField.isInt(num)) {
                f.registerLongs[register] = (int) num;
                converted = true;
            } else if (kind == LONG && JavaField.isLong(num)) {
                f.registerLongs[register] = (long) num;
                converted = true;
            } else {
                converted = kind == FLOAT || kind == DOUBLE;
            }
        } else if (value == null) {
            type = null;
            converted = kind == OBJECT;
        } else if (value == TRUE || value == FALSE) {
            type = BOOLEAN_CLASS;
            converted = kind == BOOLEAN;
            f.registerLongs[register] = value == TRUE ? 1 : 0;
        } else {
            type = value.getClass();
            if (value == JAVA) {
                value = f.java;
                type = value.getClass();
                raw = 1;
            } else if (type == DOUBLE_CLASS || type == INTEGER_CLASS) {
                raw = ((Number) value).doubleValue();
                value = NUMBER;
                type = DOUBLE_CLASS;
            } else if (type != STRING_CLASS) {
                Object object = JavaField.unwrap(value);
                if (object != null) {
                    value = object;
                    type = object.getClass();
                    raw = 1;
                } else if (expected != null && value instanceof Wrapper) {
                    matches = false;
                }
            }
            if (value == NUMBER || raw == 0 && type != STRING_CLASS || kind != OBJECT) {
                converted = false;
            } else if (type == STRING_CLASS) {
                converted = classes[index] == STRING_CLASS;
            } else {
                converted = type == lastClasses[index];
                if (!converted && classes[index].isInstance(value)) {
                    lastClasses[index] = type;
                    converted = true;
                }
            }
        }
        f.registerNums[register] = raw;
        f.registerValues[register] = value;
        if (expected != null && type != expected[index]) {
            matches = false;
        }
        return (converted ? 0 : NOT_CONVERTED) | (matches ? 0 : NOT_MATCHING);
    }

    private static Object[] takeArguments(TreeFrame f, int start, int count) {
        Object[] values = new Object[count];
        for (int i = 0; i < count; i++) {
            int register = start + i;
            Object value = f.registerValues[register];
            values[i] =
                    value != null && value.getClass().isArray()
                            ? new NativeJavaArray(f.topLevel(), value)
                            : TreeNode.box(value, f.registerNums[register]);
            f.registerValues[register] = null;
        }
        return values;
    }

    /** Returns the overload to call with the arguments in registers, or null if it isn't known. */
    private static ExecutableBox select(
            TreeFrame f, NativeJavaMethod function, int start, int count, Site site) {
        ExecutableBox[] methods = function.methods;
        if (methods.length == 1) {
            return methods[0];
        }
        ResolvedOverload overload = site.overload;
        if (overload == null || !matches(f, start, count, overload)) {
            overload = null;
            ResolvedOverload[] known = function.overloadCache;
            if (known != null) {
                for (ResolvedOverload candidate : known) {
                    if (matches(f, start, count, candidate)) {
                        overload = candidate;
                        site.overload = candidate;
                        break;
                    }
                }
            }
        }
        return overload != null && overload.index >= 0 ? methods[overload.index] : null;
    }

    private static Map<VariableTypeInfo, TypeInfo> mapping(TreeFrame f, TypeInfo type, Site site) {
        if (!(type instanceof ParameterizedTypeInfo)) {
            return Collections.emptyMap();
        }
        Map<VariableTypeInfo, TypeInfo> mapping = site.mapping;
        if (mapping == null || site.mappedType != type) {
            mapping =
                    ((ParameterizedTypeInfo) type)
                            .extractConsolidationMapping(TypeInfoFactory.get(f.topLevel()));
            site.mapping = mapping;
            site.mappedType = type;
        }
        return mapping;
    }

    /** Like {@link ResolvedOverload#matches}, for arguments in registers. */
    /** Returns the class of an argument in a {@link ResolvedOverload}, or null. */
    private static Class<?> type(Object value) {
        if (value == null) {
            return null;
        }
        Class<?> type = value.getClass();
        if (type == NativeJavaObject.class) {
            Object object = ((NativeJavaObject) value).javaObject;
            return object == null ? null : object.getClass();
        } else if (value instanceof Wrapper) {
            Object object = ((Wrapper) value).unwrap();
            return object == null ? null : object.getClass();
        }
        // which overload fits is the same for all numbers
        return type == Integer.class ? Double.class : type;
    }

    private static boolean matches(TreeFrame f, int start, int count, ResolvedOverload overload) {
        Class<?>[] types = overload.types;
        if (types.length != count) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            Object value = f.registerValues[start + i];
            Class<?> type;
            if (value == NUMBER) {
                type = Double.class;
            } else {
                type = type(value);
            }
            if (type != types[i] && (type != Double.class || types[i] != Integer.class)) {
                return false;
            }
        }
        return true;
    }

    /** Converts the arguments to an array that only lives until the next call from the frame. */
    private Object[] convert(TreeFrame f, int start, Map<VariableTypeInfo, TypeInfo> mapping) {
        int count = types.length;
        if (count == 0) {
            return ScriptRuntime.emptyArgs;
        }
        boolean mapped = mapping != null && !mapping.isEmpty();
        Object[] registers = f.registerValues;
        double[] nums = f.registerNums;
        Object[] values = f.argumentArray(count);
        for (int i = 0; i < count; i++) {
            Object value = registers[start + i];
            double num = nums[start + i];
            Object converted = null;
            switch (kinds[i]) {
                case INT:
                    if (TreeNode.isNumber(value)) {
                        num = TreeNode.number(value, num);
                        if (JavaField.isInt(num)) {
                            converted = (int) num;
                        }
                    }
                    break;
                case FLOAT:
                    if (JavaField.isNumber(value)) {
                        converted = (float) TreeNode.number(value, num);
                    }
                    break;
                case DOUBLE:
                    if (JavaField.isNumber(value)) {
                        converted = TreeNode.number(value, num);
                    }
                    break;
                case BOOLEAN:
                    if (value == TRUE || value == FALSE) {
                        converted = value;
                    }
                    break;
                case OBJECT:
                    if (value == null) {
                        values[i] = null;
                        continue;
                    }
                    if (value != NUMBER && !mapped) {
                        converted =
                                num != 0
                                        ? classes[i].isInstance(value) ? value : null
                                        : JavaField.convert(value, classes[i]);
                    }
                    break;
                default:
                    break;
            }
            if (converted == null) {
                Map<VariableTypeInfo, TypeInfo> used = mapped ? mapping : null;
                converted =
                        value instanceof JSFunction
                                ? convertFunction(f, start, i, (JSFunction) value, used)
                                : convertSlowly(f, start, i, value, num, used);
            }
            values[i] = converted;
        }
        Arrays.fill(registers, start, start + count, null);
        return values;
    }

    private RuntimeException unsuitableArguments(TreeFrame f, int start) {
        return unsuitableArguments(takeArguments(f, start, types.length));
    }

    private RuntimeException unsuitableArguments(Object[] args) {
        String signature = NativeJavaMethod.scriptSignature(args);
        String className = method.getDeclaringClass().getName();
        return method.isMethod()
                ? Context.reportRuntimeErrorById(
                        "msg.java.no_such_method",
                        className + '.' + method.getName() + '(' + signature + ')')
                : Context.reportRuntimeErrorById("msg.no.java.ctor", className, signature);
    }

    private Object convertFunction(
            TreeFrame f,
            int start,
            int i,
            JSFunction function,
            Map<VariableTypeInfo, TypeInfo> mapping) {
        Class<?> cl = classes[i];
        // set if functions need an adapter
        if (lastClasses[i] == FUNCTION_CLASS) {
            return NativeJavaObject.createInterfaceAdapter(cl, function);
        }
        Object converted = convertSlowly(f, start, i, function, 0, mapping);
        if (converted != function && cl.isInterface()) {
            lastClasses[i] = FUNCTION_CLASS;
        }
        return converted;
    }

    private Object convertSlowly(
            TreeFrame f,
            int start,
            int i,
            Object value,
            double num,
            Map<VariableTypeInfo, TypeInfo> mapping) {
        TypeInfo type = types[i];
        // only overloads are checked when they are selected
        for (int j = i; j < types.length; j++) {
            if (classes[j] == OBJECT_CLASS) {
                // fits everything
                continue;
            }
            Object argument = f.registerValues[start + j];
            argument = TreeNode.box(argument, f.registerNums[start + j]);
            if (NativeJavaObject.getConversionWeight(argument, types[j])
                    >= NativeJavaObject.CONVERSION_NONE) {
                throw unsuitableArguments(f, start);
            }
        }
        if (mapping != null) {
            type = type.consolidate(mapping);
        }
        Object converted = Context.jsToJava(TreeNode.box(value, num), type);
        return converted instanceof Delegator
                ? ((Delegator) converted).getDelegee()
                : converted;
    }

    /** Converts the arguments in registers to what {@link MethodCaller} needs. */
    private void convertRegisters(
            TreeFrame f, int start, Map<VariableTypeInfo, TypeInfo> mapping) {
        Object[] registers = f.registerValues;
        double[] nums = f.registerNums;
        long[] longs = f.registerLongs;
        if (mapping != null && mapping.isEmpty()) {
            mapping = null;
        }
        for (int i = 0, register = start; i < types.length; i++, register++) {
            Object value = registers[register];
            switch (kinds[i]) {
                case FLOAT:
                case DOUBLE:
                    if (value != NUMBER) {
                        nums[register] =
                                JavaField.isNumber(value)
                                        ? ((Number) value).doubleValue()
                                        : ((Number) convertSlowly(f, start, i, value, 0, null))
                                                .doubleValue();
                    }
                    break;
                case BOOLEAN:
                    longs[register] =
                            value == TRUE
                                            || value != FALSE
                                                    && (Boolean)
                                                            convertSlowly(
                                                                    f,
                                                                    start,
                                                                    i,
                                                                    value,
                                                                    nums[register],
                                                                    null)
                                    ? 1
                                    : 0;
                    break;
                case OBJECT:
                    if (value == null) {
                        break;
                    }
                    Object converted = null;
                    if (value != NUMBER && mapping == null) {
                        converted =
                                nums[register] != 0
                                        ? classes[i].isInstance(value) ? value : null
                                        : JavaField.convert(value, classes[i]);
                    }
                    if (converted == null) {
                        converted =
                                value instanceof JSFunction
                                        ? convertFunction(f, start, i, (JSFunction) value, mapping)
                                        : convertSlowly(
                                                f, start, i, value, nums[register], mapping);
                    }
                    registers[register] = converted;
                    break;
                case INT:
                case LONG:
                    if (TreeNode.isNumber(value)) {
                        double num = TreeNode.number(value, nums[register]);
                        if (kinds[i] == INT ? JavaField.isInt(num) : JavaField.isLong(num)) {
                            longs[register] = (long) num;
                            break;
                        }
                    }
                // fall through
                default:
                    Object boxed = convertSlowly(f, start, i, value, nums[register], null);
                    longs[register] =
                            boxed instanceof Character
                                    ? (Character) boxed
                                    : ((Number) boxed).longValue();
                    break;
            }
        }
    }

    /** Calls the method with the arguments in registers. */
    private Object callRegisters(TreeFrame f, Object target, int start, boolean virtual) {
        int first = start;
        if (!isStatic) {
            first--;
            f.registerValues[first] = target;
        }
        Object result = invokeGuarded(f, virtual, first);
        Object[] objects = f.registerValues;
        for (int i = start + objectEnd - 1; i >= first; i--) {
            objects[i] = null;
        }
        return returnKind == OBJECT && result != null ? toScript(f, result, returnType) : result;
    }

    // On iOS, a method with a try block keeps all its variables in memory.
    private Object invokeGuarded(TreeFrame f, boolean virtual, int first) {
        try {
            return invoke(f, virtual, first);
        } catch (ContinuationPending e) {
            throw e;
        } catch (Throwable e) {
            throw Context.throwAsScriptRuntimeEx(e);
        }
    }

    /** Calls the method with successive registers. */
    private Object invoke(TreeFrame f, boolean virtual, int first) {
        int kind = returnKind;
        int[] args = REGISTERS[first];
        long[] longs = f.registerLongs;
        double[] doubles = f.registerNums;
        Object[] objects = f.registerValues;
        if (kind == FLOAT || kind == DOUBLE) {
            f.num = caller.callDouble(handle, virtual, args, longs, doubles, objects);
            return NUMBER;
        } else if (kind == OBJECT) {
            return caller.callObject(handle, virtual, args, longs, doubles, objects);
        }
        long number = caller.callLong(handle, virtual, args, longs, doubles, objects);
        if (kind == VOID) {
            return UNDEFINED;
        } else if (kind == BOOLEAN) {
            return number != 0 ? TRUE : FALSE;
        } else if (kind == LONG) {
            return number;
        }
        f.num = number;
        return kind == INT ? INTEGER : NUMBER;
    }

    private Object createFromRegisters(TreeFrame f, int start) {
        Object[] objects = f.registerValues;
        Object result;
        try {
            result =
                    caller.construct(
                            handle,
                            REGISTERS[start],
                            f.registerLongs,
                            f.registerNums,
                            objects);
        } catch (ContinuationPending e) {
            throw e;
        } catch (Throwable e) {
            throw Context.throwAsScriptRuntimeEx(e);
        }
        Arrays.fill(objects, start, start + types.length, null);
        return result;
    }

    private Object call(
            TreeFrame f, NativeJavaMethod function, Object target, Object[] values) {
        Object result =
                function.isSuper()
                        ? function.invoke(method, target, values)
                        : method.invokeConverted(isStatic ? null : target, values);
        for (int i = values.length - 1; i >= 0; i--) {
            values[i] = null;
        }
        switch (returnKind) {
            case VOID:
                return UNDEFINED;
            case BOOLEAN:
                return (Boolean) result ? TRUE : FALSE;
            case INT:
                f.num = (Integer) result;
                return INTEGER;
            case FLOAT:
            case DOUBLE:
            case SMALL_INT:
                f.num = ((Number) result).doubleValue();
                return NUMBER;
            case CHAR:
                f.num = (Character) result;
                return NUMBER;
            case LONG:
                return result;
            default:
                return result == null ? null : toScript(f, result, returnType);
        }
    }

    /**
     * Calls a method for compiled code, returning a script value or NOT_FOUND if only the general
     * code can do it. The frame is that of {@link CodeSite}.
     */
    static Object call(
            TreeFrame f,
            NativeJavaMethod function,
            NativeJavaObject wrapper,
            Object[] args,
            Site site) {
        ExecutableBox method = select(function, args, site);
        if (method == null) {
            return UNKNOWN;
        }
        JavaMethod java = of(method);
        Object target = java.isStatic ? null : wrapper.javaObject;
        if (java.types.length != args.length
                || java.varArgs
                || !java.isStatic && !java.targetClass.isInstance(target)) {
            return UNKNOWN;
        }
        Map<VariableTypeInfo, TypeInfo> mapping =
                java.generic ? mapping(f, wrapper.staticType, site) : null;
        VarScope scope = f.scope;
        Object[] values = java.convert(f, args, mapping);
        Object result =
                function.isSuper()
                        ? function.invoke(method, target, values)
                        : method.invokeConverted(target, values);
        clear(values);
        switch (java.returnKind) {
            case VOID:
                return UNDEFINED;
            case FLOAT:
            case DOUBLE:
            case SMALL_INT:
                return ScriptRuntime.wrapNumber(((Number) result).doubleValue());
            case CHAR:
                return ScriptRuntime.wrapNumber((Character) result);
            case BOOLEAN:
            case INT:
            case LONG:
                return result;
            default:
                if (result == null) {
                    return null;
                }
                f.scope = scope;
                return TreeNode.toValue(f, java.toScript(f, result, java.returnType));
        }
    }

    /** Creates an object for compiled code, like {@link #call} does. */
    static Object construct(TreeFrame f, NativeJavaClass type, Object[] args, Site site) {
        ExecutableBox constructor =
                type.isConstructable() ? select(type.members.ctors, args, site) : null;
        if (constructor == null) {
            return UNKNOWN;
        }
        JavaMethod java = of(constructor);
        if (java.types.length != args.length || java.varArgs) {
            return UNKNOWN;
        }
        VarScope scope = f.scope;
        Object[] values = java.convert(f, args, null);
        Object object = constructor.newInstance(values);
        clear(values);
        f.scope = scope;
        return TreeNode.toValue(f, java.toScriptObject(f, object));
    }

    private static void clear(Object[] values) {
        for (int i = values.length - 1; i >= 0; i--) {
            values[i] = null;
        }
    }

    private static ExecutableBox select(NativeJavaMethod function, Object[] args, Site site) {
        ExecutableBox[] methods = function.methods;
        if (methods.length == 1) {
            return methods[0];
        }
        ResolvedOverload overload = site.overload;
        if (overload == null || site.methods != methods || !matches(args, overload)) {
            overload = null;
            ResolvedOverload[] known = function.overloadCache;
            if (known != null) {
                for (ResolvedOverload candidate : known) {
                    if (matches(args, candidate)) {
                        overload = candidate;
                        site.overload = candidate;
                        site.methods = methods;
                        break;
                    }
                }
            }
        }
        return overload != null && overload.index >= 0 ? methods[overload.index] : null;
    }

    private static boolean matches(Object[] args, ResolvedOverload overload) {
        Class<?>[] types = overload.types;
        if (types.length != args.length) {
            return false;
        }
        for (int i = 0; i < args.length; i++) {
            Class<?> type = type(args[i]);
            if (type != types[i] && (type != Double.class || types[i] != Integer.class)) {
                return false;
            }
        }
        return true;
    }

    /** Converts arguments, if possible without allocating an array. */
    private Object[] convert(
            TreeFrame f, Object[] args, Map<VariableTypeInfo, TypeInfo> mapping) {
        int count = args.length;
        if (count == 0) {
            return args;
        }
        if (mapping != null && mapping.isEmpty()) {
            mapping = null;
        }
        Object[] values = f.argumentArray(count);
        boolean shared = true;
        for (int i = 0; i < count; i++) {
            Object value = args[i];
            if (value == null && kinds[i] == OBJECT) {
                values[i] = null;
                continue;
            }
            Object converted = convert(value, i, mapping != null);
            if (converted == null) {
                if (shared) {
                    // this can run scripts that make other calls
                    values = values.clone();
                    shared = false;
                }
                converted = convertSlowly(args, i, mapping);
            }
            values[i] = converted;
        }
        return values;
    }

    /** Returns what to pass for an argument in simple cases, or null. */
    private Object convert(Object value, int i, boolean mapped) {
        switch (kinds[i]) {
            case INT:
                if (value instanceof Integer) {
                    return value;
                } else if (value instanceof Double) {
                    double num = (Double) value;
                    return JavaField.isInt(num) ? (Object) (int) num : null;
                }
                return null;
            case FLOAT:
                return JavaField.isNumber(value) ? (Object) ((Number) value).floatValue() : null;
            case DOUBLE:
                return value instanceof Double
                        ? value
                        : JavaField.isNumber(value)
                                ? (Object) ((Number) value).doubleValue()
                                : null;
            case BOOLEAN:
                return value instanceof Boolean ? value : null;
            case OBJECT:
                return mapped || value instanceof Number
                        ? null
                        : JavaField.convert(value, classes[i]);
            default:
                return null;
        }
    }

    private Object convertSlowly(
            Object[] args, int i, Map<VariableTypeInfo, TypeInfo> mapping) {
        Object value = args[i];
        boolean isFunction = value instanceof JSFunction;
        if (isFunction && lastClasses[i] == FUNCTION_CLASS) {
            return NativeJavaObject.createInterfaceAdapter(classes[i], (JSFunction) value);
        }
        // only overloads are checked when they are selected
        for (int j = i; j < types.length; j++) {
            if (classes[j] != OBJECT_CLASS
                    && NativeJavaObject.getConversionWeight(args[j], types[j])
                            >= NativeJavaObject.CONVERSION_NONE) {
                throw unsuitableArguments(args);
            }
        }
        TypeInfo type = mapping == null ? types[i] : types[i].consolidate(mapping);
        Object converted = Context.jsToJava(value, type);
        if (converted instanceof Delegator) {
            return ((Delegator) converted).getDelegee();
        }
        if (isFunction && converted != value && classes[i].isInterface()) {
            lastClasses[i] = FUNCTION_CLASS;
        }
        return converted;
    }
}
