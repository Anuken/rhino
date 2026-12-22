/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import rhino.ast.FunctionNode;
import rhino.ast.Jump;
import rhino.ast.ScriptNode;
import rhino.sourcemap.Position;
import rhino.sourcemap.SourceMapper;

/**
 * Compiles the transformed syntax tree of a script or function to a {@link TreeFunction}. This has
 * to match {@link CodeGenerator}, which compiles it to bytecode.
 */
final class TreeCompiler {
    // deeper expressions could overflow the stack, unlike in bytecode
    private static final int MAX_DEPTH = 200;
    private static final int MIN_STRING_SWITCH = 6;
    private static final int MAX_INT_SWITCH = 512;

    private final CompilerEnvirons env;
    private final ScriptNode function;
    private final boolean isFunction;
    private final boolean activation;
    private final Object[] regExps, templates;
    private final int varCount;

    private final ArrayList<TreeStatement> statements = new ArrayList<>();
    private final IdentityHashMap<Node, TreeStatement> labels = new IdentityHashMap<>();
    // statements whose jumps to labels are set once all labels are known
    private final ArrayList<Runnable> fixups = new ArrayList<>();
    private final IdentityHashMap<Node, Integer> localBlocks = new IdentityHashMap<>();
    // for each constant initialized once, the index of the variable that tells if it is, counted
    // from the end of the variables and temporaries
    private final HashMap<Integer, Integer> initializedVars = new HashMap<>();
    // variables that hold what USE_STACK nodes refer to, innermost last
    private final ArrayList<Integer> usedValues = new ArrayList<>();

    private TreeStatement last;
    private TreeStatement.Handler handler;
    private boolean hasHandlers;
    private boolean inExpression;
    private int line = -1;
    private int top, frameSize;
    private int depth;
    private int homeVar = -1;

