/* -*- Mode: java; tab-width: 8; indent-tabs-mode: nil; c-basic-offset: 4 -*-
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino.optimizer;

import static rhino.classfile.ClassFileWriter.ACC_FINAL;
import static rhino.classfile.ClassFileWriter.ACC_PRIVATE;
import static rhino.classfile.ClassFileWriter.ACC_PUBLIC;
import static rhino.classfile.ClassFileWriter.ACC_STATIC;
import static rhino.classfile.ClassFileWriter.ACC_VOLATILE;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import rhino.classfile.ByteCode;
import rhino.classfile.ClassFileWriter;
import rhino.CodeGenUtils;
import rhino.CompilationResult;
import rhino.CompilerEnvirons;
import rhino.Context;
import rhino.Evaluator;
import rhino.Function;
import rhino.GeneratedClassLoader;
import rhino.InstrumentEmitter;
import rhino.JSDescriptor;
import rhino.JSFunction;
import rhino.JSScript;
import rhino.RhinoException;
import rhino.Script;
import rhino.ScriptOrFn;
import rhino.ScriptRuntime;
import rhino.Token;
import rhino.VarScope;
import rhino.ast.FunctionNode;
import rhino.ast.Name;
import rhino.ast.ScriptNode;
import rhino.ast.TemplateCharacters;
import rhino.config.RhinoConfig;
import rhino.debug.DebuggableScript;

/**
 * This class generates code for a given IR tree.
 *
 * @author Norris Boyd
 * @author Roger Lawrence
 */
public class Codegen implements Evaluator {
    @Override
    public void captureStackInfo(RhinoException ex) {
        throw new UnsupportedOperationException();
    }

    @Override
    public String getSourcePositionFromStack(Context cx, int[] linep) {
        throw new UnsupportedOperationException();
    }

    @Override
    public String getPatchedStack(RhinoException ex, String nativeStackTrace) {
        throw new UnsupportedOperationException();
    }

    @Override
    public List<String> getScriptStack(RhinoException ex) {
        throw new UnsupportedOperationException();
    }

    /**
     * A single generated class file, and the builder environment used to build the {@link
     * OptJSCode} objects for whichever script/function bodies it contains.
     */
    private static final class CompileUnit {
        final String className;
        final byte[] bytecode;
        final OptJSCode.BuilderEnv env;

        CompileUnit(String className, byte[] bytecode, OptJSCode.BuilderEnv env) {
            this.className = className;
            this.bytecode = bytecode;
            this.env = env;
        }
    }

    private static class CodegenCompilationResult<T extends ScriptOrFn<T>>
            implements CompilationResult<T> {
        final JSDescriptor.Builder<T> builder;

        /** The main class is always {@code units.get(0)}; any others are auxiliary chunks. */
        final List<CompileUnit> units;

        CodegenCompilationResult(JSDescriptor.Builder<T> builder, List<CompileUnit> units) {
            this.builder = builder;
            this.units = units;
        }

        @Override
        public DebuggableScript getDebuggableScript() {
            // Can't debug compiled classes
            return null;
        }
    }

    @Override
    public CompilationResult<JSScript> compileScript(
            CompilerEnvirons compilerEnv, ScriptNode tree, String rawSource) {
        return doCompile(compilerEnv, tree, rawSource, false);
    }

    @Override
    public CompilationResult<JSFunction> compileFunction(
            CompilerEnvirons compilerEnv, ScriptNode tree, String rawSource) {
        return doCompile(compilerEnv, tree, rawSource, true);
    }

    private <T extends ScriptOrFn<T>> CodegenCompilationResult<T> doCompile(
            CompilerEnvirons compilerEnv,
            ScriptNode tree,
            String rawSource,
            boolean returnFunction) {
        var event = InstrumentEmitter.emitter.startEvent(InstrumentEmitter.Type.COMPILE_CLASSFILE);
        try {
            return doCompileInt(compilerEnv, tree, rawSource, returnFunction);
        } finally {
            InstrumentEmitter.emitter.endEvent(event, tree.getSourceName());
        }
    }

    private <T extends ScriptOrFn<T>> CodegenCompilationResult<T> doCompileInt(
            CompilerEnvirons compilerEnv,
            ScriptNode tree,
            String rawSource,
            boolean returnFunction) {
        int serial;
        synchronized (globalLock) {
            serial = ++globalSerialClassCounter;
        }

        String baseName = "c";
        if (tree.getSourceName().length() > 0) {
            baseName = tree.getSourceName().replaceAll("\\W", "_");
            if (!Character.isJavaIdentifierStart(baseName.charAt(0))) {
                baseName = "_" + baseName;
            }
        }

        String mainClassName = "rhino.gen." + baseName + "_" + serial;

        JSDescriptor.Builder<T> builder = new JSDescriptor.Builder<>();
        List<CompileUnit> units =
                compileToClassFileWithSplitting(
                        compilerEnv, builder, mainClassName, tree, rawSource, returnFunction);

        return new CodegenCompilationResult<>(builder, units);
    }

    @Override
    public Script createScriptObject(CompilationResult<JSScript> compiled) {
        JSDescriptor<JSScript> desc = defineClass((CodegenCompilationResult<JSScript>) compiled);
        return JSFunction.createScript(desc, null);
    }

    @Override
    public Function createFunctionObject(
            Context cx, VarScope scope, CompilationResult<JSFunction> compiled) {
        JSDescriptor<JSFunction> desc =
                defineClass((CodegenCompilationResult<JSFunction>) compiled);
        return JSFunction.createFunction(cx, scope, desc, null);
    }

