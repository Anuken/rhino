/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.math.BigInteger;
import java.util.Map;

/**
 * A statement of a {@link TreeFunction}. Blocks and loops are flattened: every statement knows the
 * one that follows it and those it can jump to.
 */
abstract class TreeStatement {
    /** The statement run after this one unless it jumps, or null at the end. */
    TreeStatement next;

    int line = -1;

    /** What handles exceptions thrown by this statement, or null. */
    Handler handler;

    /** Runs this statement, returning the next one to run, or null to leave the function. */
    abstract TreeStatement exec(TreeFrame f);

    /** Replaces jumps to {@link Goto} statements with jumps to where they lead. */
    void link() {
        next = resolve(next);
    }

    static TreeStatement resolve(TreeStatement statement) {
        TreeStatement end = statement;
        // an empty infinite loop never ends
        for (int i = 0; end instanceof Goto && i < 1000; i++) {
            end = end.next;
        }
        return end;
    }

    /** A catch or finally block of a try statement. */
    static final class Handler {
        final Handler outer;
        final boolean isFinally;
        final int exceptionVar, scopeVar;
        TreeStatement target;

        Handler(Handler outer, boolean isFinally, int exceptionVar, int scopeVar) {
            this.outer = outer;
            this.isFinally = isFinally;
            this.exceptionVar = exceptionVar;
            this.scopeVar = scopeVar;
        }
    }

    /** Only stays in a function if it is an empty infinite loop. */
    static final class Goto extends TreeStatement {
        @Override
        TreeStatement exec(TreeFrame f) {
            return next;
        }
    }

    static final class Expression extends TreeStatement {
        final TreeNode expression;

        Expression(TreeNode expression) {
            this.expression = expression;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            expression.run(f);
            return next;
        }
    }

    static final class ExpressionResult extends TreeStatement {
        private final TreeNode expression;

        ExpressionResult(TreeNode expression) {
            this.expression = expression;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            f.result = expression.eval(f);
            f.resultNum = f.num;
            return next;
        }
    }

    static final class Return extends TreeStatement {
        private final TreeNode expression;

        Return(TreeNode expression) {
            this.expression = expression;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            Object value = expression.evalJava(f);
            f.result = value == TreeNode.NUMBER ? value : TreeNode.toValue(f, value);
            return null;
        }
    }

    static final class ReturnUndefined extends TreeStatement {
        @Override
        TreeStatement exec(TreeFrame f) {
            f.result = TreeNode.UNDEFINED;
            return null;
        }
    }

    static final class ReturnResult extends TreeStatement {
        @Override
        TreeStatement exec(TreeFrame f) {
            f.num = f.resultNum;
            return null;
        }
    }

    static final class Branch extends TreeStatement {
        private final TreeNode condition;
        TreeStatement ifTrue, ifFalse;

        Branch(TreeNode condition) {
            this.condition = condition;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            return condition.test(f) ? ifTrue : ifFalse;
        }

        @Override
        void link() {
            super.link();
            ifTrue = ifTrue == null ? next : resolve(ifTrue);
            ifFalse = ifFalse == null ? next : resolve(ifFalse);
        }
    }

    static final class Switch extends TreeStatement {
        private final TreeNode value;
        private final TreeNode[] cases;
        final TreeStatement[] targets;

        Switch(TreeNode value, TreeNode[] cases) {
            this.value = value;
            this.cases = cases;
            this.targets = new TreeStatement[cases.length];
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            Object l = value.eval(f);
            double lNum = f.num;
            for (int i = 0; i < cases.length; i++) {
                if (TreeOperators.strictEquals(l, lNum, cases[i].eval(f), f.num)) {
                    return targets[i];
                }
            }
            return next;
        }

        @Override
        void link() {
            super.link();
            for (int i = 0; i < targets.length; i++) {
                targets[i] = resolve(targets[i]);
            }
        }
    }

    /** A switch whose cases are all distinct integers. */
    static final class IntSwitch extends TreeStatement {
        private final TreeNode value;
        private final int first;
        // null for values without a case
        final TreeStatement[] targets;

        IntSwitch(TreeNode value, int first, int count) {
            this.value = value;
            this.first = first;
            this.targets = new TreeStatement[count];
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            Object v = value.eval(f);
            // some functions return other types, like Long
            if (TreeNode.isNumber(v) || v instanceof Number && !(v instanceof BigInteger)) {
                double d = TreeNode.number(v, f.num);
                int i = (int) d;
                if (i == d) {
                    i -= first;
                    if (i >= 0 && i < targets.length) {
                        return targets[i];
                    }
                }
            }
            return next;
        }

        @Override
        void link() {
            super.link();
            for (int i = 0; i < targets.length; i++) {
                targets[i] = targets[i] == null ? next : resolve(targets[i]);
            }
        }
    }

    /** A switch with many cases, all of them strings. */
    static final class StringSwitch extends TreeStatement {
        private final TreeNode value;
        final Map<String, TreeStatement> targets;

        StringSwitch(TreeNode value, Map<String, TreeStatement> targets) {
            this.value = value;
            this.targets = targets;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            Object v = value.eval(f);
            TreeStatement target =
                    v instanceof CharSequence ? targets.get(v.toString()) : null;
            return target == null ? next : target;
        }

        @Override
        void link() {
            super.link();
            for (Map.Entry<String, TreeStatement> entry : targets.entrySet()) {
                entry.setValue(resolve(entry.getValue()));
            }
        }
    }

    /** Runs a finally block, which returns to the statement after this one. */
    static final class CallFinally extends TreeStatement {
        private final int var;
        TreeStatement target;

        CallFinally(int var) {
            this.var = var;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            f.vars[var] = next;
            return target;
        }

