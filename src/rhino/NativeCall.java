/* -*- Mode: java; tab-width: 8; indent-tabs-mode: nil; c-basic-offset: 4 -*-
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import static rhino.ScriptableObject.CONST;
import static rhino.ScriptableObject.LEGACY_CONST;
import static rhino.ScriptableObject.PERMANENT;

/**
 * This class implements the activation object.
 *
 * <p>See ECMA 10.1.6
 *
 * @see rhino.Arguments
 * @author Norris Boyd
 */
public final class NativeCall extends DeclarationScope {
    private static final Object CALL_TAG = "Call";

    NativeCall(
            JSFunction function,
            Context cx,
            VarScope scope,
            Object[] args,
            boolean isArrow,
            boolean argsHasRest,
            boolean requiresArgumentObject) {
        super(scope);
        this.function = function;
        // leave prototype null

        this.originalArgs = (args == null) ? ScriptRuntime.emptyArgs : args;

        if (ScopeSlotMap.isSupported(cx)) {
            initVariables(cx, isArrow, argsHasRest, requiresArgumentObject);
            return;
        }

        // initialize values of arguments
        int paramAndVarCount = function.getParamAndVarCount();
        int paramCount = function.getParamCount();
        if (paramAndVarCount != 0) {
            if (argsHasRest) {
                Object[] vals;
                if (args.length >= paramCount) {
                    vals = new Object[args.length - paramCount];
                    System.arraycopy(args, paramCount, vals, 0, args.length - paramCount);
                } else {
                    vals = ScriptRuntime.emptyArgs;
                }

                for (int i = 0; i < paramCount; ++i) {
                    String name = function.getParamOrVarName(i);
                    Object val = i < args.length ? args[i] : Undefined.instance;
                    initProperty(name, val, PERMANENT);
                }
                initProperty(
                        function.getParamOrVarName(paramCount),
                        cx.newArray(scope, vals),
                        PERMANENT);
            } else {
                for (int i = 0; i < paramCount; ++i) {
                    String name = function.getParamOrVarName(i);
                    Object val = i < args.length ? args[i] : Undefined.instance;
                    initProperty(name, val, PERMANENT);
                }
            }
        }

        // initialize "arguments" property but only if it was not overridden by
        // the parameter with the same name
        if (requiresArgumentObject && !isArrow && !super.has("arguments", this)) {
            initProperty("arguments", new Arguments(this, cx), PERMANENT);
        }

        if (paramAndVarCount != 0) {
            for (int i = paramCount; i < paramAndVarCount; ++i) {
                String name = function.getParamOrVarName(i);
                if (!super.has(name, this)) {
                    if (function.getParamOrVarConst(i)) {
                        boolean es6 = cx.getLanguageVersion() >= Context.VERSION_ES6;
                        initProperty(
                                name,
                                es6 ? UniqueTag.UNINITIALIZED : Undefined.instance,
                                es6 ? CONST : LEGACY_CONST);
                    } else if (function.getDescriptor().hasNoFunctionStatementNamed(name)) {
                        // Properties for FUNCTION_STATEMENTs are created in
                        // Interpreter.CallFrame.initializeArgs().
                        initProperty(name, Undefined.instance, PERMANENT);
                    }
                }
            }
        }
    }

    private void initVariables(
            Context cx, boolean isArrow, boolean argsHasRest, boolean requiresArgumentObject) {
        ScopeLayout layout = function.getDescriptor().getActivationLayout();
        Object[] values = layout.initialValues.clone();
        Object[] args = originalArgs;
        int paramCount = function.getParamCount();
        System.arraycopy(args, 0, values, 0, Math.min(args.length, paramCount));
        if (argsHasRest) {
            Object[] rest = ScriptRuntime.emptyArgs;
            if (args.length > paramCount) {
                rest = new Object[args.length - paramCount];
                System.arraycopy(args, paramCount, rest, 0, rest.length);
            }
            values[paramCount] = cx.newArray(getParentScope(), rest);
        }
        if (requiresArgumentObject && !isArrow) {
            // only a parameter replaces the arguments object, other variables start with it
            int index = layout.indexOf("arguments");
            if (index >= (argsHasRest ? paramCount + 1 : paramCount)) {
                values[index] = new Arguments(this, cx);
            }
        }
        setMap(new ScopeSlotMap(layout, values));
    }

    public Scriptable getHomeObject() {
        return function.getHomeObject();
    }

    final JSFunction function;
    final Object[] originalArgs;

    NativeCall parentActivationCall;
}