    private static final class UnsupportedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }

    private TreeCompiler(
            CompilerEnvirons env,
            ScriptNode function,
            boolean activation,
            Object[] regExps,
            Object[] templates) {
        this.env = env;
        this.function = function;
        this.activation = activation;
        this.regExps = regExps;
        this.templates = templates;
        isFunction = function instanceof FunctionNode;
        varCount = function.getParamAndVarCount();
        top = varCount;
        frameSize = varCount;
    }

    /** Returns the compiled tree, or null if the function can only run as bytecode. */
    static TreeFunction compile(
            CompilerEnvirons env,
            ScriptNode function,
            boolean activation,
            Object[] regExps,
            Object[] templates) {
        if (function instanceof FunctionNode && ((FunctionNode) function).isGenerator()) {
            return null;
        }
        try {
            return new TreeCompiler(env, function, activation, regExps, templates).compile();
        } catch (UnsupportedException e) {
            return null;
        }
    }

    private TreeFunction compile() {
        TreeStatement start = new TreeStatement.Goto();
        last = start;
        statement(isFunction ? function.getLastChild() : function);
        emit(isFunction ? new TreeStatement.ReturnUndefined() : new TreeStatement.ReturnResult());
        for (Runnable fixup : fixups) {
            fixup.run();
        }
        for (TreeStatement statement : statements) {
            statement.link();
        }
        return new TreeFunction(
                TreeStatement.resolve(start.next),
                varCount,
                frameSize + initializedVars.size(),
                hasHandlers);
    }

    private int allocate() {
        int var = top++;
        frameSize = Math.max(frameSize, top);
        return var;
    }

    private void release(int var) {
        if (var != --top) throw Kit.codeBug();
    }

    private void emit(TreeStatement statement) {
        statement.line = line;
        statement.handler = handler;
        last.next = statement;
        last = statement;
        statements.add(statement);
    }

    private void updateLine(Node node) {
        int lineno = node.getLineno();
        if (lineno < 0) return;
        SourceMapper mapper = env.getSourceMapper();
        if (mapper != null) {
            Position mapped = mapper.mapPosition(lineno, node.getColumn());
            if (mapped == null) return;
            lineno = mapped.getLine();
        }
        line = lineno;
    }

    private TreeStatement label(Node target) {
        TreeStatement label = labels.get(target);
        if (label == null) throw Kit.codeBug();
        return label;
    }

    private void statements(Node child) {
        for (; child != null; child = child.getNext()) {
            statement(child);
        }
    }

    private int localBlockVar(Node node) {
        return localBlocks.get((Node) node.getProp(Node.LOCAL_BLOCK_PROP));
    }

    private void statement(Node node) {
        int type = node.getType();
        Node child = node.getFirstChild();
        switch (type) {
            case Token.FUNCTION:
                declareFunction(node);
                break;

            case Token.LABEL:
            case Token.LOOP:
            case Token.BLOCK:
            case Token.SCOPE_BLOCK:
            case Token.EMPTY:
            case Token.WITH:
                updateLine(node);
                statements(child);
                break;

            case Token.SCRIPT:
                statements(child);
                break;

            case Token.RESETVAR:
                {
                    int var = function.getIndexForNameNode(child);
                    boolean uninitialized = node.getIntProp(Node.TDZ_CHECK_PROP, 0) != 0;
                    TreeStatement.ResetVar reset =
                            new TreeStatement.ResetVar(
                                    var,
                                    uninitialized ? UniqueTag.UNINITIALIZED : Undefined.instance);
                    emit(reset);
                    if (uninitialized && isConst(var)) {
                        int index = initializedVar(var);
                        fixups.add(() -> reset.initializedVar = frameSize + index);
                    }
                    break;
                }

            case Token.ENTERWITH:
                emit(new TreeStatement.EnterWith(expression(child)));
                break;

            case Token.ENTER_SCOPE:
                emit(new TreeStatement.EnterScope(scopeVariables(node)));
                break;

            case Token.LEAVE_SCOPE:
                emit(new TreeStatement.LeaveScope());
                break;

            case Token.SCOPE_REPLACE:
                emit(new TreeStatement.ReplaceScope());
                break;

            case Token.LOCAL_BLOCK:
                {
                    int var = allocate();
                    localBlocks.put(node, var);
                    updateLine(node);
                    statements(child);
                    release(var);
                    break;
                }

            case Token.DEBUGGER:
                break;

            case Token.SWITCH:
                updateLine(node);
                compileSwitch(child);
                break;

            case Token.TARGET:
                {
                    TreeStatement label = new TreeStatement.Goto();
                    labels.put(node, label);
                    emit(label);
                    break;
                }

            case Token.IFEQ:
            case Token.IFNE:
                {
                    // the line of a loop condition is not that of the statement before it
                    int outerLine = line;
                    updateLine(child);
                    TreeStatement.Branch branch = new TreeStatement.Branch(expression(child));
                    emit(branch);
                    line = outerLine;
                    Node target = ((Jump) node).target;
                    if (type == Token.IFEQ) {
                        fixups.add(() -> branch.ifTrue = label(target));
                    } else {
                        fixups.add(() -> branch.ifFalse = label(target));
                    }
                    break;
                }

            case Token.GOTO:
                {
                    TreeStatement jump = new TreeStatement.Goto();
                    emit(jump);
                    // what follows is only reached through labels
                    last = new TreeStatement.Goto();
                    Node target = ((Jump) node).target;
                    fixups.add(() -> jump.next = label(target));
                    break;
                }

            case Token.JSR:
                {
                    Node target = ((Jump) node).target;
                    // the finally block is the statement after its target
                    int var = localBlockVar(finallyOf(target));
                    TreeStatement.CallFinally call = new TreeStatement.CallFinally(var);
                    emit(call);
                    fixups.add(() -> call.target = label(target));
                    break;
                }

            case Token.FINALLY:
                statements(child);
                emit(new TreeStatement.EndFinally(localBlockVar(node)));
                last = new TreeStatement.Goto();
                break;

            case Token.EXPR_VOID:
                updateLine(node);
                emit(new TreeStatement.Expression(expression(child)));
                break;

            case Token.EXPR_RESULT:
                updateLine(node);
                emit(new TreeStatement.ExpressionResult(expression(child)));
                break;

            case Token.TRY:
                compileTry((Jump) node, child);
                break;

            case Token.CATCH_SCOPE:
                {
                    int var = localBlockVar(node);
                    boolean afterFirst = node.getExistingIntProp(Node.CATCH_SCOPE_PROP) != 0;
                    String name = child.getType() == Token.NAME ? child.getString() : "";
                    TreeNode exception = expression(child.getNext());
                    emit(new TreeStatement.CatchScope(exception, name, var, afterFirst));
                    break;
                }

            case Token.THROW:
                updateLine(node);
                emit(new TreeStatement.Throw(expression(child)));
                break;

            case Token.RETHROW:
                updateLine(node);
                emit(new TreeStatement.Rethrow(localBlockVar(node)));
                break;

            case Token.RETURN:
                updateLine(node);
                emit(
                        child == null
                                ? new TreeStatement.ReturnUndefined()
                                : new TreeStatement.Return(expression(child)));
                break;

            case Token.RETURN_RESULT:
                updateLine(node);
                emit(new TreeStatement.ReturnResult());
                break;

            case Token.ENUM_INIT_KEYS:
            case Token.ENUM_INIT_VALUES:
            case Token.ENUM_INIT_ARRAY:
            case Token.ENUM_INIT_VALUES_IN_ORDER:
                emit(
                        new TreeStatement.InitEnumeration(
                                expression(child), localBlockVar(node), enumerationType(type)));
                break;

            default:
                throw new UnsupportedException();
        }
    }

    private int enumerationType(int type) {
        switch (type) {
            case Token.ENUM_INIT_KEYS:
                return env.getLanguageVersion() <= Context.VERSION_1_8
                        ? ScriptRuntime.ENUMERATE_KEYS
                        : ScriptRuntime.ENUMERATE_KEYS_NO_ITERATOR;
            case Token.ENUM_INIT_VALUES:
                return ScriptRuntime.ENUMERATE_VALUES;
            case Token.ENUM_INIT_VALUES_IN_ORDER:
                return ScriptRuntime.ENUMERATE_VALUES_IN_ORDER;
            default:
                return ScriptRuntime.ENUMERATE_ARRAY;
        }
    }

    private void declareFunction(Node node) {
        int index = node.getExistingIntProp(Node.FUNCTION_PROP);
        FunctionNode declared = function.getFunctionNode(index);
        int type = declared.getFunctionType();
        if (type == FunctionNode.FUNCTION_EXPRESSION_STATEMENT
                || type == FunctionNode.FUNCTION_BLOCK_SCOPED) {
            emit(new TreeStatement.DeclareFunction(index, declared.isAnnexBHoisted()));
        } else if (type != FunctionNode.FUNCTION_STATEMENT) {
            throw Kit.codeBug();
        }
        // a script evaluates to a function that is its last statement
        if (env.getLanguageVersion() < Context.VERSION_ES6 && !isFunction) {
            emit(
                    new TreeStatement.ExpressionResult(
                            new TreeExpressions.Closure(index, -1)));
        }
    }

    private static Node finallyOf(Node target) {
        Node node = target.getNext();
        if (node == null || node.getType() != Token.FINALLY) throw new UnsupportedException();
        return node;
    }

    private void compileTry(Jump node, Node child) {
        // only the statements of the function itself look for handlers
        if (inExpression) throw new UnsupportedException();
        hasHandlers = true;
        int exceptionVar = localBlockVar(node);
        int scopeVar = allocate();
        emit(new TreeStatement.SaveScope(scopeVar));

        TreeStatement.Handler outer = handler;
        Node catchTarget = node.target, finallyTarget = node.getFinally();
        TreeStatement.Handler finallyHandler = null, catchHandler = null;
        if (finallyTarget != null) {
            finallyHandler = new TreeStatement.Handler(handler, true, exceptionVar, scopeVar);
            handler = finallyHandler;
        }
        if (catchTarget != null) {
            catchHandler = new TreeStatement.Handler(handler, false, exceptionVar, scopeVar);
            handler = catchHandler;
        }
        for (; child != null; child = child.getNext()) {
            if (child == catchTarget) {
                handler = catchHandler.outer;
            } else if (child == finallyTarget) {
                handler = finallyHandler.outer;
            }
            statement(child);
        }
        handler = outer;
        release(scopeVar);
        TreeStatement.Handler catchTo = catchHandler, finallyTo = finallyHandler;
        fixups.add(
                () -> {
                    if (catchTo != null) {
                        catchTo.target = TreeStatement.resolve(label(catchTarget));
                    }
                    if (finallyTo != null) {
                        finallyTo.target = TreeStatement.resolve(label(finallyTarget));
                    }
                });
    }

    private void compileSwitch(Node child) {
        TreeNode value = expression(child);
        List<Node> tests = new ArrayList<>();
        List<Node> targets = new ArrayList<>();
        Set<Object> constants = new HashSet<>();
        boolean ints = true, strings = true;
        double min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (Node node = child.getNext(); node != null; node = node.getNext()) {
            if (node.getType() != Token.CASE) throw Kit.codeBug();
            Node test = node.getFirstChild();
            tests.add(test);
            targets.add(((Jump) node).target);
            if (test.getType() == Token.STRING) {
                ints = false;
                strings &= constants.add(test.getString());
            } else if (test.getType() == Token.NUMBER) {
                strings = false;
                double number = test.getDouble();
                ints &= number == (int) number && constants.add((int) number);
                min = Math.min(min, number);
                max = Math.max(max, number);
            } else {
                ints = false;
                strings = false;
            }
        }
        int count = tests.size();
        if (ints && count > 1 && max - min < MAX_INT_SWITCH) {
            int first = (int) min;
            TreeStatement.IntSwitch statement =
                    new TreeStatement.IntSwitch(value, first, (int) max - first + 1);
            emit(statement);
            fixups.add(
                    () -> {
                        for (int i = 0; i < count; i++) {
                            statement.targets[(int) tests.get(i).getDouble() - first] =
                                    label(targets.get(i));
                        }
                    });
        } else if (strings && count >= MIN_STRING_SWITCH) {
            Map<String, TreeStatement> map = new HashMap<>();
            emit(new TreeStatement.StringSwitch(value, map));
            fixups.add(
                    () -> {
                        for (int i = 0; i < count; i++) {
                            map.put(tests.get(i).getString(), label(targets.get(i)));
                        }
                    });
        } else {
            TreeNode[] cases = new TreeNode[count];
            for (int i = 0; i < count; i++) {
                cases[i] = expression(tests.get(i));
            }
            TreeStatement.Switch statement = new TreeStatement.Switch(value, cases);
            emit(statement);
            fixups.add(
                    () -> {
                        for (int i = 0; i < count; i++) {
                            statement.targets[i] = label(targets.get(i));
                        }
                    });
        }
    }

    private static String[] scopeNames(Node node) {
        Object[] names = (Object[]) node.getProp(Node.OBJECT_IDS_PROP);
        String[] result = new String[names == null ? 0 : names.length];
        for (int i = 0; i < result.length; i++) {
            result[i] = (String) names[i];
        }
        return result;
    }

    private TreeStatement.ScopeVariables scopeVariables(Node node) {
        boolean[] consts = (boolean[]) node.getProp(Node.CONST_IDS_PROP);
        ArrayList<TreeNode> values = new ArrayList<>();
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            boolean isConst = consts != null && consts[values.size()];
            values.add(isConst ? null : expression(child));
        }
        return new TreeStatement.ScopeVariables(
                scopeNames(node), values.toArray(new TreeNode[0]));
    }

    private boolean isConst(int var) {
        return function.getParamAndVarConst()[var];
    }

    private int initializedVar(int constant) {
        Integer index = initializedVars.get(constant);
        if (index == null) {
            index = initializedVars.size();
            initializedVars.put(constant, index);
        }
        return index;
    }

    private TreeNode expression(Node node) {
        if (++depth > MAX_DEPTH) throw new UnsupportedException();
        TreeNode result = compileExpression(node);
        depth--;
        return result;
    }

    private TreeNode[] expressions(Node child) {
        ArrayList<TreeNode> nodes = new ArrayList<>();
        for (; child != null; child = child.getNext()) {
            nodes.add(expression(child));
        }
        return nodes.toArray(new TreeNode[0]);
    }

    private static boolean is(Node node, int property) {
        return node.getIntProp(property, 0) == 1;
    }

    private TreeNode compileExpression(Node node) {
        int type = node.getType();
        Node child = node.getFirstChild();
        switch (type) {
            case Token.FUNCTION:
                {
                    int index = node.getExistingIntProp(Node.FUNCTION_PROP);
                    boolean isMethod = function.getFunctionNode(index).isMethodDefinition();
                    if (isMethod && homeVar < 0) throw new UnsupportedException();
                    return new TreeExpressions.Closure(index, isMethod ? homeVar : -1);
                }

            case Token.LOCAL_LOAD:
                return new TreeExpressions.GetVar(localBlockVar(node));

            case Token.COMMA:
                {
                    TreeNode result = expression(child);
                    for (Node next = child.getNext(); next != null; next = next.getNext()) {
                        result = new TreeOperators.Comma(result, expression(next));
                    }
                    return result;
                }

            case Token.ITERATOR_GUARD:
                {
                    TreeNode guarded = expression(child);
                    return new TreeExpressions.IteratorGuard(
                            guarded, expression(child.getNext()));
                }

            case Token.USE_STACK:
                if (usedValues.isEmpty()) throw new UnsupportedException();
                return new TreeExpressions.GetVar(usedValues.get(usedValues.size() - 1));

            case Token.INTRINSIC:
                return compileIntrinsic(node, child);

            case Token.OBJECT_REST:
                {
                    TreeNode source = expression(child);
                    ArrayList<Object> names = new ArrayList<>();
                    ArrayList<TreeNode> computed = new ArrayList<>();
                    for (Object key : (Object[]) node.getProp(Node.OBJECT_IDS_PROP)) {
                        if (key instanceof Node) {
                            computed.add(expression((Node) key));
                        } else {
                            names.add(key.toString());
                        }
                    }
                    return new TreeExpressions.ObjectRest(
                            source, names.toArray(), computed.toArray(new TreeNode[0]));
                }

            case Token.REF_CALL:
            case Token.CALL:
                return compileCall(node, type, child);

            case Token.NEW:
                {
                    TreeNode constructor = expression(child);
                    return new TreeCalls.New(
                            constructor,
                            expressions(child.getNext()),
                            node.getIntProp(Node.SPECIALCALL_PROP, Node.NON_SPECIALCALL));
                }

            case Token.AND:
                {
                    TreeNode left = expression(child);
                    return new TreeOperators.And(left, expression(child.getNext()));
                }

            case Token.OR:
                {
                    TreeNode left = expression(child);
                    return new TreeOperators.Or(left, expression(child.getNext()));
                }

            case Token.NULLISH_COALESCING:
                {
                    TreeNode left = expression(child);
                    return new TreeOperators.Coalesce(left, expression(child.getNext()));
                }

            case Token.HOOK:
                {
                    Node ifThen = child.getNext();
                    TreeNode condition = expression(child);
                    TreeNode ifTrue = expression(ifThen);
                    return new TreeOperators.Conditional(
                            condition, ifTrue, expression(ifThen.getNext()));
                }

            case Token.GETPROP:
            case Token.GETPROPNOWARN:
                {
                    boolean warn = type == Token.GETPROP;
                    TreeNode object = expression(child);
                    String name = child.getNext().getString();
                    if (is(node, Node.OPTIONAL_CHAINING)) {
                        int var = allocate();
                        release(var);
                        return new TreeExpressions.Optional(
                                object,
                                var,
                                new TreeExpressions.GetProperty(
                                        new TreeExpressions.GetVar(var), name, warn));
                    } else if (is(node, Node.SUPER_PROPERTY_ACCESS)) {
                        return new TreeExpressions.GetSuperProperty(object, name, !warn);
                    }
                    return new TreeExpressions.GetProperty(object, name, warn);
                }

            case Token.DELPROP:
                {
                    TreeNode object = expression(child);
                    TreeNode id = expression(child.getNext());
                    if (is(node, Node.SUPER_PROPERTY_ACCESS)) {
                        return new TreeExpressions.DeleteSuper(object, id);
                    }
                    return new TreeExpressions.Delete(
                            object, id, child.getType() == Token.BINDNAME);
                }

            case Token.GETELEM:
                {
                    TreeNode object = expression(child);
                    if (is(node, Node.OPTIONAL_CHAINING)) {
                        int var = allocate();
                        TreeNode index = expression(child.getNext());
                        release(var);
                        return new TreeExpressions.Optional(
                                object,
                                var,
                                new TreeExpressions.GetElement(
                                        new TreeExpressions.GetVar(var), index));
                    }
                    TreeNode index = expression(child.getNext());
                    return is(node, Node.SUPER_PROPERTY_ACCESS)
                            ? new TreeExpressions.GetSuperElement(object, index)
                            : new TreeExpressions.GetElement(object, index);
                }

            case Token.BITAND:
            case Token.BITOR:
            case Token.BITXOR:
            case Token.LSH:
            case Token.RSH:
            case Token.URSH:
            case Token.ADD:
            case Token.SUB:
            case Token.MOD:
            case Token.DIV:
            case Token.MUL:
            case Token.EXP:
            case Token.EQ:
            case Token.NE:
            case Token.SHEQ:
            case Token.SHNE:
            case Token.IN:
            case Token.INSTANCEOF:
            case Token.LE:
            case Token.LT:
            case Token.GE:
            case Token.GT:
            case Token.STRING_CONCAT:
                {
                    TreeNode left = expression(child);
                    return binary(type, left, expression(child.getNext()));
                }

            case Token.POS:
                return new TreeOperators.ToNumber(expression(child));
            case Token.NEG:
                {
                    TreeNode operand = expression(child);
                    if (operand instanceof TreeExpressions.NumberConstant) {
                        return new TreeExpressions.NumberConstant(
                                -((TreeExpressions.NumberConstant) operand).value);
                    }
                    return new TreeOperators.Negate(operand);
                }
            case Token.NOT:
                return new TreeOperators.Not(expression(child));
            case Token.BITNOT:
                return new TreeOperators.BitNot(expression(child));
            case Token.TYPEOF:
                return new TreeOperators.TypeOf(expression(child));
            case Token.VOID:
                return new TreeOperators.Void(expression(child));

            case Token.GET_REF:
            case Token.DEL_REF:
                return new TreeExpressions.GetReference(
                        expression(child),
                        is(node, Node.OPTIONAL_CHAINING),
                        type == Token.DEL_REF);

            case Token.SETPROP:
            case Token.SETPROP_OP:
                {
                    TreeNode object = expression(child);
                    child = child.getNext();
                    String name = child.getString();
                    child = child.getNext();
                    boolean isSuper = is(node, Node.SUPER_PROPERTY_ACCESS);
                    if (type == Token.SETPROP_OP) {
                        int var = allocate();
                        TreeNode value = updatedValue(var, child);
                        release(var);
                        return isSuper
                                ? new TreeExpressions.SetSuperProperty(object, name, var, value)
                                : new TreeExpressions.UpdateProperty(object, name, var, value);
                    }
                    TreeNode value = expression(child);
                    return isSuper
                            ? new TreeExpressions.SetSuperProperty(object, name, -1, value)
                            : new TreeExpressions.SetProperty(object, name, value);
                }

            case Token.SETELEM:
            case Token.SETELEM_OP:
                {
                    TreeNode object = expression(child);
                    child = child.getNext();
                    TreeNode index = expression(child);
                    child = child.getNext();
                    int var = type == Token.SETELEM_OP ? allocate() : -1;
                    TreeNode value = var >= 0 ? updatedValue(var, child) : expression(child);
                    if (var >= 0) release(var);
                    return is(node, Node.SUPER_PROPERTY_ACCESS)
                            ? new TreeExpressions.SetSuperElement(object, index, var, value)
                            : new TreeExpressions.SetElement(object, index, var, value);
                }

            case Token.SET_REF:
            case Token.SET_REF_OP:
                {
                    TreeNode reference = expression(child);
                    child = child.getNext();
                    int var = type == Token.SET_REF_OP ? allocate() : -1;
                    TreeNode value = var >= 0 ? updatedValue(var, child) : expression(child);
                    if (var >= 0) release(var);
                    return new TreeExpressions.SetReference(reference, var, value);
                }

            case Token.STRICT_SETNAME:
            case Token.SETNAME:
                {
                    TreeNode target = expression(child);
                    return new TreeExpressions.SetName(
                            target,
                            expression(child.getNext()),
                            child.getString(),
                            type == Token.STRICT_SETNAME);
                }

            case Token.SETCONST:
                {
                    TreeNode target = expression(child);
                    return new TreeExpressions.SetConst(
                            target, expression(child.getNext()), child.getString());
                }

            case Token.TYPEOFNAME:
                {
                    int var = isFunction && !activation ? function.getIndexForNameNode(node) : -1;
                    return var == -1
                            ? new TreeExpressions.TypeOfName(node.getString())
                            : new TreeOperators.TypeOf(new TreeExpressions.GetVar(var));
                }

            case Token.BINDNAME:
                return new TreeExpressions.BindName(node.getString());
            case Token.NAME:
                if (node.getString().equals("Continuation")) {
                    // captures the calls of bytecode
                    Context.getContext().disableTrees();
                    throw new UnsupportedException();
                }
                return new TreeExpressions.Name(node.getString());
            case Token.STRING:
                return new TreeExpressions.Constant(node.getString());
            case Token.NUMBER:
                return new TreeExpressions.NumberConstant(node.getDouble());
            case Token.BIGINT:
                return new TreeExpressions.Constant(node.getBigInt());
            case Token.NULL:
                return new TreeExpressions.Constant(null);
            case Token.TRUE:
                return new TreeExpressions.Constant(Boolean.TRUE);
            case Token.FALSE:
                return new TreeExpressions.Constant(Boolean.FALSE);
            case Token.UNDEFINED:
                return new TreeExpressions.Constant(Undefined.instance);
            case Token.THIS:
                return new TreeExpressions.This();
            case Token.THISFN:
                return new TreeExpressions.ThisFunction();
            case Token.SUPER:
                return new TreeExpressions.Super();
            case Token.NEW_TARGET:
                return new TreeExpressions.NewTarget();

            case Token.INC:
            case Token.DEC:
                return compileIncrement(node, child);

            case Token.GETVAR:
                return new TreeExpressions.GetVar(function.getIndexForNameNode(node));

            case Token.SETVAR:
                {
                    int var = function.getIndexForNameNode(child);
                    TreeNode value = expression(child.getNext());
                    if (isConst(var)) {
                        return new TreeExpressions.SetReadOnlyVar(value, readOnlyName(var));
                    }
                    return new TreeExpressions.SetVar(var, value);
                }

            case Token.INITCONSTVAR:
                {
                    int var = function.getIndexForNameNode(child);
                    TreeNode value = expression(child.getNext());
                    return isConst(var)
                            ? new TreeExpressions.SetVar(var, value)
                            : new TreeExpressions.VarNotConst(value, varName(var));
                }

            case Token.SETCONSTVAR:
                {
                    int var = function.getIndexForNameNode(child);
                    TreeNode value = expression(child.getNext());
                    if (!isConst(var)) {
                        return new TreeExpressions.VarNotConst(value, varName(var));
                    }
                    TreeExpressions.SetConstVar set =
                            new TreeExpressions.SetConstVar(
                                    var,
                                    value,
                                    varName(var),
                                    env.getLanguageVersion() >= Context.VERSION_ES6);
                    int index = initializedVar(var);
                    fixups.add(() -> set.initializedVar = frameSize + index);
                    return set;
                }

            case Token.ENUM_NEXT:
                return new TreeExpressions.NextElement(localBlockVar(node));
            case Token.ENUM_ID:
                return new TreeExpressions.ElementId(localBlockVar(node));

            case Token.REGEXP:
                return new TreeExpressions.RegExp(
                        regExps[node.getExistingIntProp(Node.REGEXP_PROP)]);

            case Token.TEMPLATE_LITERAL:
                return new TreeExpressions.TemplateCallSite(
                        templates, node.getExistingIntProp(Node.TEMPLATE_LITERAL_PROP));

            case Token.ARRAYLIT:
                return compileArray(node, child);

            case Token.OBJECTLIT:
                return compileObject(node, child);

            case Token.ARRAYCOMP:
                return compileComprehension(child);

            case Token.REF_SPECIAL:
                {
                    TreeNode object = expression(child);
                    String name = (String) node.getProp(Node.NAME_PROP);
                    if (is(node, Node.OPTIONAL_CHAINING)) {
                        int var = allocate();
                        release(var);
                        return new TreeExpressions.Optional(
                                object,
                                var,
                                new TreeExpressions.SpecialReference(
                                        new TreeExpressions.GetVar(var), name));
                    }
                    return new TreeExpressions.SpecialReference(object, name);
                }

            case Token.WITHEXPR:
                {
                    TreeNode object = expression(child.getFirstChild());
                    return new TreeExpressions.With(
                            object, expression(child.getNext().getFirstChild()));
                }

            case Token.SCOPEEXPR:
                {
                    TreeStatement.ScopeVariables variables = scopeVariables(child);
                    return new TreeExpressions.Scoped(
                            variables, expression(child.getNext().getFirstChild()));
                }

            default:
                throw new UnsupportedException();
        }
    }

    private static TreeNode binary(int type, TreeNode left, TreeNode right) {
        if (right instanceof TreeExpressions.NumberConstant) {
            double number = ((TreeExpressions.NumberConstant) right).value;
            switch (type) {
                case Token.BITAND:
                    return new TreeOperators.BitAndNumber(left, number);
                case Token.BITOR:
                    return new TreeOperators.BitOrNumber(left, number);
                case Token.BITXOR:
                    return new TreeOperators.BitXorNumber(left, number);
                case Token.LSH:
                    return new TreeOperators.ShiftLeftNumber(left, number);
                case Token.RSH:
                    return new TreeOperators.ShiftRightNumber(left, number);
                case Token.ADD:
                    return new TreeOperators.AddNumber(left, number);
                case Token.SUB:
                    return new TreeOperators.SubtractNumber(left, number);
                case Token.MOD:
                    return new TreeOperators.RemainderNumber(left, number);
                case Token.DIV:
                    return new TreeOperators.DivideNumber(left, number);
                case Token.MUL:
                    return new TreeOperators.MultiplyNumber(left, number);
                case Token.LE:
                    return new TreeOperators.LessOrEqualNumber(left, number);
                case Token.LT:
                    return new TreeOperators.LessNumber(left, number);
                case Token.GE:
                    return new TreeOperators.GreaterOrEqualNumber(left, number);
                case Token.GT:
                    return new TreeOperators.GreaterNumber(left, number);
                case Token.EQ:
                    return new TreeOperators.EqualNumber(left, number);
                case Token.NE:
                    return new TreeOperators.NotEqualNumber(left, number);
                case Token.SHEQ:
                    return new TreeOperators.StrictEqualNumber(left, number);
                case Token.SHNE:
                    return new TreeOperators.StrictNotEqualNumber(left, number);
                default:
                    break;
            }
        } else if ((type == Token.EQ || type == Token.NE)
                && right instanceof TreeExpressions.Constant) {
            Object constant = ((TreeExpressions.Constant) right).value;
            if (constant == null || constant == Undefined.instance) {
                return new TreeOperators.IsNullish(left, type == Token.NE);
            }
        }
        switch (type) {
            case Token.BITAND:
                return new TreeOperators.BitAnd(left, right);
            case Token.BITOR:
                return new TreeOperators.BitOr(left, right);
            case Token.BITXOR:
                return new TreeOperators.BitXor(left, right);
            case Token.LSH:
                return new TreeOperators.ShiftLeft(left, right);
            case Token.RSH:
                return new TreeOperators.ShiftRight(left, right);
            case Token.ADD:
                return new TreeOperators.Add(left, right);
            case Token.SUB:
                return new TreeOperators.Subtract(left, right);
            case Token.MOD:
                return new TreeOperators.Remainder(left, right);
            case Token.DIV:
                return new TreeOperators.Divide(left, right);
            case Token.MUL:
                return new TreeOperators.Multiply(left, right);
            case Token.LE:
                return new TreeOperators.LessOrEqual(left, right);
            case Token.LT:
                return new TreeOperators.Less(left, right);
            case Token.GE:
                return new TreeOperators.GreaterOrEqual(left, right);
            case Token.GT:
                return new TreeOperators.Greater(left, right);
            case Token.EQ:
                return new TreeOperators.Equal(left, right);
            case Token.NE:
                return new TreeOperators.NotEqual(left, right);
            case Token.SHEQ:
                return new TreeOperators.StrictEqual(left, right);
            case Token.SHNE:
                return new TreeOperators.StrictNotEqual(left, right);
            case Token.URSH:
                return new TreeOperators.UnsignedShift(left, right);
            case Token.EXP:
                return new TreeOperators.Power(left, right);
            case Token.IN:
                return new TreeOperators.In(left, right);
            case Token.INSTANCEOF:
                return new TreeOperators.InstanceOf(left, right);
            case Token.STRING_CONCAT:
                return new TreeOperators.Concat(left, right);
            default:
                throw Kit.codeBug();
        }
    }

    private String varName(int var) {
        return function.getParamAndVarNames()[var];
    }

    /** Returns the name an error for assigning to a constant has, or null if it is ignored. */
    private String readOnlyName(int var) {
        return env.getLanguageVersion() >= Context.VERSION_ES6 ? varName(var) : null;
    }

    /** Compiles an expression in which USE_STACK nodes stand for the value of a variable. */
    private TreeNode updatedValue(int var, Node node) {
        usedValues.add(var);
        TreeNode value = expression(node);
        usedValues.remove(usedValues.size() - 1);
        return value;
    }

    private TreeNode compileIntrinsic(Node node, Node child) {
        int id = node.getExistingIntProp(Node.INTRINSIC_PROP);
        TreeNode[] args = expressions(child);
        if (args.length != Intrinsics.argCount(id)) throw Kit.codeBug();
        if (id == Intrinsics.CHECK_INIT && child.getNext().getType() == Token.STRING) {
            return new TreeExpressions.CheckInitialized(args[0], child.getNext().getString());
        }
        return new TreeExpressions.Intrinsic(id, args);
    }

    private TreeNode compileCall(Node node, int type, Node target) {
        boolean optional = is(node, Node.OPTIONAL_CHAINING);
        int callType = node.getIntProp(Node.SPECIALCALL_PROP, Node.NON_SPECIALCALL);
        int kind = -1;
        if (type != Token.REF_CALL && callType != Node.NON_SPECIALCALL) {
            kind = TreeCalls.SpecialCall.EVAL;
        } else if (is(node, Node.SUPER_PROPERTY_ACCESS)) {
            kind = TreeCalls.SpecialCall.SUPER;
        } else if (type == Token.REF_CALL) {
            kind = TreeCalls.SpecialCall.REFERENCE;
        }

        TreeNode object = null, index = null;
        String name = null;
        switch (target.getType()) {
            case Token.NAME:
                name = target.getString();
                break;
            case Token.GETPROP:
                object = expression(target.getFirstChild());
                name = target.getFirstChild().getNext().getString();
                break;
            case Token.GETELEM:
                object = expression(target.getFirstChild());
                index = expression(target.getFirstChild().getNext());
                break;
            default:
                object = expression(target);
                break;
        }
        TreeNode[] args = expressions(target.getNext());
        if (kind >= 0) {
            return new TreeCalls.SpecialCall(
                    new TreeCalls.CallTarget(object, index, name, optional),
                    args,
                    optional,
                    kind,
                    callType,
                    line);
        } else if (object == null) {
            return new TreeCalls.CallName(name, args, optional);
        } else if (name != null) {
            return new TreeCalls.CallProperty(object, name, args, optional);
        } else if (index != null) {
            return new TreeCalls.CallElement(object, index, args, optional);
        }
        return new TreeCalls.CallValue(object, args, optional);
    }

    private TreeNode compileIncrement(Node node, Node child) {
        int mask = node.getExistingIntProp(Node.INCRDECR_PROP);
        double delta = (mask & Node.DECR_FLAG) == 0 ? 1 : -1;
        boolean post = (mask & Node.POST_FLAG) != 0;
        Node object = child.getFirstChild();
        if (is(child, Node.SUPER_PROPERTY_ACCESS)) {
            boolean isElement = child.getType() == Token.GETELEM;
            TreeNode target = expression(object);
            return new TreeExpressions.IncrementSuper(
                    target,
                    isElement ? expression(object.getNext()) : null,
                    isElement ? null : object.getNext().getString(),
                    mask);
        }
        switch (child.getType()) {
            case Token.GETVAR:
                {
                    int var = function.getIndexForNameNode(child);
                    return isConst(var)
                            ? new TreeExpressions.IncrementReadOnlyVar(
                                    var, delta, post, readOnlyName(var))
                            : new TreeExpressions.IncrementVar(var, delta, post);
                }
            case Token.NAME:
                return new TreeExpressions.IncrementName(child.getString(), mask);
            case Token.GETPROP:
                return new TreeExpressions.IncrementProperty(
                        expression(object), object.getNext().getString(), mask);
            case Token.GETELEM:
                {
                    TreeNode target = expression(object);
                    return new TreeExpressions.IncrementElement(
                            target, expression(object.getNext()), mask);
                }
            case Token.GET_REF:
                return new TreeExpressions.IncrementReference(expression(object), mask);
            default:
                throw Kit.codeBug();
        }
    }

    private TreeNode compileArray(Node node, Node child) {
        ArrayList<TreeNode> values = new ArrayList<>();
        int spreadCount = node.getIntProp(Node.NUMBER_OF_SPREAD, 0);
        boolean[] spread = null;
        for (; child != null; child = child.getNext()) {
            if (child.getType() == Token.DOTDOTDOT) {
                if (spread == null) {
                    spread = new boolean[values.size() + countSiblings(child)];
                }
                spread[values.size()] = true;
                values.add(expression(child.getFirstChild()));
            } else {
                values.add(expression(child));
            }
        }

        int[] skipIndexes = (int[]) node.getProp(Node.SKIP_INDEXES_PROP);
        int[] positions = null;
        if (skipIndexes != null) {
            positions = new int[values.size()];
            int position = 0, skip = 0;
            for (int i = 0; i < positions.length; i++) {
                while (skip < skipIndexes.length && skipIndexes[skip] == position) {
                    position++;
                    skip++;
                }
                positions[i] = position++;
            }
        }
        return new TreeExpressions.ArrayLiteral(
                values.toArray(new TreeNode[0]), spread, spreadCount, skipIndexes, positions);
    }

    private static int countSiblings(Node node) {
        int count = 0;
        for (; node != null; node = node.getNext()) {
            count++;
        }
        return count;
    }

    private TreeNode compileObject(Node node, Node child) {
        Object[] ids = (Object[]) node.getProp(Node.OBJECT_IDS_PROP);
        if (ids == null) {
            ids = ScriptRuntime.emptyArgs;
        }
        int outerHome = homeVar;
        homeVar = allocate();
        int spreadCount = node.getIntProp(Node.NUMBER_OF_SPREAD, 0);
        TreeNode[] computed = null;
        TreeNode[] values = new TreeNode[ids.length];
        byte[] kinds = new byte[ids.length];
        for (int i = 0; i < ids.length; i++, child = child.getNext()) {
            if (ids[i] instanceof Node) {
                Node id = (Node) ids[i];
                TreeNode key = expression(id.getFirstChild());
                if (id.getType() == Token.DOTDOTDOT) {
                    kinds[i] = TreeExpressions.ObjectLiteral.SPREAD;
                    values[i] = key;
                    continue;
                }
                if (computed == null) {
                    computed = new TreeNode[ids.length];
                }
                computed[i] = key;
            }
            int type = child.getType();
            if (type == Token.GET) {
                kinds[i] = TreeExpressions.ObjectLiteral.GETTER;
            } else if (type == Token.SET) {
                kinds[i] = TreeExpressions.ObjectLiteral.SETTER;
            }
            boolean wrapped = type == Token.GET || type == Token.SET || type == Token.METHOD;
            values[i] = expression(wrapped ? child.getFirstChild() : child);
        }
        TreeNode result =
                new TreeExpressions.ObjectLiteral(
                        ids, computed, values, kinds, spreadCount, homeVar);
        release(homeVar);
        homeVar = outerHome;
        return result;
    }

    private TreeNode compileComprehension(Node child) {
        TreeStatement outerLast = last;
        TreeStatement start = new TreeStatement.Goto();
        statements.add(start);
        last = start;
        boolean outerInExpression = inExpression;
        inExpression = true;
        statement(child);
        inExpression = outerInExpression;
        last = outerLast;
        return new TreeExpressions.StatementExpression(start, expression(child.getNext()));
    }
}
