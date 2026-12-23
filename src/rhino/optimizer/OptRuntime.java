/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino.optimizer;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import rhino.Callable;
import rhino.CodeSite;
import rhino.Context;
import rhino.ContextFactory;
import rhino.ES6Generator;
import rhino.JSFunction;
import rhino.JavaScriptException;
import rhino.NativeGenerator;
import rhino.NativeIterator;
import rhino.NewLiteralStorage;
import rhino.Script;
import rhino.ScriptRuntime;
import rhino.Scriptable;
import rhino.ScriptableObject;
import rhino.TopLevel;
import rhino.Undefined;
import rhino.VarScope;

public final class OptRuntime extends ScriptRuntime {
    public static final Integer oneObj = Integer.valueOf(1);
    public static final Integer minusOneObj = Integer.valueOf(-1);

    public static void throwTypeErrorById(String id, Object... args) {
        throw ScriptRuntime.typeErrorById(id, args);
    }

    /** Implement ....() call shrinking optimizer code. */
    public static Object call0(Callable fun, Scriptable thisObj, Context cx, VarScope scope) {
        return fun.call(cx, scope, thisObj, ScriptRuntime.emptyArgs);
    }

    public static Object call0Optional(
            Callable fun, Scriptable thisObj, Context cx, VarScope scope) {
        if (fun == null) {
            return Undefined.instance;
        }
        return call0(fun, thisObj, cx, scope);
    }

    /** Implement ....(arg) call shrinking optimizer code. */
    public static Object call1(
            Callable fun, Scriptable thisObj, Object arg0, Context cx, VarScope scope) {
        return fun.call(cx, scope, thisObj, new Object[] {arg0});
    }

    /** Implement ....(arg0, arg1) call shrinking optimizer code. */
    public static Object call2(
            Callable fun,
            Scriptable thisObj,
            Object arg0,
            Object arg1,
            Context cx,
            VarScope scope) {
        return fun.call(cx, scope, thisObj, new Object[] {arg0, arg1});
    }

    /** Implement ....(arg0, arg1, ...) call shrinking optimizer code. */
    public static Object callN(
            Callable fun, Scriptable thisObj, Object[] args, Context cx, VarScope scope) {
        return fun.call(cx, scope, thisObj, args);
    }

    /** Implement name(args) call shrinking optimizer code. */
    @Deprecated(since = "1.8.1", forRemoval = true)
    @SuppressWarnings("removal")
    public static Object callName(Object[] args, String name, Context cx, VarScope scope) {
        Callable f = getNameFunctionAndThis(name, cx, scope);
        Scriptable thisObj = lastStoredScriptable(cx);
        return f.call(cx, scope, thisObj, args);
    }

    /** Implement name() call shrinking optimizer code. */
    @Deprecated(since = "1.8.1", forRemoval = true)
    @SuppressWarnings("removal")
    public static Object callName0(String name, Context cx, VarScope scope) {
        Callable f = getNameFunctionAndThis(name, cx, scope);
        Scriptable thisObj = lastStoredScriptable(cx);
        return f.call(cx, scope, thisObj, ScriptRuntime.emptyArgs);
    }

    @Deprecated(since = "1.8.1", forRemoval = true)
    @SuppressWarnings("removal")
    public static Object callName0Optional(String name, Context cx, VarScope scope) {
        Callable f = getNameFunctionAndThisOptional(name, cx, scope);
        if (f == null) {
            return Undefined.instance;
        }
        Scriptable thisObj = lastStoredScriptable(cx);
        return f.call(cx, scope, thisObj, ScriptRuntime.emptyArgs);
    }

    /** Implement x.property() call shrinking optimizer code. */
    @Deprecated(since = "1.8.1", forRemoval = true)
    @SuppressWarnings("removal")
    public static Object callProp0(Object value, String property, Context cx, VarScope scope) {
        Callable f = getPropFunctionAndThis(value, property, cx, scope);
        Scriptable thisObj = lastStoredScriptable(cx);
        return f.call(cx, scope, thisObj, ScriptRuntime.emptyArgs);
    }

