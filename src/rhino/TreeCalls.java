/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.Arrays;

/** Nodes of function calls and object creation. */
final class TreeCalls {
    private TreeCalls() {}

    static Object[] arguments(TreeFrame f, TreeNode[] args) {
        if (args.length == 0) {
            return ScriptRuntime.emptyArgs;
        }
        Object[] values = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            values[i] = args[i].value(f);
        }
        return values;
    }

    /** Runs a function, returning a number in the frame of the caller. */
    static Object invoke(
            TreeFrame f,
            TreeFunction code,
            JSFunction function,
            VarScope scope,
            Object thisObj,
            Object newTarget,
            TreeNode[] args) {
        TreeFrame callee;
        Object[] array = null;
        if (code.collectsArguments) {
            array = arguments(f, args);
            callee = f.takeCallee(code.frameSize);
        } else {
            callee = f.takeCallee(code.frameSize);
            int params = code.paramCount;
            for (int i = 0; i < args.length; i++) {
                Object value = args[i].evalJava(f);
                if (i >= params) {
                    continue;
                }
                if (value == TreeNode.NUMBER) {
                    callee.nums[i] = f.num;
                    callee.vars[i] = value;
                } else {
                    setParameter(callee, i, f, value);
                }
            }
        }
        f.putCallee(callee);
        Object result = code.invoke(callee, function, scope, thisObj, array, newTarget);
        f.num = callee.num;
        return result;
    }

    /** Passes the last result of {@link TreeNode#evalJava} of a frame to a call it makes. */
    private static void setParameter(TreeFrame callee, int index, TreeFrame f, Object value) {
        if (value == TreeNode.JAVA) {
            callee.setJavaVar(index, f.java, f.javaClass);
        } else if (value == TreeNode.NUMBER || value == TreeNode.INTEGER) {
            callee.nums[index] = f.num;
            callee.vars[index] = TreeNode.NUMBER;
        } else {
            callee.vars[index] = value;
        }
    }

    /** Runs a function with an array of arguments. */
    static Object invoke(TreeFrame f, JSFunction function, Object thisObj, Object[] args) {
        TreeFunction code = function.getDescriptor().getTree();
        VarScope scope = function.getDeclarationScope();
        if (code == null || f.depth >= f.cx.treeDepthLimit) {
            return function.call(f.cx, scope, thisObj, args);
        }
        TreeFrame callee = f.takeCallee(code.frameSize);
        if (!code.collectsArguments) {
            System.arraycopy(args, 0, callee.vars, 0, Math.min(args.length, code.paramCount));
        }
        f.putCallee(callee);
        Object result =
                code.invoke(
                        callee,
                        function,
                        scope,
                        function.getThisObj(thisObj),
                        args,
                        function.getLexicalNewTarget());
        f.num = callee.num;
        return result;
    }

    abstract static class Call extends TreeNode {
        final TreeNode[] args;

        Call(TreeNode[] args) {
            this.args = args;
        }

        final Object call(TreeFrame f, Object target, Object thisObj) {
            return call(f, target, thisObj, args);
        }

        static Object call(TreeFrame f, Object target, Object thisObj, TreeNode[] args) {
            if (target instanceof JSFunction) {
                JSFunction function = (JSFunction) target;
                TreeFunction code = function.getDescriptor().getTree();
                if (code != null && f.depth < f.cx.treeDepthLimit) {
                    return invoke(
                            f,
                            code,
                            function,
                            function.getDeclarationScope(),
                            function.getThisObj(thisObj),
                            function.getLexicalNewTarget(),
                            args);
                }
            }
            Object[] values = arguments(f, args);
            return ScriptRuntime.toCallable(target).call(f.cx, f.scope, thisObj, values);
        }
    }

    static final class CallName extends Call {
        private final String name;
        private final boolean optional;
        private NameLookup lookup;

        CallName(String name, TreeNode[] args, boolean optional) {
            super(args);
            this.name = name;
            this.optional = optional;
        }

        @Override
        Object eval(TreeFrame f) {
            NameLookup lookup = this.lookup;
            if (lookup != null) {
                Object target = lookup.read(f);
                if (target instanceof Callable) {
                    return call(f, target, Undefined.SCRIPTABLE_UNDEFINED);
                }
            }
            this.lookup = NameLookup.find(f.cx, f.scope, name, lookup);
            Object target = ScriptRuntime.getNameCallTarget(name, f.cx, f.scope, optional);
            Object thisObj = ScriptRuntime.takeLookupThis(f.cx);
            if (optional && isNullish(target)) {
                return UNDEFINED;
            }
            return call(f, target, thisObj);
        }
    }

    static final class CallProperty extends Call {
        private final TreeNode object;
        private final String name;
        private final boolean optional;
        private final JavaSite site;
        private final PropertySite property;
        private final JavaMethod.Site javaCall = new JavaMethod.Site();

        /** Function.prototype.call or apply if this may call one of them, or null. */
        private final JSDescriptor<JSFunction> builtin;

        /** What Function.prototype.call passes on, or null if this can't be a call to it. */
        private final TreeNode[] functionArgs;

        CallProperty(TreeNode object, String name, TreeNode[] args, boolean optional) {
            super(args);
            this.object = object;
            this.name = name;
            this.optional = optional;
            site = new JavaSite(name, true);
            property = new PropertySite(name, false);
            boolean isCall = name.equals("call");
            builtin =
                    isCall
                            ? BaseFunction.CALL_DESCRIPTOR
                            : name.equals("apply") && args.length <= 2
                                    ? BaseFunction.APPLY_DESCRIPTOR
                                    : null;
            functionArgs =
                    isCall ? Arrays.copyOfRange(args, Math.min(1, args.length), args.length) : null;
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = evalJava(f);
            return toEval(f, value);
        }

        @Override
        boolean test(TreeFrame f) {
            Object value = evalJava(f);
            return value == TRUE || value != FALSE && isTrue(f, value);
        }

        @Override
        Object evalJava(TreeFrame f) {
            Object o = object.evalJava(f);
            JavaMember member;
            JavaSite.Plain plain;
            JavaSite.Entry entry;
            NativeJavaObject wrapper;
            if (o == JAVA) {
                if ((plain = site.plain).type == f.javaClass) {
                    f.javaObject = f.java;
                    f.javaWrapper = null;
                    member = plain.member;
                } else {
                    member = site.find(f, o);
                }
            } else if (o != null
                    && (entry = site.first) != null
                    && entry.wrapperClass == o.getClass()
                    && (wrapper = (NativeJavaObject) o).members == entry.members) {
                f.javaObject = wrapper.javaObject;
                f.javaWrapper = wrapper;
                member = entry.member;
            } else {
                member = o instanceof ScriptableObject ? null : site.find(f, o);
            }
            if (member != null && member.function != null) {
                return JavaMethod.call(f, member.function, args, javaCall);
            }
            if (o instanceof ScriptableObject) {
                Object target = property.get(f, (ScriptableObject) o);
                if (target instanceof JSFunction) {
                    JSDescriptor<?> descriptor = ((JSFunction) target).getDescriptor();
                    if (builtin != null && builtin == descriptor && o instanceof JSFunction) {
                        return callFunction(f, (JSFunction) o, (JSFunction) target);
                    }
                    int operation = descriptor.mathOperation;
                    return operation != 0 && NativeMath.argumentCount(operation) == args.length
                            ? callMath(f, operation)
                            : call(f, target, o);
                }
            }
            o = toValue(f, o);
            if (member instanceof JavaMember.Absent) {
                Object target = member.get(f);
                if (target instanceof JSFunction) {
                    return call(f, target, o);
                }
            }
            Object target = ScriptRuntime.getPropCallTarget(o, name, f.cx, f.scope, optional);
            Object thisObj = ScriptRuntime.takeLookupThis(f.cx);
            if (optional && isNullish(target)) {
                return UNDEFINED;
            }
            return call(f, target, thisObj);
        }

        /** Runs Function.prototype.call or apply without calling it. */
        private Object callFunction(TreeFrame f, JSFunction function, JSFunction caller) {
            Object thisObj =
                    ScriptRuntime.getApplyOrCallThis(
                            f.cx,
                            caller.getDeclarationScope(),
                            args.length == 0 ? null : args[0].value(f),
                            args.length,
                            function);
            if (functionArgs != null) {
                return call(f, function, thisObj, functionArgs);
            }
            Object values = args.length < 2 ? null : args[1].value(f);
            return invoke(f, function, thisObj, ScriptRuntime.getApplyArguments(f.cx, values));
        }

        private Object callMath(TreeFrame f, int operation) {
            Object x = args[0].eval(f);
            double xNum = f.num;
            Object y = args.length > 1 ? args[1].eval(f) : NUMBER;
            double yNum = f.num;
            if (!isNumber(x) || !isNumber(y)) {
                xNum = ScriptRuntime.toNumber(box(x, xNum));
                yNum = ScriptRuntime.toNumber(box(y, yNum));
            } else {
                xNum = number(x, xNum);
                yNum = number(y, yNum);
            }
            f.num = NativeMath.apply(operation, xNum, yNum);
            return NUMBER;
        }
    }

    static final class CallElement extends Call {
        private final TreeNode object, index;
        private final boolean optional;

        CallElement(TreeNode object, TreeNode index, TreeNode[] args, boolean optional) {
            super(args);
            this.object = object;
            this.index = index;
            this.optional = optional;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.value(f);
            Object target =
                    ScriptRuntime.getElemCallTarget(
                            o, index.value(f), f.cx, f.scope, optional);
            Object thisObj = ScriptRuntime.takeLookupThis(f.cx);
            if (optional && isNullish(target)) {
                return UNDEFINED;
            }
            return call(f, target, thisObj);
        }
    }

    static final class CallValue extends Call {
        private final TreeNode function;
        private final boolean optional;

        CallValue(TreeNode function, TreeNode[] args, boolean optional) {
            super(args);
            this.function = function;
            this.optional = optional;
        }

        @Override
        Object eval(TreeFrame f) {
            Object target = function.value(f);
            if (target instanceof Callable) {
                return call(f, target, Undefined.SCRIPTABLE_UNDEFINED);
            }
            if (!optional && function instanceof TreeExpressions.GetVar) {
                int var = ((TreeExpressions.GetVar) function).var;
                JSDescriptor<?> descriptor = f.frameDescriptor();
                if (var < descriptor.getParamAndVarCount()) {
                    throw ScriptRuntime.notFunctionError(
                            target, descriptor.getParamOrVarName(var));
                }
            }
            target = ScriptRuntime.getValueCallTarget(target, f.cx, optional);
            Object thisObj = ScriptRuntime.takeLookupThis(f.cx);
            if (optional && isNullish(target)) {
                return UNDEFINED;
            }
            return call(f, target, thisObj);
        }
    }

    /** Looks up the function a call would run, leaving the object to call it on in the context. */
    static final class CallTarget extends TreeNode {
        private final TreeNode object, index;
        private final String name;
        private final boolean optional;

        /** Looks up a property, a name if object is null, or uses the object if both keys are. */
        CallTarget(TreeNode object, TreeNode index, String name, boolean optional) {
            this.object = object;
            this.index = index;
            this.name = name;
            this.optional = optional;
        }

        @Override
        Object eval(TreeFrame f) {
            if (object == null) {
                return ScriptRuntime.getNameCallTarget(name, f.cx, f.scope, optional);
            }
            Object o = object.value(f);
            if (name != null) {
                return ScriptRuntime.getPropCallTarget(o, name, f.cx, f.scope, optional);
            }
            if (index != null) {
                return ScriptRuntime.getElemCallTarget(
                        o, index.value(f), f.cx, f.scope, optional);
            }
            return ScriptRuntime.getValueCallTarget(o, f.cx, optional);
        }
    }

    /** A call that may be a direct eval, that calls a method of super, or that makes a reference. */
    static final class SpecialCall extends TreeNode {
        static final int EVAL = 0, SUPER = 1, REFERENCE = 2;

        private final TreeNode target;
        private final TreeNode[] args;
        private final boolean optional;
        private final int kind, callType, line;

        SpecialCall(
                TreeNode target,
                TreeNode[] args,
                boolean optional,
                int kind,
                int callType,
                int line) {
            this.target = target;
            this.args = args;
            this.optional = optional;
            this.kind = kind;
            this.callType = callType;
            this.line = line;
        }

        @Override
        Object eval(TreeFrame f) {
            Object function = target.eval(f);
            Object thisObj = ScriptRuntime.takeLookupThis(f.cx);
            if (optional && isNullish(function)) {
                return UNDEFINED;
            }
            Object[] values = arguments(f, args);
            Callable callable = ScriptRuntime.toCallable(function);
            if (kind == SUPER) {
                return callable.call(f.cx, f.scope, f.thisObj, values);
            }
            if (kind == REFERENCE) {
                return ScriptRuntime.callRef(callable, thisObj, values, f.cx);
            }
            return ScriptRuntime.callSpecial(
                    f.cx,
                    callable,
                    thisObj,
                    values,
                    f.scope,
                    f.thisObj,
                    callType,
                    f.frameDescriptor().getSourceName(),
                    line,
                    false);
        }
    }

    static final class New extends TreeNode {
        private final TreeNode constructor;
        private final TreeNode[] args;
        private final int callType;
        private final JavaMethod.Site javaCall = new JavaMethod.Site();

        New(TreeNode constructor, TreeNode[] args, int callType) {
            this.constructor = constructor;
            this.args = args;
            this.callType = callType;
        }

        @Override
        Object eval(TreeFrame f) {
            return toEval(f, evalJava(f));
        }

        @Override
        Object evalJava(TreeFrame f) {
            Object target = constructor.value(f);
            Context cx = f.cx;
            if (callType != Node.NON_SPECIALCALL) {
                return ScriptRuntime.newSpecial(cx, target, arguments(f, args), f.scope, callType);
            }
            if (target instanceof JSFunction) {
                JSFunction function = (JSFunction) target;
                JSDescriptor<?> descriptor = function.getDescriptor();
                TreeFunction code = descriptor.getConstructorTree();
                if (code != null
                        && f.depth < cx.treeDepthLimit
                        && (descriptor.isClassConstructor()
                                ? !descriptor.isDerivedConstructor()
                                : function.getHomeObject() == null)) {
                    // arguments come first, as they can replace the prototype
                    return construct(f, code, function);
                }
            }
            if (target != null && target.getClass() == NativeJavaClass.class) {
                return JavaMethod.construct(f, (NativeJavaClass) target, args, javaCall);
            }
            Object[] values = arguments(f, args);
            if (!(target instanceof Constructable)) {
                throw ScriptRuntime.notFunctionError(target);
            }
            return ((Constructable) target).construct(cx, f.scope, values);
        }

        private Object construct(TreeFrame f, TreeFunction code, JSFunction function) {
            Object[] array = null;
            TreeFrame callee;
            if (code.collectsArguments) {
                array = arguments(f, args);
                callee = f.takeCallee(code.frameSize);
            } else {
                callee = f.takeCallee(code.frameSize);
                for (int i = 0; i < args.length; i++) {
                    Object value = args[i].evalJava(f);
                    if (i < code.paramCount) {
                        setParameter(callee, i, f, value);
                    }
                }
            }
            Scriptable object = function.createObject(f.cx, f.scope);
            ObjectSlotMap map = code.prepareInstance(object);
            if (function.getDescriptor().isClassConstructor()) {
                ClassRuntime.initializeInstance(f.cx, f.scope, object, function);
            }
            f.putCallee(callee);
            Object result =
                    code.invoke(
                            callee,
                            function,
                            function.getDeclarationScope(),
                            object,
                            array,
                            function);
            code.finishInstance(map);
            return result instanceof Scriptable && !Undefined.isUndefined(result) ? result : object;
        }
    }
}
