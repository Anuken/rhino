/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import rhino.ast.FunctionNode;
import rhino.ast.Scope;
import rhino.ast.ScriptNode;
import rhino.ast.Symbol;

/**
 * Finds the variables that functions within a function may use, which have to be in scope objects.
 * All others can stay in the frame, and a function where that applies to all of them needs no
 * activation. The variables of a block are either all in a scope object or all in the frame.
 */
final class ScopeAnalysis {
    private final CompilerEnvirons env;

    ScopeAnalysis(CompilerEnvirons env) {
        this.env = env;
    }

    private static final class Names {
        /** Variables used but not declared, or null if code from eval may use any. */
        Set<String> free = new HashSet<>();

        /** The variables of each block. */
        final List<Set<String>> blocks = new ArrayList<>();

        final Set<String> caught = new HashSet<>();
        final ArrayDeque<Scope> scopes = new ArrayDeque<>();

        void use(String name) {
            if (free == null) return;
            for (Scope scope : scopes) {
                if (scope.getSymbol(name) != null) return;
            }
            free.add(name);
        }
    }

    /** Analyzes the functions in a transformed script. */
    void analyze(ScriptNode script) {
        for (int i = 0; i < script.getFunctionCount(); i++) {
            analyze(script.getFunctionNode(i));
        }
    }

    /** Returns the variables the function uses from outside, or null if it may use any. */
    private Set<String> analyze(FunctionNode function) {
        Names names = new Names();
        visit(names, function);
        Node paramInit = function.getGeneratorParamInitBlock();
        if (paramInit != null) {
            visit(names, paramInit);
        }

        // variables that have to be in scope objects
        Set<String> shared = new HashSet<>();
        boolean usesAny = false;
        for (int i = 0; i < function.getFunctionCount(); i++) {
            FunctionNode nested = function.getFunctionNode(i);
            Set<String> used = analyze(nested);
            if (used == null) {
                usesAny = true;
            } else {
                shared.addAll(used);
            }
            int type = nested.getFunctionType();
            if (type != FunctionNode.FUNCTION_EXPRESSION && type != FunctionNode.ARROW_FUNCTION) {
                // creating it sets a variable by name
                shared.add(nested.getName());
            }
        }

        Set<String> free = names.free;
        if (usesAny || free == null) {
            return null;
        }
        for (String name : shared) {
            if (function.getSymbol(name) == null) {
                free.add(name);
            }
        }

        if (function.canUseFrameVariables() && !function.requiresArgumentObject()) {
            findFrameVariables(function, names, shared);
        }
        return free;
    }

    private void findFrameVariables(FunctionNode function, Names names, Set<String> shared) {
        Set<String> declared = new HashSet<>();
        for (Symbol symbol : function.getSymbols()) {
            declared.add(symbol.getName());
        }
        shared.retainAll(declared);
        boolean activation = !shared.isEmpty();
        // classes in parameters of arrow functions were parsed as part of the function outside
        for (Set<String> block : names.blocks) {
            if (!declared.containsAll(block)) {
                shared.addAll(block);
            }
        }
        if (!env.isFrameVariablesUsed()) {
            // compiled code has all of them in one place
            if (shared.isEmpty() && names.caught.isEmpty()) {
                function.setScopeVariables(shared, false);
            }
            return;
        }
        if (activation && function.hasRestParameter()) {
            shared.add(function.getSymbols().get(function.getParamCount() - 1).getName());
        }
        // these are always in scope objects of their own
        shared.addAll(names.caught);
        boolean changed;
        do {
            changed = false;
            for (Set<String> block : names.blocks) {
                for (String name : block) {
                    if (shared.contains(name)) {
                        changed |= shared.addAll(block);
                        break;
                    }
                }
            }
        } while (changed);
        // others of the same name may be variables of the function itself
        for (String name : shared) {
            activation |= function.getSymbol(name) != null;
        }
        function.setScopeVariables(shared, activation);
    }

    private static void visit(Names names, Node node) {
        int type = node.getType();
        Scope scope = node instanceof Scope ? (Scope) node : null;
        if (scope != null) {
            names.scopes.push(scope);
            if (!(scope instanceof ScriptNode) && scope.getSymbolTable() != null) {
                names.blocks.add(new HashSet<>(scope.getSymbolTable().keySet()));
            }
        }
        switch (type) {
            case Token.NAME:
            case Token.BINDNAME:
            case Token.TYPEOFNAME:
                names.use(node.getString());
                break;
            case Token.CATCH_SCOPE:
                {
                    Node name = node.getFirstChild();
                    names.caught.add(name.getType() == Token.NAME ? name.getString() : "");
                    break;
                }
            case Token.LET:
            case Token.LETEXPR:
                names.blocks.add(declaredNames(node));
                break;
            case Token.ITERATION_SCOPE:
                {
                    Set<String> block = new HashSet<>();
                    for (Object name : (Object[]) node.getProp(Node.OBJECT_IDS_PROP)) {
                        block.add(name.toString());
                    }
                    names.blocks.add(block);
                    break;
                }
            case Token.CALL:
            case Token.NEW:
                if (node.getIntProp(Node.SPECIALCALL_PROP, Node.NON_SPECIALCALL)
                        != Node.NON_SPECIALCALL) {
                    names.free = null;
                }
                break;
            case Token.OBJECTLIT:
                {
                    Object[] ids = (Object[]) node.getProp(Node.OBJECT_IDS_PROP);
                    if (ids != null) {
                        for (Object id : ids) {
                            if (id instanceof Node && ((Node) id).getType() != Token.DOTDOTDOT) {
                                visit(names, (Node) id);
                            }
                        }
                    }
                    break;
                }
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            visit(names, child);
        }
        if (scope != null) {
            names.scopes.pop();
        }
    }

    /** Returns the variables that a let statement or expression with a body creates. */
    static Set<String> declaredNames(Node let) {
        Set<String> names = new HashSet<>();
        Node vars = let.getFirstChild();
        if (vars == null || vars.getType() != Token.LET && vars.getType() != Token.CONST) {
            return names;
        }
        for (Node var = vars.getFirstChild(); var != null; var = var.getNext()) {
            if (var.getType() == Token.LETEXPR) {
                List<?> destructured = (List<?>) var.getProp(Node.DESTRUCTURING_NAMES);
                if (destructured != null) {
                    for (Object name : destructured) {
                        names.add(name.toString());
                    }
                }
                Node temporaries = var.getFirstChild();
                for (Node n = temporaries.getFirstChild(); n != null; n = n.getNext()) {
                    names.add(n.getString());
                }
            } else {
                names.add(var.getString());
            }
        }
        return names;
    }
}
