/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// API class

package rhino;

import rhino.lc.type.TypeInfo;

/**
 * A script function for Java code to call, see {@link InterfaceFactory}. Each method calls the
 * function and only differs in what it converts the result to. The arrays of arguments must not be
 * used again.
 */
public final class ScriptCallback {
    private final ContextFactory contextFactory;
    private final Callable function;
    private final VarScope topScope;
    private final boolean ignoresThis;
    // the class of the last first argument that had a plain wrapper
    private PlainClass argClass;
    private Object self;
    private Scriptable wrappedSelf;

    ScriptCallback(ContextFactory contextFactory, Callable function, VarScope topScope) {
        this.contextFactory = contextFactory;
        this.function = function;
        this.topScope = topScope;
        ignoresThis =
                function instanceof JSFunction
                        && ((JSFunction) function).getDescriptor().hasLexicalThis();
    }

    /** Sets the object that functions get as this. */
    void setSelf(Object self) {
        this.self = self;
    }

    /** Calls the function and ignores its result. */
    public void run(Object... args) {
        call(args);
    }

    /** Calls the function and returns its result as a Java object. */
    public Object get(Object... args) {
        return Context.jsToJava(call(args), Object.class);
    }

    /** Calls the function and returns its result as a boolean. */
    public boolean test(Object... args) {
        Object result = call(args);
        return (Boolean)
                (result instanceof Boolean ? result : Context.jsToJava(result, Boolean.TYPE));
    }

    /** Calls the function and returns its result as a number. */
    public double number(Object... args) {
        Object result = call(args);
        if (!(result instanceof Number)) {
            result = Context.jsToJava(result, Double.TYPE);
        }
        return ((Number) result).doubleValue();
    }

    private Object call(Object[] args) {
        // entering a context is only needed on threads that have none
        Context cx = Context.getCurrentContext();
        return cx != null ? call(cx, args) : contextFactory.call(c -> call(c, args));
    }

    private Object call(Context cx, Object[] args) {
        if (function instanceof JSFunction) {
            JSFunction function = (JSFunction) this.function;
            TreeFrame caller = TreeFrame.current(cx);
            TreeFrame f = TreeFunction.frameForJava(cx, caller, function);
            if (f != null) {
                int count = Math.min(args.length, f.code.paramCount);
                for (int i = 0; i < count; i++) {
                    Object arg = args[i];
                    if (isPlain(cx, arg)) {
                        f.setJavaVar(i, arg, argClass);
                    } else {
                        f.setVar(i, wrap(cx, arg));
                    }
                }
                return TreeFunction.callFromJava(cx, caller, f, function, topScope, self(cx));
            }
        }
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            args[i] = isPlain(cx, arg) ? argClass.wrap(topScope, arg) : wrap(cx, arg);
        }
        return function.call(cx, topScope, self(cx), args);
    }

    /** Returns whether the last class applies to an argument. */
    private boolean isPlain(Context cx, Object arg) {
        PlainClass plain = argClass;
        return arg != null
                && plain != null
                && plain.cl == arg.getClass()
                && plain.factory == cx.getWrapFactory();
    }

    private Object wrap(Context cx, Object arg) {
        if (arg == null
                || arg instanceof String
                || arg instanceof Number
                || arg instanceof Boolean
                || arg instanceof Scriptable) {
            return arg;
        }
        WrapFactory factory = cx.getWrapFactory();
        Object wrapped = factory.wrap(cx, topScope, arg, TypeInfo.NONE);
        if (PlainClass.isPlain(wrapped, arg)) {
            argClass = new PlainClass(factory, (NativeJavaObject) wrapped, TypeInfo.NONE);
        }
        return wrapped;
    }

    private Scriptable self(Context cx) {
        if (ignoresThis) {
            return Undefined.SCRIPTABLE_UNDEFINED;
        }
        Scriptable wrapped = wrappedSelf;
        if (wrapped == null) {
            wrapped =
                    cx.getWrapFactory().wrapAsJavaObject(cx, topScope, self, TypeInfo.NONE);
            wrappedSelf = wrapped;
        }
        return wrapped;
    }
}