    @Deprecated(since = "1.8.1", forRemoval = true)
    @SuppressWarnings("removal")
    public static Object callProp0Optional(
            Object value, String property, Context cx, VarScope scope) {
        Callable f = getPropFunctionAndThisOptional(value, property, cx, scope);
        if (f == null) {
            return Undefined.instance;
        }
        Scriptable thisObj = lastStoredScriptable(cx);
        return f.call(cx, scope, thisObj, ScriptRuntime.emptyArgs);
    }

    // Operations of sites (see DynamicOp), which are created when they first run

    /**
     * See {@link ScriptRuntime#getValueCallTarget}. This only leaves a this object in the context
     * if it isn't undefined.
     */
    public static Object getUsualCallTarget(Object value, Context cx, boolean isOptional) {
        return value instanceof Callable
                ? withUsualThis(value, cx)
                : getValueCallTarget(value, cx, isOptional);
    }

    /** See {@link CodeSite#fillLiteral}. */
    public static void fillLiteral(
            Scriptable object,
            Object[] values,
            CodeSite[] sites,
            int index,
            String names,
            Context cx,
            VarScope scope) {
        CodeSite.get(sites, index, null).fillLiteral(object, values, names, cx, scope);
    }

    public static Object propIncrement(
            Object object,
            Context cx,
            VarScope scope,
            int mask,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).propIncrement(object, cx, scope, mask);
    }

    public static Object nameIncrement(
            VarScope scope, Context cx, int mask, CodeSite[] sites, int index, String name) {
        return CodeSite.get(sites, index, name).nameIncrement(scope, cx, mask);
    }

    public static Object propGet(
            Object object,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).propGet(object, cx, scope);
    }

    public static Object propGetNoWarn(
            Object object,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).propGetNoWarn(object, cx, scope);
    }

    public static Object propGetWithThis(
            Object object,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).propGetWithThis(object, cx, scope);
    }

    public static Object propGetWithThisOptional(
            Object object,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).propGetWithThisOptional(object, cx, scope);
    }

    public static Object propSet(
            Object object,
            Object value,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).propSet(object, value, cx, scope);
    }

    public static Object propGetElement(
            Object object,
            Object element,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int site) {
        return CodeSite.get(sites, site, null).propGetElement(object, element, cx, scope);
    }

    public static Object propGetIndex(
            Object object,
            double index,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int site) {
        return CodeSite.get(sites, site, null).propGetIndex(object, index, cx, scope);
    }

    public static Object propSetElement(
            Object object,
            Object element,
            Object value,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int site) {
        return CodeSite.get(sites, site, null).propSetElement(object, element, value, cx, scope);
    }

    public static Object propSetIndex(
            Object object,
            double index,
            Object value,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int site) {
        return CodeSite.get(sites, site, null).propSetIndex(object, index, value, cx, scope);
    }

    public static Object nameGet(
            VarScope scope,
            Context cx,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).nameGet(scope, cx);
    }

    public static Object nameGetWithThis(
            VarScope scope,
            Context cx,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).nameGetWithThis(scope, cx);
    }

    public static Object nameGetWithThisOptional(
            VarScope scope,
            Context cx,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).nameGetWithThisOptional(scope, cx);
    }

    public static Object nameSet(
            VarScope bound,
            Object value,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).nameSet(bound, value, cx, scope);
    }

    public static Object nameSetStrict(
            VarScope bound,
            Object value,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int index,
            String name) {
        return CodeSite.get(sites, index, name).nameSetStrict(bound, value, cx, scope);
    }

    public static Object call(
            Object target,
            Object thisObj,
            Object[] args,
            Context cx,
            VarScope scope,
            CodeSite[] sites,
            int index) {
        return CodeSite.get(sites, index, null).call(target, thisObj, args, cx, scope);
    }

    public static Object create(
            Object constructor,
            Context cx,
            VarScope scope,
            Object[] args,
            CodeSite[] sites,
            int index) {
        return CodeSite.get(sites, index, null).create(constructor, cx, scope, args);
    }

    // Generic implementations of the named dynamic operations (see DynamicOp), which receive the
    // name last. They reorder arguments to match the ScriptRuntime methods.

    public static Object propGetSuper(
            Object superObj,
            Context cx,
            VarScope scope,
            Object thisObj,
            boolean noWarn,
            String name) {
        return getSuperProp(superObj, name, cx, scope, thisObj, noWarn);
    }

    public static Object propSetSuper(
            Object superObj,
            Object value,
            Context cx,
            VarScope scope,
            Object thisObj,
            String name) {
        return setSuperProp(superObj, name, value, cx, scope, thisObj);
    }

    public static VarScope nameBind(VarScope scope, Context cx, String name) {
        return bind(cx, scope, name);
    }

    public static Object add(Object val1, double val2, Context cx) {
        if (val1 instanceof Double) {
            return ((Double) val1) + val2;
        }
        if (val1 instanceof Integer) {
            return ((Integer) val1) + val2;
        }
        return ScriptRuntime.add(val1, val2, cx);
    }

    public static Object add(double val1, Object val2, Context cx) {
        if (val2 instanceof Double) {
            return val1 + ((Double) val2);
        }
        if (val2 instanceof Integer) {
            return val1 + ((Integer) val2);
        }
        return ScriptRuntime.add(val1, val2, cx);
    }

    /**
     * @deprecated Use {@link #elemIncrDecr(Object, double, Context, VarScope, int)} instead
     */
    @Deprecated
    public static Object elemIncrDecr(Object obj, double index, Context cx, int incrDecrMask) {
        return elemIncrDecr(obj, index, cx, getTopCallScope(cx), incrDecrMask);
    }

    public static Object elemIncrDecr(
            Object obj, double index, Context cx, VarScope scope, int incrDecrMask) {
        return ScriptRuntime.elemIncrDecr(obj, Double.valueOf(index), cx, scope, incrDecrMask);
    }

    public static Object[] padStart(Object[] currentArgs, int count) {
        Object[] result = new Object[currentArgs.length + count];
        System.arraycopy(currentArgs, 0, result, count, currentArgs.length);
        return result;
    }

    public static void initFunction(
            JSFunction fn, int functionType, boolean hoist, VarScope scope, Context cx) {
        ScriptRuntime.initFunction(cx, scope, fn, functionType, false);
        if (hoist) {
            while (scope.isNestedScope()) {
                scope = scope.getParentScope();
            }
            scope.put(fn.getFunctionName(), scope, fn);
        }
    }

    public static Object callSpecial(
            Context cx,
            Callable fun,
            Scriptable thisObj,
            Object[] args,
            VarScope scope,
            Scriptable callerThis,
            int callType,
            String fileName,
            int lineNumber,
            boolean isOptionalChainingCall) {
        return ScriptRuntime.callSpecial(
                cx,
                fun,
                thisObj,
                args,
                scope,
                callerThis,
                callType,
                fileName,
                lineNumber,
                isOptionalChainingCall);
    }

    public static Object newObjectSpecial(
            Context cx,
            Object fun,
            Object[] args,
            VarScope scope,
            Scriptable callerThis,
            int callType) {
        return ScriptRuntime.newSpecial(cx, fun, args, scope, callType);
    }

    public static Double wrapDouble(double num) {
        if (Double.isNaN(num)) {
            return NaNobj;
        }
        return Double.valueOf(num);
    }

    static String encodeIntArray(int[] array) {
        // XXX: this extremely inefficient for small integers
        if (array == null) {
            return null;
        }
        int n = array.length;
        char[] buffer = new char[1 + n * 2];
        buffer[0] = 1;
        for (int i = 0; i != n; ++i) {
            int value = array[i];
            int shift = 1 + i * 2;
            buffer[shift] = (char) (value >>> 16);
            buffer[shift + 1] = (char) value;
        }
        return new String(buffer);
    }

    private static int[] decodeIntArray(String str, int arraySize) {
        // XXX: this extremely inefficient for small integers
        if (arraySize == 0) {
            if (str != null) throw new IllegalArgumentException();
            return null;
        }
        if (str.length() != 1 + arraySize * 2 && str.charAt(0) != 1) {
            throw new IllegalArgumentException();
        }
        int[] array = new int[arraySize];
        for (int i = 0; i != arraySize; ++i) {
            int shift = 1 + i * 2;
            array[i] = (str.charAt(shift) << 16) | str.charAt(shift + 1);
        }
        return array;
    }

    public static Scriptable newArrayLiteral(
            Object[] objects, String encodedInts, int skipCount, Context cx, VarScope scope) {
        int[] skipIndexes = decodeIntArray(encodedInts, skipCount);
        return newArrayLiteral(objects, skipIndexes, cx, scope);
    }

    // Work around because our bytecode generator can't handle the
    // appropriate scaffolding for calling static interface methods.
    @SafeVarargs
    public static <E> List<E> listOf(E... items) {
        return Collections.unmodifiableList(Arrays.asList(items));
    }

    public static void main(final Script script, final String[] args) {
        ContextFactory.getGlobal()
                .call(
                        cx -> {
                            TopLevel global = getGlobal(cx);

                            // get the command line arguments and define "arguments"
                            // array in the top-level object
                            Object[] argsCopy = new Object[args.length];
                            System.arraycopy(args, 0, argsCopy, 0, args.length);
                            Scriptable argsObj = cx.newArray(global, argsCopy);
                            global.defineProperty("arguments", argsObj, ScriptableObject.DONTENUM);
                            script.exec(cx, global, global.getGlobalThis());
                            return null;
                        });
    }

    public static void throwStopIteration(Object scope, Object genState) {
        Object value = getGeneratorReturnValue(genState);
        Object si =
                (value == Undefined.instance)
                        ? NativeIterator.getStopIterationObject((VarScope) scope)
                        : new NativeIterator.StopIteration(value);
        throw new JavaScriptException(si, "", 0);
    }

    public static Scriptable createNativeGenerator(
            Context cx,
            VarScope scope,
            Scriptable thisObj,
            JSFunction funObj,
            int maxLocals,
            int maxStack) {
        GeneratorState gs = new GeneratorState(scope, thisObj, maxLocals, maxStack);
        if (cx.getLanguageVersion() >= Context.VERSION_ES6) {
            return new ES6Generator(scope, funObj, gs);
        } else {
            return new NativeGenerator(scope, funObj, gs);
        }
    }

    public static Object[] getGeneratorStackState(Object obj) {
        GeneratorState rgs = (GeneratorState) obj;
        if (rgs.stackState == null) rgs.stackState = new Object[rgs.maxStack];
        return rgs.stackState;
    }

    public static Object[] getGeneratorLocalsState(Object obj) {
        GeneratorState rgs = (GeneratorState) obj;
        if (rgs.localsState == null) rgs.localsState = new Object[rgs.maxLocals];
        return rgs.localsState;
    }

    public static void setGeneratorReturnValue(Object obj, Object val) {
        GeneratorState rgs = (GeneratorState) obj;
        rgs.returnValue = val;
    }

    public static Object getGeneratorReturnValue(Object obj) {
        GeneratorState rgs = (GeneratorState) obj;
        return rgs.returnValue;
    }

    public static boolean isNullOrUndefined(Object obj) {
        return obj == null || Undefined.isUndefined(obj);
    }

    public static void spread(
            Context cx,
            VarScope scope,
            NewLiteralStorage store,
            Object source,
            int sourcePosition) {
        store.spread(cx, scope, source, sourcePosition);
    }

    public static class GeneratorState {
        static final String CLASS_NAME =
                "rhino/optimizer/OptRuntime$GeneratorState";

        @SuppressWarnings("unused")
        public int resumptionPoint;

        static final String resumptionPoint_NAME = "resumptionPoint";
        static final String resumptionPoint_TYPE = "I";

        @SuppressWarnings("unused")
        public final Scriptable thisObj;

        @SuppressWarnings("unused")
        public final VarScope activationFrame;

        static final String activationFrame_NAME = "activationFrame";
        static final String activationFrame_TYPE = "Lrhino/VarScope;";
        static final String thisObj_NAME = "thisObj";
        static final String thisObj_TYPE = "Lrhino/Scriptable;";

        Object[] stackState;
        Object[] localsState;
        int maxLocals;
        int maxStack;
        Object returnValue = Undefined.instance;

        GeneratorState(VarScope activationFrame, Scriptable thisObj, int maxLocals, int maxStack) {
            this.activationFrame = activationFrame;
            this.thisObj = thisObj;
            this.maxLocals = maxLocals;
            this.maxStack = maxStack;
        }
    }
}
