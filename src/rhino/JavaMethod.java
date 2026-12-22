/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.Collections;
import java.util.Map;
import rhino.lc.member.ExecutableBox;
import rhino.lc.type.ParameterizedTypeInfo;
import rhino.lc.type.TypeInfo;
import rhino.lc.type.TypeInfoFactory;
import rhino.lc.type.VariableTypeInfo;

/** Calls one Java method from {@link TreeFunction} code. */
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

    private final ExecutableBox method;
    private final TypeInfo[] types;
    private final Class<?>[] classes;
    private final byte[] kinds;
    private final TypeInfo returnType;
    private final int returnKind;
    private final boolean isStatic, varArgs;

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
        kinds = new byte[types.length];
        classes = new Class<?>[types.length];
        boolean generic = false;
        for (int i = 0; i < types.length; i++) {
            classes[i] = types[i].asClass();
            kinds[i] = (byte) kind(classes[i]);
            generic |=
                    types[i] instanceof VariableTypeInfo
                            || types[i] instanceof ParameterizedTypeInfo
                            || types[i].isArray();
        }
        this.generic = generic;
        caller = MethodCaller.instance;
        handle = caller == null ? 0 : caller.prepare(method.asMethod());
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

    /** What one call in the source remembers. */
    static final class Site {
        private ResolvedOverload overload;
        private TypeInfo mappedType;
        private Map<VariableTypeInfo, TypeInfo> mapping;
    }

    /** Calls a method of the object in {@link TreeFrame#javaObject}. */
    static Object call(TreeFrame f, NativeJavaMethod function, TreeNode[] args, Site site) {
        Object target = f.javaObject;
        NativeJavaObject wrapper = f.javaWrapper;
        PlainClass type = f.javaClass;
        // the first register is for the target
        int count = args.length, base = f.registers, start = base + 1;
        f.reserveRegisters(start + count);
        for (int i = 0; i < count; i++) {
            Object value = args[i].evalJava(f);
            int register = start + i;
            if (value == TreeNode.NUMBER || value == TreeNode.INTEGER) {
                value = TreeNode.NUMBER;
                f.registerNums[register] = f.num;
            } else if (value == TreeNode.JAVA) {
                value = f.java;
                // tells objects that aren't script values apart
                f.registerNums[register] = 1;
            } else {
                f.registerNums[register] = 0;
            }
            f.registerValues[register] = value;
        }
        f.registers = base;

        ExecutableBox[] methods = function.methods;
        ExecutableBox method = null;
        if (methods.length == 1) {
            method = methods[0];
        } else {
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
            if (overload != null && overload.index >= 0) {
                method = methods[overload.index];
            }
        }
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
                    java.convertRegisters(f, start, mapping);
                    return java.callRegisters(f, target, start, !function.isSuper());
                }
                Object[] values = java.convert(f, start, mapping);
                return java.call(f, function, target, values);
            }
        }

        Object[] values = new Object[count];
        for (int i = 0; i < count; i++) {
            int register = start + i;
            values[i] = TreeNode.box(f.registerValues[register], f.registerNums[register]);
            f.registerValues[register] = null;
        }
        Object thisObj = wrapper;
        if (wrapper == null) {
            thisObj = type.wrap(f.topLevel(), target);
        }
        return function.call(f.cx, f.scope, thisObj, values);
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
    private static boolean matches(TreeFrame f, int start, int count, ResolvedOverload overload) {
        Class<?>[] types = overload.types;
        if (types.length != count) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            Object value = f.registerValues[start + i];
            Class<?> type;
            if (value == TreeNode.NUMBER) {
                type = Double.class;
            } else if (value == null) {
                type = null;
            } else {
                type = value.getClass();
                if (type == NativeJavaObject.class) {
                    Object object = ((NativeJavaObject) value).javaObject;
                    type = object == null ? null : object.getClass();
                } else if (value instanceof Wrapper) {
                    Object object = ((Wrapper) value).unwrap();
                    type = object == null ? null : object.getClass();
                } else if (type == Integer.class) {
                    // which overload fits is the same for all numbers
                    type = Double.class;
                }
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
            registers[start + i] = null;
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
                    if (value == TreeNode.TRUE || value == TreeNode.FALSE) {
                        converted = value;
                    }
                    break;
                case OBJECT:
                    if (value == null) {
                        values[i] = null;
                        continue;
                    }
                    if (value != TreeNode.NUMBER && !mapped) {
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
                converted = convertSlowly(i, value, num, mapped ? mapping : null);
            }
            values[i] = converted;
        }
        return values;
    }

    private Object convertSlowly(
            int i, Object value, double num, Map<VariableTypeInfo, TypeInfo> mapping) {
        TypeInfo type = types[i];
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
                    if (value != TreeNode.NUMBER) {
                        nums[register] =
                                JavaField.isNumber(value)
                                        ? ((Number) value).doubleValue()
                                        : ((Number) convertSlowly(i, value, 0, null))
                                                .doubleValue();
                    }
                    break;
                case BOOLEAN:
                    longs[register] =
                            value == TreeNode.TRUE
                                            || value != TreeNode.FALSE
                                                    && (Boolean)
                                                            convertSlowly(
                                                                    i, value, nums[register], null)
                                    ? 1
                                    : 0;
                    break;
                case OBJECT:
                    if (value == null) {
                        break;
                    }
                    Object converted = null;
                    if (value != TreeNode.NUMBER && mapping == null) {
                        converted =
                                nums[register] != 0
                                        ? classes[i].isInstance(value) ? value : null
                                        : JavaField.convert(value, classes[i]);
                    }
                    if (converted == null) {
                        converted = convertSlowly(i, value, nums[register], mapping);
                    }
                    registers[register] = converted;
                    break;
                case INT:
                    if (TreeNode.isNumber(value)) {
                        double num = TreeNode.number(value, nums[register]);
                        if (JavaField.isInt(num)) {
                            longs[register] = (int) num;
                            break;
                        }
                    }
                // fall through
                default:
                    Object boxed = convertSlowly(i, value, nums[register], null);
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
        Object[] objects = f.registerValues;
        double[] doubles = f.registerNums;
        long[] longs = f.registerLongs;
        int[] args;
        if (isStatic) {
            args = REGISTERS[start];
        } else {
            objects[start - 1] = target;
            args = REGISTERS[start - 1];
        }
        Object result = null;
        try {
            switch (returnKind) {
                case FLOAT:
                case DOUBLE:
                    f.num = caller.callDouble(handle, virtual, args, longs, doubles, objects);
                    result = TreeNode.NUMBER;
                    break;
                case OBJECT:
                    result = caller.callObject(handle, virtual, args, longs, doubles, objects);
                    break;
                default:
                    long number = caller.callLong(handle, virtual, args, longs, doubles, objects);
                    if (returnKind == VOID) {
                        result = TreeNode.UNDEFINED;
                    } else if (returnKind == BOOLEAN) {
                        result = number != 0 ? TreeNode.TRUE : TreeNode.FALSE;
                    } else if (returnKind == LONG) {
                        result = number;
                    } else {
                        f.num = number;
                        result = returnKind == INT ? TreeNode.INTEGER : TreeNode.NUMBER;
                    }
                    break;
            }
        } catch (ContinuationPending e) {
            throw e;
        } catch (Throwable e) {
            throw Context.throwAsScriptRuntimeEx(e);
        }
        for (int i = start - 1, end = start + types.length; i < end; i++) {
            objects[i] = null;
        }
        return returnKind == OBJECT && result != null ? toScript(f, result, returnType) : result;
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
                return TreeNode.UNDEFINED;
            case BOOLEAN:
                return (Boolean) result ? TreeNode.TRUE : TreeNode.FALSE;
            case INT:
                f.num = (Integer) result;
                return TreeNode.INTEGER;
            case FLOAT:
            case DOUBLE:
            case SMALL_INT:
                f.num = ((Number) result).doubleValue();
                return TreeNode.NUMBER;
            case CHAR:
                f.num = (Character) result;
                return TreeNode.NUMBER;
            case LONG:
                return result;
            default:
                return result == null ? null : toScript(f, result, returnType);
        }
    }
}