    private <T extends ScriptOrFn<T>> JSDescriptor<T> defineClass(
            CodegenCompilationResult<T> compiled) {
        // The generated classes in this case refer only to Rhino classes
        // which must be accessible through this class loader
        ClassLoader rhinoLoader = getClass().getClassLoader();
        GeneratedClassLoader loader = Context.getCurrentContext().createClassLoader(rhinoLoader);
        Exception e;
        try {
            // The main class (units.get(0)) must be defined first: any auxiliary chunk classes
            // reference its fields (descriptors, cached constants, template literals), but not
            // the reverse.
            Class<?> mainClass = null;
            for (CompileUnit unit : compiled.units) {
                Class<?> cl = loader.defineClass(unit.className, unit.bytecode);
                loader.linkClass(cl);
                unit.env.compiledClass = cl;
                if (mainClass == null) {
                    mainClass = cl;
                }
            }
            var descs = new ArrayList<JSDescriptor<?>>();
            JSDescriptor<T> desc = compiled.builder.build(d -> descs.add(d));
            mainClass
                    .getField(DESCRIPTORS_FIELD_NAME)
                    .set(null, descs.toArray(new JSDescriptor[0]));
            if (compiled.units.get(0).env.hasRegExpLiterals) {
                mainClass
                        .getMethod(REGEXP_INIT_METHOD_NAME, Context.class)
                        .invoke(null, Context.getCurrentContext());
            }
            if (compiled.units.get(0).env.hasTemplateLiterals) {
                mainClass.getMethod(TEMPLATE_LITERAL_INIT_METHOD_NAME).invoke(null);
            }
            return desc;
        } catch (InvocationTargetException x) {
            var cause = x.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            e = x;
        } catch (SecurityException
                | IllegalArgumentException
                | IllegalAccessException
                | NoSuchFieldException
                | NoSuchMethodException x) {
            e = x;
        }
        throw new RuntimeException(e);
    }

    public byte[] compileToClassFile(
            CompilerEnvirons compilerEnv,
            JSDescriptor.Builder<?> builder,
            OptJSCode.BuilderEnv builderEnv,
            String mainClassName,
            ScriptNode scriptOrFn,
            String rawSource,
            boolean returnFunction) {
        scriptOrFn =
                prepareForCodegen(
                        compilerEnv, builder, mainClassName, scriptOrFn, rawSource, returnFunction);
        initScriptNodesData(scriptOrFn, builder, builderEnv);
        OptJSCode.BuilderEnv[] envs = {builderEnv};
        return generateCode(rawSource, envs, new String[] {mainClassName})[0];
    }

    /**
     * Compile a script or function, splitting the generated code across multiple class files (and
     * therefore multiple constant pools) if a single class would exceed a JVM class file limit.
     *
     * <p>Splitting only ever happens across separate script/function bodies: a single body that by
     * itself overflows a class file is not split further, and this method rethrows the {@link
     * ClassFileWriter.ClassSizeException} in that case so that the caller can fall back to the
     * interpreter as before.
     */
    <T extends ScriptOrFn<T>> List<CompileUnit> compileToClassFileWithSplitting(
            CompilerEnvirons compilerEnv,
            JSDescriptor.Builder<T> builder,
            String mainClassName,
            ScriptNode scriptOrFn,
            String rawSource,
            boolean returnFunction) {
        scriptOrFn =
                prepareForCodegen(
                        compilerEnv, builder, mainClassName, scriptOrFn, rawSource, returnFunction);

        OptJSCode.BuilderEnv mainEnv = new OptJSCode.BuilderEnv(mainClassName);
        initScriptNodesData(scriptOrFn, builder, mainEnv);

        int numChunks = 1;
        OptJSCode.BuilderEnv[] chunkEnvs = {mainEnv};
        String[] chunkClassNames = {mainClassName};

        while (true) {
            try {
                byte[][] bytecode = generateCode(rawSource, chunkEnvs, chunkClassNames);
                List<CompileUnit> units = new ArrayList<>(numChunks);
                for (int i = 0; i != numChunks; ++i) {
                    units.add(new CompileUnit(chunkClassNames[i], bytecode[i], chunkEnvs[i]));
                }
                return units;
            } catch (ClassFileWriter.ClassSizeException e) {
                int nextNumChunks = numChunks * 2;
                if (numChunks >= scriptOrFnNodes.length || nextNumChunks > MAX_SPLIT_CHUNKS) {
                    // Either we can't split any further (down to one body per chunk) or we've
                    // hit a sanity limit on how many chunks we'll try: give up and let the
                    // caller fall back to the interpreter, as before this feature existed.
                    throw new ClassFileWriter.ClassSizeException("Class splitting failed", e);
                }
                numChunks = Math.min(nextNumChunks, scriptOrFnNodes.length);
                chunkClassNames = new String[numChunks];
                chunkEnvs = new OptJSCode.BuilderEnv[numChunks];
                chunkClassNames[0] = mainClassName;
                chunkEnvs[0] = mainEnv;
                for (int i = 1; i != numChunks; ++i) {
                    chunkClassNames[i] = mainClassName + "$part" + i;
                    chunkEnvs[i] = new OptJSCode.BuilderEnv(chunkClassNames[i]);
                }
                rebindBuildersToChunks(numChunks, chunkEnvs);
            }
        }
    }

    /** Common setup shared by every codegen entry point: transform the tree and fill in builder. */
    private ScriptNode prepareForCodegen(
            CompilerEnvirons compilerEnv,
            JSDescriptor.Builder<?> builder,
            String mainClassName,
            ScriptNode scriptOrFn,
            String rawSource,
            boolean returnFunction) {
        this.compilerEnv = compilerEnv;

        transform(scriptOrFn);

        if (Token.printTrees) {
            System.out.println(scriptOrFn.toStringTree(scriptOrFn));
        }

        if (returnFunction) {
            CodeGenUtils.fillInForTopLevelFunction(
                    builder, scriptOrFn.getFunctionNode(0), rawSource, compilerEnv);
            scriptOrFn = scriptOrFn.getFunctionNode(0);
        } else {
            CodeGenUtils.fillInForScript(builder, scriptOrFn, rawSource, compilerEnv);
        }

        this.mainClassName = mainClassName;
        this.mainClassSignature = ClassFileWriter.classNameToSignature(mainClassName);
        return scriptOrFn;
    }

    /**
     * Reassign every script/function body's {@link OptJSCode.Builder} to the {@link
     * OptJSCode.BuilderEnv} for the chunk it has been placed in, splitting {@link #scriptOrFnNodes}
     * into {@code numChunks} contiguous groups (the first of which is always the main chunk, so
     * that the top-level script/function - always index 0 - keeps its original class name).
     */
    @SuppressWarnings("unchecked")
    private void rebindBuildersToChunks(int numChunks, OptJSCode.BuilderEnv[] chunkEnvs) {
        int count = scriptOrFnNodes.length;
        int groupSize = (count + numChunks - 1) / numChunks;
        for (int i = 0; i != count; ++i) {
            ScriptNode n = scriptOrFnNodes[i];
            int chunk = Math.min(i / groupSize, numChunks - 1);
            OptJSCode.BuilderEnv env = chunkEnvs[chunk];

            OptJSCode.Builder code = createCodeBuilder(n, i, env);

            JSDescriptor.Builder builder = builders[i];
            builder.setCode(code);
            CodeGenUtils.setConstructor(builder, n);
        }
    }

