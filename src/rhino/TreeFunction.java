/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import rhino.ast.FunctionNode;

/**
 * Interpreted code of a script or function, run by walking a tree of nodes. It is used in place of
 * the bytecode of {@link InterpreterData} wherever possible, see {@link Context#treeDepthLimit}.
 */
final class TreeFunction {
    private static final int MAX_INSTANCE_SIZE = 32;

    final TreeStatement body;

    /** Number of variables and temporaries. */
    final int frameSize;

    final int varCount;
    private final boolean hasHandlers;

    // the rest is copied from the descriptor
    int paramCount;
    boolean strict;
    boolean isFunction, isArrow;
    boolean activation;

    /** Whether arguments have to be collected to an array instead of being put into the frame. */
    boolean collectsArguments;

    // number of properties that objects constructed by this function got
    private int instanceSize = 4;

    private boolean hasRestArg, needsArgumentsObject;
    private boolean declaresFunctions;

    TreeFunction(TreeStatement body, int varCount, int frameSize, boolean hasHandlers) {
        this.body = body;
        this.varCount = varCount;
        this.frameSize = frameSize;
        this.hasHandlers = hasHandlers;
    }

    void setDescriptor(JSDescriptor<?> descriptor) {
        paramCount = descriptor.getParamCount();
        strict = descriptor.isStrict();
        isFunction = descriptor.getFunctionType() != 0;
        isArrow = descriptor.getFunctionType() == FunctionNode.ARROW_FUNCTION;
        activation = descriptor.requiresActivationFrame();
        hasRestArg = descriptor.hasRestArg();
        needsArgumentsObject = descriptor.requiresArgumentObject();
        collectsArguments = activation || hasRestArg;
        for (int i = 0; i < descriptor.getFunctionCount(); i++) {
            if (descriptor.getFunction(i).getFunctionType() == FunctionNode.FUNCTION_STATEMENT) {
                declaresFunctions = true;
            }
        }
    }

    /** Prepares an object that this code will construct. Returns null if it isn't a plain one. */
    ObjectSlotMap prepareInstance(Scriptable object) {
        if (object.getClass() != NativeObject.class) {
            return null;
        }
        ObjectSlotMap map = new ObjectSlotMap(instanceSize);
        ((NativeObject) object).useObjectMap(map);
        return map;
    }

    /** Called with the result of {@link #prepareInstance} once the object is constructed. */
    void finishInstance(ObjectSlotMap map) {
        if (map != null && map.size() > instanceSize) {
            instanceSize = Math.min(map.size(), MAX_INSTANCE_SIZE);
        }
    }

    /** Runs this code for a caller other than a tree. */
    Object execute(
            Context cx,
            ScriptOrFn<?> function,
            VarScope scope,
            Object thisObj,
            Object[] args,
            Object newTarget) {
        if (!ScriptRuntime.hasTopCall(cx)) Kit.codeBug();

        InterpreterFrame previous = cx.lastInterpreterFrame;
        NativeCall previousActivation = cx.currentActivationCall;
        boolean previousStrict = cx.isStrictMode();
        TreeFrame caller = TreeFrame.current(cx);
        TreeFrame f = caller.takeCallee(frameSize);
        if (!collectsArguments) {
            copyArguments(args, f.vars, paramCount);
        }
        caller.putCallee(f);
        try {
            if (isFunction) {
                scope = function.getDeclarationScope();
            }
            Object value = invoke(f, function, scope, thisObj, args, newTarget);
            return value == TreeNode.NUMBER ? ScriptRuntime.wrapNumber(f.num) : value;
        } catch (Throwable e) {
            caller.unwind(previousActivation, previousStrict);
            cx.lastInterpreterFrame = previous;
            throw TreeNode.rethrow(e);
        }
    }

    /**
     * Returns a frame to put the arguments of a call from Java in, for {@link #callFromJava}. If
     * this returns null, the function has to be called in the general way.
     */
    static TreeFrame frameForJava(Context cx, TreeFrame caller, JSFunction function) {
        TreeFunction code = function.getDescriptor().getTree();
        if (code == null
                || code.collectsArguments
                || caller.depth >= cx.treeDepthLimit
                || cx.topCallScope == null && !cx.getFactory().hasPlainTopCalls) {
            return null;
        }
        TreeFrame f = caller.takeCallee(code.frameSize);
        f.code = code;
        return f;
    }

    /** Does what {@link JSFunction#call} does, with fewer calls. */
    static Object callFromJava(
            Context cx,
            TreeFrame caller,
            TreeFrame f,
            JSFunction function,
            VarScope scope,
            Object thisObj) {
        InterpreterFrame previous = cx.lastInterpreterFrame;
        NativeCall previousActivation = cx.currentActivationCall;
        boolean previousStrict = cx.isStrictMode();
        boolean isTopCall = cx.topCallScope == null;
        if (isTopCall) {
            cx.topCallScope = ScriptableObject.getTopLevelScope(scope);
            cx.useDynamicScope = cx.hasFeature(Context.FEATURE_DYNAMIC_SCOPE);
        }
        caller.putCallee(f);
        try {
            Object value =
                    f.code.invoke(
                            f,
                            function,
                            function.getDeclarationScope(),
                            function.getThisObj(thisObj),
                            null,
                            function.getLexicalNewTarget());
            if (value == TreeNode.NUMBER) {
                return ScriptRuntime.wrapNumber(f.num);
            }
            return isTopCall && value instanceof ConsString ? value.toString() : value;
        } catch (Throwable e) {
            caller.unwind(previousActivation, previousStrict);
            cx.lastInterpreterFrame = previous;
            throw TreeNode.rethrow(e);
        } finally {
            if (isTopCall) {
                cx.topCallScope = null;
            }
        }
    }