        @Override
        void link() {
            super.link();
            target = resolve(target);
        }
    }

    /** Leaves a finally block: a throwable in the variable is thrown again. */
    static final class EndFinally extends TreeStatement {
        private final int var;

        EndFinally(int var) {
            this.var = var;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            Object target = f.vars[var];
            if (target instanceof Throwable) {
                throw TreeNode.rethrow((Throwable) target);
            }
            return (TreeStatement) target;
        }
    }

    static final class SaveScope extends TreeStatement {
        private final int var;

        SaveScope(int var) {
            this.var = var;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            f.vars[var] = f.scope;
            return next;
        }
    }

    static final class CatchScope extends TreeStatement {
        private final TreeNode exception;
        private final String name;
        private final int var;
        private final boolean afterFirst;
        private final ScopeLayout layout;

        CatchScope(TreeNode exception, String name, int var, boolean afterFirst) {
            this.exception = exception;
            this.name = name;
            this.var = var;
            this.afterFirst = afterFirst;
            layout =
                    name == null
                            ? new ScopeLayout(new String[0], new int[0], new Object[0])
                            : new ScopeLayout(
                                    new String[] {name},
                                    new int[] {ScriptableObject.PERMANENT},
                                    new Object[] {ScopeLayout.ABSENT});
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            Throwable caught = (Throwable) exception.eval(f);
            VarScope last = afterFirst ? (VarScope) f.vars[var] : null;
            VarScope scope =
                    ScriptRuntime.newCatchScope(caught, last, name, f.cx, f.scope, layout);
            f.vars[var] = scope;
            f.scope = scope;
            return next;
        }
    }

    static final class Throw extends TreeStatement {
        private final TreeNode value;

        Throw(TreeNode value) {
            this.value = value;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            throw new JavaScriptException(
                    value.value(f), f.frameDescriptor().getSourceName(), line);
        }
    }

    static final class Rethrow extends TreeStatement {
        private final int var;

        Rethrow(int var) {
            this.var = var;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            throw TreeNode.rethrow((Throwable) f.vars[var]);
        }
    }

    static final class EnterWith extends TreeStatement {
        private final TreeNode object;

        EnterWith(TreeNode object) {
            this.object = object;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            f.scope = ScriptRuntime.enterWith(object.value(f), f.cx, f.scope);
            return next;
        }
    }

    static final class EnterScope extends TreeStatement {
        private final ScopeVariables variables;

        EnterScope(ScopeVariables variables) {
            this.variables = variables;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            variables.enter(f);
            return next;
        }
    }

    /** The variables a block starts out with. */
    static final class ScopeVariables {
        private final String[] names;
        // null for constants, which are initialized by their declaration
        private final TreeNode[] values;
        private final ScopeLayout layout;

        ScopeVariables(String[] names, TreeNode[] values) {
            this.names = names;
            this.values = values;
            int[] attributes = new int[names.length];
            Object[] initialValues = new Object[names.length];
            for (int i = 0; i < names.length; i++) {
                if (values[i] == null) {
                    attributes[i] = ScriptableObject.CONST;
                    initialValues[i] = UniqueTag.UNINITIALIZED;
                } else {
                    initialValues[i] = ScopeLayout.ABSENT;
                }
            }
            layout = new ScopeLayout(names, attributes, initialValues);
        }

        /** Enters a new scope with these variables. */
        void enter(TreeFrame f) {
            Context cx = f.cx;
            LocalScope scope = new LocalScope(f.scope);
            boolean layoutSupported = ScopeSlotMap.isSupported(cx);
            if (layoutSupported) {
                scope.setMap(new ScopeSlotMap(layout));
            }
            f.scope = scope;
            for (int i = 0; i < names.length; i++) {
                if (values[i] != null) {
                    scope.defineProperty(names[i], values[i].value(f), ScriptableObject.EMPTY);
                } else if (!layoutSupported) {
                    ScriptRuntime.defineConst(cx, scope, names[i]);
                }
            }
        }
    }

    static final class LeaveScope extends TreeStatement {
        @Override
        TreeStatement exec(TreeFrame f) {
            f.scope = ScriptRuntime.leaveScope(f.scope);
            return next;
        }
    }

    /** Copies the scope of a loop body for its next iteration. */
    static final class ReplaceScope extends TreeStatement {
        @Override
        TreeStatement exec(TreeFrame f) {
            f.scope = ScriptRuntime.replaceScope(f.scope);
            return next;
        }
    }

    static final class ResetVar extends TreeStatement {
        private final int var;
        private final Object value;

        /** The variable that tells if a constant is initialized, or -1. */
        int initializedVar = -1;

        ResetVar(int var, Object value) {
            this.var = var;
            this.value = value;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            f.vars[var] = value;
            if (initializedVar >= 0) {
                f.vars[initializedVar] = TreeNode.UNDEFINED;
            }
            return next;
        }
    }

    static final class DeclareFunction extends TreeStatement {
        private final int index;
        private final boolean hoist;

        DeclareFunction(int index, boolean hoist) {
            this.index = index;
            this.hoist = hoist;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            Interpreter.initFunction(f.cx, f.scope, f.frameDescriptor(), index, hoist);
            return next;
        }
    }

    static final class InitEnumeration extends TreeStatement {
        private final TreeNode object;
        private final int var, type;

        InitEnumeration(TreeNode object, int var, int type) {
            this.object = object;
            this.var = var;
            this.type = type;
        }

        @Override
        TreeStatement exec(TreeFrame f) {
            f.vars[var] = ScriptRuntime.enumInit(object.value(f), f.cx, f.scope, type);
            return next;
        }
    }
}