    /** The class name of whichever chunk {@code n}'s body method has been placed in. */
    String getClassNameForNode(ScriptNode n) {
        return ((OptJSCode.Builder<?>) builders[getIndex(n)].code).env.className;
    }

    private static final int MAX_SPLIT_CHUNKS = 1024;

    private void transform(ScriptNode tree) {
        initOptFunctions_r(tree);

        if (compilerEnv.isInterpretedMode()) {
            // Kit.codeBug("Codegen must not run in interpreted Mode");
            throw new Error();
        }
        Map<String, OptFunctionNode> possibleDirectCalls = null;
        /*
         * Collect all of the contained functions into a hashtable
         * so that the call optimizer can access the class name & parameter
         * count for any call it encounters
         */
        if (tree.getType() == Token.SCRIPT) {
            int functionCount = tree.getFunctionCount();
            for (int i = 0; i != functionCount; ++i) {
                OptFunctionNode ofn = OptFunctionNode.get(tree, i);
                if (ofn.fnode.getFunctionType() == FunctionNode.FUNCTION_STATEMENT) {
                    String name = ofn.fnode.getName();
                    if (name.length() != 0) {
                        if (possibleDirectCalls == null) {
                            possibleDirectCalls = new HashMap<>();
                        }
                        possibleDirectCalls.put(name, ofn);
                    }
                }
            }
        }

        if (possibleDirectCalls != null) {
            directCallTargets = new ArrayList<>();
        }

        OptTransformer ot = new OptTransformer(possibleDirectCalls, directCallTargets);
        ot.transform(tree, compilerEnv);

        new Optimizer().optimize(tree);
    }

    private static void initOptFunctions_r(ScriptNode scriptOrFn) {
        for (int i = 0, N = scriptOrFn.getFunctionCount(); i != N; ++i) {
            FunctionNode fn = scriptOrFn.getFunctionNode(i);
            new OptFunctionNode(fn);
            initOptFunctions_r(fn);
        }
    }

    private <U extends ScriptOrFn<U>> void initScriptNodesData(
            ScriptNode scriptOrFn,
            JSDescriptor.Builder<U> builder,
            OptJSCode.BuilderEnv builderEnv) {
        ArrayList<ScriptNode> x = new ArrayList<>();
        ArrayList<JSDescriptor.Builder<?>> b = new ArrayList<>();
        collectScriptNodes_r(scriptOrFn, builder, builderEnv, x, b);

        int count = x.size();
        scriptOrFnNodes = new ScriptNode[count];
        builders = new JSDescriptor.Builder[count];
        scriptOrFnNodes = x.toArray(scriptOrFnNodes);
        builders = b.toArray(builders);

        scriptOrFnIndexes = new HashMap<>();
        for (int i = 0; i != count; ++i) {
            scriptOrFnIndexes.put(scriptOrFnNodes[i], i);
        }
    }

    private <U extends ScriptOrFn<U>> void collectScriptNodes_r(
            ScriptNode n,
            JSDescriptor.Builder<U> builder,
            OptJSCode.BuilderEnv builderEnv,
            List<ScriptNode> x,
            List<JSDescriptor.Builder<?>> b) {

        builder.setCode(createCodeBuilder(n, x.size(), builderEnv));
        builderEnv.hasRegExpLiterals |= (n.getRegexpCount() > 0);
        builderEnv.hasTemplateLiterals |= (n.getTemplateLiteralCount() > 0);
        CodeGenUtils.setConstructor(builder, n);

        x.add(n);
        b.add(builder);
        int nestedCount = n.getFunctionCount();
        for (int i = 0; i != nestedCount; ++i) {
            var f = n.getFunctionNode(i);
            var fb = builder.createChildBuilder();
            CodeGenUtils.fillInForNestedFunction(fb, builder, f);
            collectScriptNodes_r(f, fb, builderEnv, x, b);
        }
    }

    private <U extends ScriptOrFn<U>> OptJSCode.Builder<U> createCodeBuilder(
            ScriptNode n, int index, OptJSCode.BuilderEnv env) {
        OptJSCode.Builder<U> code = new OptJSCode.Builder<>(env);
        code.index = index;
        code.methodName = getBodyMethodName(n, index);
        code.methodType = getNonDirectBodyMethodSIgnature(n);
        if (isGenerator(n)) {
            code.resumeName = code.methodName + "_gen";
        }
        return code;
    }

    /**
     * Generate one class file per entry in {@code chunkEnvs}/{@code chunkClassNames} (in the same
     * order), placing each script/function body in {@link #scriptOrFnNodes} into whichever chunk
     * its {@link OptJSCode.Builder} was bound to (see {@link #rebindBuildersToChunks}). Numeric
     * constants, template literals and the descriptors array are always centralized on chunk 0 (the
     * main class), since those are read via a hardcoded {@link #mainClassName} reference from
     * whichever chunk needs them.
     *
     * @throws ClassFileWriter.ClassSizeException if any single chunk overflows a JVM class file
     *     limit; the caller decides whether to retry with more, smaller chunks.
     */
    private byte[][] generateCode(
            String rawSource, OptJSCode.BuilderEnv[] chunkEnvs, String[] chunkClassNames) {
        String sourceFile = scriptOrFnNodes[0].getSourceName();
        siteCount = 0;

        int numChunks = chunkEnvs.length;
        ClassFileWriter[] cfws = new ClassFileWriter[numChunks];
        IdentityHashMap<OptJSCode.BuilderEnv, ClassFileWriter> cfwForEnv = new IdentityHashMap<>();
        for (int c = 0; c != numChunks; ++c) {
            cfws[c] = new ClassFileWriter(chunkClassNames[c], SUPER_CLASS_NAME, sourceFile);
            emitCodeConstructor(cfws[c]);
            cfwForEnv.put(chunkEnvs[c], cfws[c]);
        }
        ClassFileWriter mainCfw = cfws[0];

        mainCfw.addField(ID_FIELD_NAME, "I", ACC_PRIVATE);
        mainCfw.addField(
                DESCRIPTORS_FIELD_NAME,
                "[Lrhino/JSDescriptor;",
                (short) (ACC_PUBLIC | ACC_STATIC));

        int count = scriptOrFnNodes.length;
        for (int i = 0; i != count; ++i) {
            ScriptNode n = scriptOrFnNodes[i];
            n.clearAllLabelIds();
            OptJSCode.BuilderEnv env = ((OptJSCode.Builder<?>) builders[i].code).env;
            ClassFileWriter cfw = cfwForEnv.get(env);

            BodyCodegen bodygen = new BodyCodegen();
            bodygen.cfw = cfw;
            bodygen.codegen = this;
            bodygen.compilerEnv = compilerEnv;
            bodygen.scriptOrFn = n;
            bodygen.scriptOrFnIndex = i;
            if (n instanceof FunctionNode) {
                bodygen.scriptOrFnType = "Lrhino/JSFunction;";
                bodygen.scriptOrFnClass = "rhino.JSFunction";
            } else {
                bodygen.scriptOrFnType = "Lrhino/JSScript;";
                bodygen.scriptOrFnClass = "rhino.JSScript";
            }

            bodygen.generateBodyCode();

            if (n.getType() == Token.FUNCTION) {
                OptFunctionNode ofn = OptFunctionNode.get(n);
                if (ofn.isTargetOfDirectCall()) {
                    emitDirectConstructor(cfw, ofn);
                    int pcount = ofn.fnode.getParamCount();
                    if (pcount != 0) {
                        emitNonDirectCall(cfw, ofn);
                    }
                }
            }
        }

        for (int c = 0; c != numChunks; ++c) {
            emitCodeDispatch(cfws[c], chunkEnvs[c], false);
            emitCodeDispatch(cfws[c], chunkEnvs[c], true);
        }

        emitRegExpInit(mainCfw);
        emitTemplateLiteralInit(mainCfw);
        emitConstantDudeInitializers(mainCfw);

        byte[][] result = new byte[numChunks][];
        for (int c = 0; c != numChunks; ++c) {
            result[c] = cfws[c].toByteArray();
        }
        return result;
    }