    /**
     * Runs this code in a frame whose parameters are set, or with an array of arguments if {@link
     * #collectsArguments} is set. A number is left in the frame.
     *
     * <p>Calls that throw do not restore anything, that is up to whoever catches the exception. This
     * method is on the Java stack exactly once for each frame, see {@link AInterpreter}.
     */
    Object invoke(
            TreeFrame f,
            ScriptOrFn<?> function,
            VarScope scope,
            Object thisObj,
            Object[] args,
            Object newTarget) {
        Context cx = f.cx;
        f.previous = cx.lastInterpreterFrame;
        f.code = this;
        f.function = function;
        f.scope = scope;
        f.thisObj = thisObj;
        f.newTarget = newTarget;
        TreeStatement statement = body;
        f.statement = statement;
        cx.lastInterpreterFrame = f;
        boolean previousStrict = cx.isStrictMode();
        if (isFunction) {
            cx.setIsStrictMode(strict);
        }

        if (collectsArguments) {
            prepare(f, args);
        } else if (!isFunction) {
            ScriptRuntime.initScript(
                    function, thisObj, cx, scope, function.getDescriptor().isEvalFunction());
        }
        if (declaresFunctions) {
            declareFunctions(f);
        }

        if (hasHandlers) {
            runGuarded(f);
        } else {
            do {
                f.statement = statement;
                statement = statement.exec(f);
            } while (statement != null);
        }

        Object result = f.result;
        if (activation) {
            ScriptRuntime.exitActivationFunction(cx);
        }
        cx.setIsStrictMode(previousStrict);
        cx.lastInterpreterFrame = f.previous;
        f.release();
        return result;
    }

    /** There are usually too few arguments for arraycopy to be faster. */
    static void copyArguments(Object[] args, Object[] vars, int paramCount) {
        for (int i = Math.min(args.length, paramCount) - 1; i >= 0; i--) {
            vars[i] = args[i];
        }
    }

    private void prepare(TreeFrame f, Object[] args) {
        if (activation) {
            // some parameters may not be read from the activation
            copyArguments(args, f.vars, paramCount);
            JSFunction function = (JSFunction) f.function;
            f.scope =
                    isArrow
                            ? ScriptRuntime.createArrowFunctionActivation(
                                    function, f.cx, f.scope, args, hasRestArg, needsArgumentsObject)
                            : ScriptRuntime.createFunctionActivation(
                                    function, f.cx, f.scope, args, hasRestArg, needsArgumentsObject);
            ScriptRuntime.enterActivationFunction(f.cx, f.scope);
            return;
        }
        int fixed = paramCount - 1;
        copyArguments(args, f.vars, fixed);
        Object[] rest = ScriptRuntime.emptyArgs;
        if (args.length > fixed) {
            rest = new Object[args.length - fixed];
            System.arraycopy(args, fixed, rest, 0, rest.length);
        }
        f.vars[fixed] = f.cx.newArray(f.scope, rest);
    }

    private static void declareFunctions(TreeFrame f) {
        JSDescriptor<?> descriptor = f.frameDescriptor();
        for (int i = 0; i < descriptor.getFunctionCount(); i++) {
            if (descriptor.getFunction(i).getFunctionType() == FunctionNode.FUNCTION_STATEMENT) {
                Interpreter.initFunction(f.cx, f.scope, descriptor, i);
            }
        }
    }

    private void runGuarded(TreeFrame f) {
        NativeCall activation = f.cx.currentActivationCall;
        boolean strict = f.cx.isStrictMode();
        TreeStatement statement = body;
        while (true) {
            try {
                do {
                    f.statement = statement;
                    statement = statement.exec(f);
                } while (statement != null);
                return;
            } catch (Throwable e) {
                TreeStatement.Handler handler = findHandler(f, e);
                if (handler == null) {
                    throw TreeNode.rethrow(e);
                }
                f.unwind(activation, strict);
                f.scope = (VarScope) f.vars[handler.scopeVar];
                f.vars[handler.exceptionVar] = e;
                statement = handler.target;
            }
        }
    }

    private static TreeStatement.Handler findHandler(TreeFrame f, Throwable e) {
        TreeStatement.Handler handler = f.statement.handler;
        if (handler == null) {
            return null;
        }
        boolean onlyFinally = false;
        if (e instanceof JavaScriptException
                || e instanceof EcmaError
                || e instanceof EvaluatorException) {
            // scripts can catch their own exceptions
        } else if (e instanceof ContinuationPending) {
            return null;
        } else if (e instanceof NativeGenerator.GeneratorClosedException) {
            onlyFinally = true;
        } else {
            boolean catchJava = f.cx.hasFeature(Context.FEATURE_ENHANCED_JAVA_ACCESS);
            if (e instanceof Error && !catchJava) {
                return null;
            }
            onlyFinally = !catchJava;
        }
        while (handler != null && onlyFinally && !handler.isFinally) {
            handler = handler.outer;
        }
        return handler;
    }
}