    private void emitNonDirectCall(ClassFileWriter cfw, OptFunctionNode ofn) {
        // We'll make a method with the same name as the body method but with a non direct
        // signature.

        cfw.startMethod(
                getBodyMethodName(ofn.fnode),
                getNonDirectBodyMethodSIgnature(ofn.fnode),
                (short) (ACC_STATIC | ACC_PUBLIC));

        cfw.addALoad(0);
        cfw.addALoad(1);
        cfw.addALoad(2);
        cfw.addALoad(3);
        cfw.addALoad(4);
        cfw.addALoad(5);
        int pcount = ofn.fnode.getParamCount();
        if (pcount != 0) {
            // loop invariant:
            // stack top == arguments array from addALoad4()
            for (int p = 0; p != pcount; ++p) {
                cfw.add(ByteCode.ARRAYLENGTH);
                cfw.addPush(p);
                int undefArg = cfw.acquireLabel();
                int beyond = cfw.acquireLabel();
                cfw.add(ByteCode.IF_ICMPLE, undefArg);
                // get array[p]
                cfw.addALoad(5);
                cfw.addPush(p);
                cfw.add(ByteCode.AALOAD);
                cfw.add(ByteCode.GOTO, beyond);
                cfw.markLabel(undefArg);
                pushUndefined(cfw);
                cfw.markLabel(beyond);
                // Only one push
                cfw.adjustStackTop(-1);
                cfw.addPush(0.0);
                // restore invariant
                cfw.addALoad(5);
            }
        }

        cfw.addInvoke(
                ByteCode.INVOKESTATIC,
                cfw.getClassName(),
                getBodyMethodName(ofn.fnode),
                getBodyMethodSignature(ofn.fnode));
        cfw.add(ByteCode.ARETURN);

        cfw.stopMethod(6);
        // 5: function, cx, scope, js this, args[]
    }

    private void emitDirectConstructor(ClassFileWriter cfw, OptFunctionNode ofn) {
        /*
            we generate ..
                Scriptable directConstruct(<directCallArgs>) {
                    Scriptable newInstance = createObject(cx, scope);
                    Object val = <body-name>(cx, scope, newInstance, <directCallArgs>);
                    if (val instanceof Scriptable) {
                        return (Scriptable) val;
                    }
                    return newInstance;
                }
        */
        cfw.startMethod(
                getDirectCtorName(ofn.fnode),
                getBodyMethodSignature(ofn.fnode),
                (short) (ACC_STATIC | ACC_PUBLIC));

        int argCount = ofn.fnode.getParamCount();
        int firstLocal = (5 + argCount * 3) + 1;

        emitTrace(cfw, "TRACE emitDirectConstructor body: " + cleanName(ofn.fnode));

        cfw.addALoad(1); // this
        cfw.add(ByteCode.CHECKCAST, Codegen.JSFUNCTION_CLASS_NAME);
        cfw.addALoad(0); // cx
        cfw.addALoad(3); // scope
        cfw.addInvoke(
                ByteCode.INVOKEVIRTUAL,
                "rhino/BaseFunction",
                "createObject",
                "(Lrhino/Context;"
                        + "Lrhino/VarScope;"
                        + ")Lrhino/Scriptable;");
        cfw.addAStore(firstLocal);

        cfw.addALoad(0); // context
        cfw.addALoad(1); // this function
        cfw.addALoad(2); // new.target will be this function
        cfw.addALoad(3); // Scope
        cfw.addALoad(firstLocal); // thisObj - object created above.
        for (int i = 0; i < argCount; i++) {
            cfw.addALoad(5 + (i * 3));
            cfw.addDLoad(6 + (i * 3));
        }
        cfw.addALoad(5 + argCount * 3);
        cfw.addInvoke(
                ByteCode.INVOKESTATIC,
                cfw.getClassName(),
                getBodyMethodName(ofn.fnode),
                getBodyMethodSignature(ofn.fnode));
        cfw.addALoad(1);
        cfw.add(ByteCode.CHECKCAST, Codegen.JSFUNCTION_CLASS_NAME);
        cfw.addALoad(firstLocal);
        cfw.addInvoke(
                ByteCode.INVOKEVIRTUAL,
                Codegen.JSFUNCTION_CLASS_NAME,
                "finishInstance",
                "(Lrhino/Scriptable;)V");
        int exitLabel = cfw.acquireLabel();
        cfw.add(ByteCode.DUP); // make a copy of direct call result
        cfw.add(ByteCode.INSTANCEOF, "rhino/Scriptable");
        cfw.add(ByteCode.IFNE, exitLabel);
        // If the constructor did not return a Scriptable we pass back the `this` we passed in.
        cfw.add(ByteCode.POP);
        cfw.addALoad(firstLocal);
        cfw.markLabel(exitLabel);
        cfw.add(ByteCode.ARETURN);

        cfw.stopMethod((short) (firstLocal + 1));
    }

    static final boolean DEBUG_DIRECT_CALLS = RhinoConfig.get("rhino.debugDirectCalls", false);

    /**
     * Whether compiled code performs property, name and math operations through invokedynamic
     * call sites linked by {@link rhino.optimizer.indy.Bootstrapper}, or by calling the generic
     * {@link DynamicOp} implementations directly. The latter needs no java.lang.invoke support, as
     * on Android, and can be forced with the "rhino.indy" property set to false. The indy package
     * is only loaded in the former case.
     */
    static final boolean INVOKEDYNAMIC = detectInvokeDynamic();

    static final ClassFileWriter.MHandle BOOTSTRAP_HANDLE =
            new ClassFileWriter.MHandle(
                    ByteCode.MH_INVOKESTATIC,
                    "rhino.optimizer.indy.Bootstrapper",
                    "bootstrap",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;"
                            + "Ljava/lang/String;Ljava/lang/invoke/MethodType;)"
                            + "Ljava/lang/invoke/CallSite;");

    private static boolean detectInvokeDynamic() {
        if (!RhinoConfig.get("rhino.indy", true) || ScriptRuntime.getAndroidApi() > 0) {
            return false;
        }
        try {
            Class.forName("java.lang.invoke.MethodHandles");
            Class.forName("java.lang.invoke.MutableCallSite");
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Emits code that prints the given message when the surrounding generated code is reached. Only
     * used to check which of the direct call paths a script actually takes.
     */
    static void emitTrace(ClassFileWriter cfw, String message) {
        if (!DEBUG_DIRECT_CALLS) return;
        cfw.add(ByteCode.GETSTATIC, "java/lang/System", "err", "Ljava/io/PrintStream;");
        cfw.addPush(message);
        cfw.addInvoke(
                ByteCode.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V");
    }

    static boolean isGenerator(ScriptNode node) {
        return (node.getType() == Token.FUNCTION) && ((FunctionNode) node).isGenerator();
    }

    private static void emitCodeConstructor(ClassFileWriter cfw) {
        cfw.startMethod("<init>", "(I)V", ACC_PUBLIC);
        cfw.addALoad(0);
        cfw.addILoad(1);
        cfw.addInvoke(ByteCode.INVOKESPECIAL, SUPER_CLASS_NAME, "<init>", "(I)V");
        cfw.add(ByteCode.RETURN);
        cfw.stopMethod(2);
    }

    /**
     * Emits the {@code execute} (or {@code resume}) method of {@link OptJSCode}, calling the body
     * (or generator resume) method of whichever of this class's bodies the instance is for. Large
     * classes dispatch through several methods, as the JIT doesn't compile huge methods.
     */
    private void emitCodeDispatch(ClassFileWriter cfw, OptJSCode.BuilderEnv env, boolean resume) {
        int low = Integer.MAX_VALUE;
        int high = -1;
        for (int i = 0; i != builders.length; ++i) {
            if (isDispatched(builders[i], env, resume)) {
                low = Math.min(low, i);
                high = i;
            }
        }
        String name = resume ? "resume" : "execute";
        String signature = resume ? CODE_RESUME_SIGNATURE : CODE_EXECUTE_SIGNATURE;
        if (high < 0 || high - low < DISPATCH_CHUNK) {
            emitDispatchMethod(cfw, env, resume, name, ACC_PUBLIC | ACC_FINAL, low, high);
            return;
        }

        int chunks = (high - low) / DISPATCH_CHUNK + 1;
        for (int c = 0; c != chunks; ++c) {
            int chunkLow = low + c * DISPATCH_CHUNK;
            int chunkHigh = Math.min(high, chunkLow + DISPATCH_CHUNK - 1);
            emitDispatchMethod(
                    cfw, env, resume, name + "$" + c, ACC_PRIVATE | ACC_FINAL, chunkLow, chunkHigh);
        }
        cfw.startMethod(name, signature, (short) (ACC_PUBLIC | ACC_FINAL));
        cfw.addALoad(0);
        cfw.add(ByteCode.GETFIELD, "rhino/optimizer/OptJSCode", "index", "I");
        cfw.addPush(low);
        cfw.add(ByteCode.ISUB);
        cfw.addPush(DISPATCH_CHUNK);
        cfw.add(ByteCode.IDIV);
        int switchStart = cfw.addTableSwitch(0, chunks - 1);
        for (int c = 0; c != chunks; ++c) {
            cfw.markTableSwitchCase(switchStart, c, 0);
            for (int arg = 0; arg <= 6; ++arg) {
                if (resume && arg == 5) {
                    cfw.addILoad(arg);
                } else {
                    cfw.addALoad(arg);
                }
            }
            cfw.addInvoke(ByteCode.INVOKESPECIAL, cfw.getClassName(), name + "$" + c, signature);
            cfw.add(ByteCode.ARETURN);
        }
        cfw.markTableSwitchDefault(switchStart);
        cfw.addInvoke(
                ByteCode.INVOKESTATIC, "rhino/Kit", "codeBug", "()Ljava/lang/RuntimeException;");
        cfw.add(ByteCode.ATHROW);
        cfw.stopMethod(7);
    }

    private static boolean isDispatched(
            JSDescriptor.Builder<?> builder, OptJSCode.BuilderEnv env, boolean resume) {
        OptJSCode.Builder<?> code = (OptJSCode.Builder<?>) builder.code;
        return code.env == env && (!resume || code.resumeName != null);
    }

    /** Emits a method calling the bodies with indexes from low to high, if they are dispatched. */
    private void emitDispatchMethod(
            ClassFileWriter cfw,
            OptJSCode.BuilderEnv env,
            boolean resume,
            String name,
            int flags,
            int low,
            int high) {
        cfw.startMethod(
                name, resume ? CODE_RESUME_SIGNATURE : CODE_EXECUTE_SIGNATURE, (short) flags);
        if (high >= 0) {
            cfw.addALoad(0);
            cfw.add(ByteCode.GETFIELD, "rhino/optimizer/OptJSCode", "index", "I");
            int switchStart = cfw.addTableSwitch(low, high);
            for (int i = low; i <= high; ++i) {
                if (!isDispatched(builders[i], env, resume)) {
                    continue;
                }
                OptJSCode.Builder<?> code = (OptJSCode.Builder<?>) builders[i].code;
                cfw.markTableSwitchCase(switchStart, i - low, 0);
                cfw.addALoad(1);
                cfw.addALoad(2);
                if (resume || scriptOrFnNodes[i] instanceof FunctionNode) {
                    cfw.add(ByteCode.CHECKCAST, JSFUNCTION_CLASS_SIGNATURE);
                } else {
                    cfw.add(ByteCode.CHECKCAST, "rhino/JSScript");
                }
                cfw.addALoad(3);
                cfw.addALoad(4);
                if (resume) {
                    cfw.addILoad(5);
                } else {
                    cfw.addALoad(5);
                }
                cfw.addALoad(6);
                if (resume) {
                    cfw.addInvoke(
                            ByteCode.INVOKESTATIC,
                            cfw.getClassName(),
                            code.resumeName,
                            GENERATOR_METHOD_SIGNATURE);
                } else {
                    cfw.addInvoke(
                            ByteCode.INVOKESTATIC,
                            cfw.getClassName(),
                            code.methodName,
                            code.methodType);
                }
                cfw.add(ByteCode.ARETURN);
            }
            cfw.markTableSwitchDefault(switchStart);
            for (int i = low; i <= high; ++i) {
                if (!isDispatched(builders[i], env, resume)) {
                    cfw.setTableSwitchJump(switchStart, i - low, cfw.getCurrentCodeOffset());
                }
            }
        }
        cfw.addInvoke(
                ByteCode.INVOKESTATIC, "rhino/Kit", "codeBug", "()Ljava/lang/RuntimeException;");
        cfw.add(ByteCode.ATHROW);
        cfw.stopMethod(7);
    }

    private void emitRegExpInit(ClassFileWriter cfw) {
        // precompile all regexp literals

        int totalRegCount = 0;
        for (int i = 0; i != scriptOrFnNodes.length; ++i) {
            totalRegCount += scriptOrFnNodes[i].getRegexpCount();
        }
        if (totalRegCount == 0) {
            return;
        }

        cfw.startMethod(
                REGEXP_INIT_METHOD_NAME,
                REGEXP_INIT_METHOD_SIGNATURE,
                (short) (ACC_STATIC | ACC_PUBLIC));
        cfw.addField("_reInitDone", "Z", (short) (ACC_STATIC | ACC_PRIVATE | ACC_VOLATILE));
        cfw.add(ByteCode.GETSTATIC, mainClassName, "_reInitDone", "Z");
        int doInit = cfw.acquireLabel();
        cfw.add(ByteCode.IFEQ, doInit);
        cfw.add(ByteCode.RETURN);
        cfw.markLabel(doInit);

        // get regexp proxy and store it in local slot 1
        cfw.addALoad(0); // context
        cfw.addInvoke(
                ByteCode.INVOKESTATIC,
                "rhino/ScriptRuntime",
                "checkRegExpProxy",
                "(Lrhino/Context;" + ")Lrhino/RegExpProxy;");
        cfw.addAStore(1); // proxy

        // We could apply double-checked locking here but concurrency
        // shouldn't be a problem in practice
        for (int i = 0; i != scriptOrFnNodes.length; ++i) {
            ScriptNode n = scriptOrFnNodes[i];
            int regCount = n.getRegexpCount();
            for (int j = 0; j != regCount; ++j) {
                String reFieldName = getCompiledRegexpName(n, j);
                String reFieldType = "Ljava/lang/Object;";
                String reString = n.getRegexpString(j);
                String reFlags = n.getRegexpFlags(j);
                cfw.addField(reFieldName, reFieldType, (short) (ACC_STATIC | ACC_PUBLIC));
                cfw.addALoad(1); // proxy
                cfw.addALoad(0); // context
                cfw.addPush(reString);
                if (reFlags == null) {
                    cfw.add(ByteCode.ACONST_NULL);
                } else {
                    cfw.addPush(reFlags);
                }
                cfw.addInvoke(
                        ByteCode.INVOKEINTERFACE,
                        "rhino/RegExpProxy",
                        "compileRegExp",
                        "(Lrhino/Context;"
                                + "Ljava/lang/String;Ljava/lang/String;"
                                + ")Ljava/lang/Object;");
                cfw.add(ByteCode.PUTSTATIC, mainClassName, reFieldName, reFieldType);
            }
        }

        cfw.addPush(1);
        cfw.add(ByteCode.PUTSTATIC, mainClassName, "_reInitDone", "Z");
        cfw.add(ByteCode.RETURN);
        cfw.stopMethod(2);
    }

    /**
     * Overview:
     *
     * <pre>
     * for each fn in functions(script) do
     *   let field = []
     *   for each templateLiteral in templateLiterals(fn) do
     *     let values = concat([[cooked(s), raw(s)] | s <- strings(templateLiteral)])
     *     field.push(values)
     *   end
     *   class[getTemplateLiteralName(fn)] = field
     * end
     * </pre>
     */
    private void emitTemplateLiteralInit(ClassFileWriter cfw) {
        // emit all template literals

        int totalTemplateLiteralCount = 0;
        for (ScriptNode n : scriptOrFnNodes) {
            totalTemplateLiteralCount += n.getTemplateLiteralCount();
        }

        cfw.startMethod(
                TEMPLATE_LITERAL_INIT_METHOD_NAME,
                TEMPLATE_LITERAL_INIT_METHOD_SIGNATURE,
                (short) (ACC_STATIC | ACC_PUBLIC));
        cfw.addField("_qInitDone", "Z", (short) (ACC_STATIC | ACC_PRIVATE | ACC_VOLATILE));

        cfw.add(ByteCode.GETSTATIC, mainClassName, "_qInitDone", "Z");
        int doInit = cfw.acquireLabel();
        cfw.add(ByteCode.IFEQ, doInit);
        cfw.add(ByteCode.RETURN);
        cfw.markLabel(doInit);

        // We could apply double-checked locking here but concurrency
        // shouldn't be a problem in practice
        for (ScriptNode n : scriptOrFnNodes) {
            int qCount = n.getTemplateLiteralCount();
            if (qCount == 0) continue;
            String qFieldName = getTemplateLiteralName(n);
            String qFieldType = "[Ljava/lang/Object;";
            // Public: a body method that ends up in a different (split) chunk class needs to
            // read this field via a cross-class GETSTATIC.
            cfw.addField(qFieldName, qFieldType, (short) (ACC_STATIC | ACC_PUBLIC));
            cfw.addPush(qCount);
            cfw.add(ByteCode.ANEWARRAY, "java/lang/Object");
            for (int j = 0; j < qCount; ++j) {
                List<TemplateCharacters> strings = n.getTemplateLiteralStrings(j);
                cfw.add(ByteCode.DUP);
                cfw.addPush(j);
                cfw.addPush(strings.size() * 2);
                cfw.add(ByteCode.ANEWARRAY, "java/lang/String");
                int k = 0;
                for (TemplateCharacters s : strings) {
                    // cooked value
                    cfw.add(ByteCode.DUP);
                    cfw.addPush(k++);
                    if (s.getValue() != null) {
                        cfw.addPush(s.getValue());
                    } else {
                        cfw.add(ByteCode.ACONST_NULL);
                    }
                    cfw.add(ByteCode.AASTORE);
                    // raw value
                    cfw.add(ByteCode.DUP);
                    cfw.addPush(k++);
                    cfw.addPush(s.getRawValue());
                    cfw.add(ByteCode.AASTORE);
                }
                cfw.add(ByteCode.AASTORE);
            }
            cfw.add(ByteCode.PUTSTATIC, mainClassName, qFieldName, qFieldType);
        }

        cfw.addPush(true);
        cfw.add(ByteCode.PUTSTATIC, mainClassName, "_qInitDone", "Z");
        cfw.add(ByteCode.RETURN);
        cfw.stopMethod(0);
    }

    private void emitConstantDudeInitializers(ClassFileWriter cfw) {
        int N = itsConstantListSize;
        if (N == 0 && siteCount == 0) return;

        cfw.startMethod("<clinit>", "()V", (short) (ACC_STATIC | ACC_FINAL));

        if (siteCount > 0) {
            cfw.addField(
                    SITES_NAME, SITES_TYPE, (short) (ACC_STATIC | ACC_PUBLIC | ACC_FINAL));
            cfw.addPush(siteCount);
            cfw.add(ByteCode.ANEWARRAY, "rhino/CodeSite");
            cfw.add(ByteCode.PUTSTATIC, mainClassName, SITES_NAME, SITES_TYPE);
        }

        double[] array = itsConstantList;
        for (int i = 0; i != N; ++i) {
            double num = array[i];
            String constantName = "_k" + i;
            String constantType = getStaticConstantWrapperType(num);
            // Public: a body method that ends up in a different (split) chunk class needs to
            // read this field via a cross-class GETSTATIC.
            cfw.addField(constantName, constantType, (short) (ACC_STATIC | ACC_PUBLIC));
            int inum = (int) num;
            if (inum == num) {
                cfw.addPush(inum);
                cfw.addInvoke(
                        ByteCode.INVOKESTATIC,
                        "java/lang/Integer",
                        "valueOf",
                        "(I)Ljava/lang/Integer;");
            } else {
                cfw.addPush(num);
                addDoubleWrap(cfw);
            }
            cfw.add(ByteCode.PUTSTATIC, mainClassName, constantName, constantType);
        }

        cfw.add(ByteCode.RETURN);
        cfw.stopMethod(0);
    }

    /** Pushes the sites of this script and the index of a new one, see {@link CodeSite}. */
    void pushSite(ClassFileWriter cfw) {
        cfw.add(ByteCode.GETSTATIC, mainClassName, SITES_NAME, SITES_TYPE);
        cfw.addPush(siteCount++);
    }

    void pushNumberAsObject(ClassFileWriter cfw, double num) {
        if (num == 0.0) {
            if (1 / num > 0) {
                // +0.0
                cfw.add(
                        ByteCode.GETSTATIC,
                        "rhino/ScriptRuntime",
                        "zeroObj",
                        "Ljava/lang/Integer;");
            } else {
                cfw.addPush(num);
                addDoubleWrap(cfw);
            }

        } else if (num == 1.0) {
            cfw.add(
                    ByteCode.GETSTATIC,
                    "rhino/optimizer/OptRuntime",
                    "oneObj",
                    "Ljava/lang/Integer;");
            return;

        } else if (num == -1.0) {
            cfw.add(
                    ByteCode.GETSTATIC,
                    "rhino/optimizer/OptRuntime",
                    "minusOneObj",
                    "Ljava/lang/Integer;");

        } else if (Double.isNaN(num)) {
            cfw.add(
                    ByteCode.GETSTATIC,
                    "rhino/ScriptRuntime",
                    "NaNobj",
                    "Ljava/lang/Double;");

        } else if (itsConstantListSize >= 2000) {
            // There appears to be a limit in the JVM on either the number
            // of static fields in a class or the size of the class
            // initializer. Either way, we can't have any more than 2000
            // statically init'd constants.
            cfw.addPush(num);
            addDoubleWrap(cfw);

        } else {
            int N = itsConstantListSize;
            int index = 0;
            if (N == 0) {
                itsConstantList = new double[64];
            } else {
                double[] array = itsConstantList;
                while (index != N && array[index] != num) {
                    ++index;
                }
                if (N == array.length) {
                    array = new double[N * 2];
                    System.arraycopy(itsConstantList, 0, array, 0, N);
                    itsConstantList = array;
                }
            }
            if (index == N) {
                itsConstantList[N] = num;
                itsConstantListSize = N + 1;
            }
            String constantName = "_k" + index;
            String constantType = getStaticConstantWrapperType(num);
            cfw.add(ByteCode.GETSTATIC, mainClassName, constantName, constantType);
        }
    }

    private static void addDoubleWrap(ClassFileWriter cfw) {
        cfw.addInvoke(
                ByteCode.INVOKESTATIC,
                "rhino/optimizer/OptRuntime",
                "wrapDouble",
                "(D)Ljava/lang/Double;");
    }

    private static String getStaticConstantWrapperType(double num) {
        int inum = (int) num;
        if (inum == num) {
            return "Ljava/lang/Integer;";
        }
        return "Ljava/lang/Double;";
    }

    static void pushUndefined(ClassFileWriter cfw) {
        cfw.add(
                ByteCode.GETSTATIC,
                "rhino/Undefined",
                "instance",
                "Ljava/lang/Object;");
    }

    int getIndex(ScriptNode n) {
        return scriptOrFnIndexes.get(n);
    }

    String getDirectCtorName(ScriptNode n) {
        return "_n" + getIndex(n);
    }

    String getBodyMethodName(ScriptNode n) {
        return getBodyMethodName(n, getIndex(n));
    }

    String getBodyMethodName(ScriptNode n, int index) {
        return "_c_" + cleanName(n) + "_" + index;
    }

    /** Gets a Java-compatible "informative" name for the ScriptOrFnNode */
    String cleanName(final ScriptNode n) {
        String result = "";
        if (n instanceof FunctionNode) {
            Name name = ((FunctionNode) n).getFunctionName();
            if (name == null) {
                result = "anonymous";
            } else {
                result = name.getIdentifier();
            }
        } else {
            result = "script";
        }
        StringBuilder sb = null;
        for (int i = 0; i < result.length(); i++) {
            if (!isValidNameChar(result.charAt(i))) {
                if (sb == null) {
                    sb = new StringBuilder(result);
                }
                sb.setCharAt(i, '_');
            }
        }
        return sb == null ? result : sb.toString();
    }

    /**
     * Whether a character may be used in method names both in class files and in dex files before
     * version 040 (Android API 30), which don't allow spaces (as in "get x") among others.
     */
    private static boolean isValidNameChar(char c) {
        if (c < 0x80) {
            return (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '$'
                    || c == '-'
                    || c == '_';
        }
        return (c >= 0xa1 && c <= 0x1fff)
                || (c >= 0x2010 && c <= 0x2027)
                || (c >= 0x202f && c <= 0xffef);
    }

    String getNonDirectBodyMethodSIgnature(ScriptNode n) {
        StringBuilder sb = new StringBuilder();
        sb.append('(');
        sb.append("Lrhino/Context;");
        if (n instanceof FunctionNode) {
            sb.append("Lrhino/JSFunction;");
        } else {
            sb.append("Lrhino/JSScript;");
        }
        sb.append(
                "Ljava/lang/Object;" + "Lrhino/VarScope;" + "Ljava/lang/Object;");
        sb.append("[Ljava/lang/Object;)Ljava/lang/Object;");
        return sb.toString();
    }

    String getBodyMethodSignature(ScriptNode n) {
        StringBuilder sb = new StringBuilder();
        sb.append('(');
        sb.append("Lrhino/Context;");
        if (n instanceof FunctionNode) {
            sb.append("Lrhino/JSFunction;");
        } else {
            sb.append("Lrhino/JSScript;");
        }
        sb.append(
                "Ljava/lang/Object;" + "Lrhino/VarScope;" + "Ljava/lang/Object;");
        if (n.getType() == Token.FUNCTION) {
            OptFunctionNode ofn = OptFunctionNode.get(n);
            if (ofn.isTargetOfDirectCall()) {
                int pCount = ofn.fnode.getParamCount();
                for (int i = 0; i != pCount; i++) {
                    sb.append("Ljava/lang/Object;D");
                }
            }
        }
        sb.append("[Ljava/lang/Object;)Ljava/lang/Object;");
        return sb.toString();
    }

    String getCodeInitMethodName(OptFunctionNode ofn) {
        return "_i" + getIndex(ofn.fnode);
    }

    String getCompiledRegexpName(ScriptNode n, int regexpIndex) {
        return "_re" + getIndex(n) + "_" + regexpIndex;
    }

    String getTemplateLiteralName(ScriptNode n) {
        return "_q" + getIndex(n);
    }

    static RuntimeException badTree() {
        throw new RuntimeException("Bad tree in codegen");
    }

    public void setMainMethodClass(String className) {
        mainMethodClass = className;
    }

    static final String DEFAULT_MAIN_METHOD_CLASS = "rhino.optimizer.OptRuntime";

    private static final String SUPER_CLASS_NAME = "rhino.optimizer.OptJSCode";

    // Bodies per dispatch method, keeping each well below the JIT's 8000 byte limit
    private static final int DISPATCH_CHUNK = 200;

    private static final String CODE_EXECUTE_SIGNATURE =
            "(Lrhino/Context;"
                    + "Lrhino/ScriptOrFn;"
                    + "Ljava/lang/Object;"
                    + "Lrhino/VarScope;"
                    + "Ljava/lang/Object;"
                    + "[Ljava/lang/Object;)Ljava/lang/Object;";

    private static final String CODE_RESUME_SIGNATURE =
            "(Lrhino/Context;"
                    + "Lrhino/ScriptOrFn;"
                    + "Ljava/lang/Object;"
                    + "Lrhino/VarScope;"
                    + "I"
                    + "Ljava/lang/Object;)Ljava/lang/Object;";

    static final String ID_FIELD_NAME = "_id";

    private static final String SITES_NAME = "_sites", SITES_TYPE = "[Lrhino/CodeSite;";

    static final String DESCRIPTOR_CLASS_SIGNATURE = "Lrhino/JSDescriptor;";
    static final String DESCRIPTORS_FIELD_NAME = "_descriptors";
    static final String DESCRIPTORS_FIELD_SIGNATURE = "[" + DESCRIPTOR_CLASS_SIGNATURE;

    static final String REGEXP_INIT_METHOD_NAME = "_reInit";
    static final String REGEXP_INIT_METHOD_SIGNATURE = "(Lrhino/Context;)V";

    static final String TEMPLATE_LITERAL_INIT_METHOD_NAME = "_qInit";
    static final String TEMPLATE_LITERAL_INIT_METHOD_SIGNATURE = "()V";

    static final String CODE_INIT_SIGNATURE = "(Lrhino/Context;" + ")V";

    static final String CODE_CONSTRUCTOR_SIGNATURE = "(Lrhino/Context;I)V";

    static final String JSFUNCTION_CLASS_NAME = "rhino.JSFunction";
    static final String JSFUNCTION_CLASS_SIGNATURE = "rhino/JSFunction";
    static final String JSFUNCTION_CONSTRUCTOR_SIGNATURE =
            "("
                    + "Lrhino/Context;"
                    + "Lrhino/VarScope;"
                    + "Lrhino/JSDescriptor;"
                    + "Ljava/lang/Object;"
                    + "Ljava/lang/Object;"
                    + "Lrhino/Scriptable;"
                    + ")V";

    static final String GENERATOR_METHOD_SIGNATURE =
            "("
                    + "Lrhino/Context;"
                    + "Lrhino/JSFunction;"
                    + "Ljava/lang/Object;"
                    + "Lrhino/VarScope;"
                    + "I"
                    + "Ljava/lang/Object;)Ljava/lang/Object;";

    private static final Object globalLock = new Object();
    private static int globalSerialClassCounter;

    private CompilerEnvirons compilerEnv;

    private List<OptFunctionNode> directCallTargets;
    ScriptNode[] scriptOrFnNodes;
    JSDescriptor.Builder[] builders;
    private HashMap<ScriptNode, Integer> scriptOrFnIndexes;

    private String mainMethodClass = DEFAULT_MAIN_METHOD_CLASS;

    String mainClassName;
    String mainClassSignature;

    private double[] itsConstantList;
    private int itsConstantListSize;
    private int siteCount;
}
