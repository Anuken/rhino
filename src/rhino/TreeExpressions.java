/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.math.BigInteger;
import java.util.Arrays;
import rhino.ast.FunctionNode;

/** Nodes of literals, variables, names and properties. */
final class TreeExpressions {
    private TreeExpressions() {}

    static final class Constant extends TreeNode {
        final Object value;

        Constant(Object value) {
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            return value;
        }
    }

    static final class NumberConstant extends TreeNode {
        final double value;

        NumberConstant(double value) {
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            f.num = value;
            return NUMBER;
        }
    }

    static final class GetVar extends TreeNode {
        final int var;

        GetVar(int var) {
            this.var = var;
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = f.vars[var];
            if (value == NUMBER) {
                f.num = f.nums[var];
            } else if (value == JAVA) {
                return f.wrapVar(var);
            }
            return value;
        }

        @Override
        Object evalJava(TreeFrame f) {
            Object value = f.vars[var];
            if (value == NUMBER) {
                f.num = f.nums[var];
            } else if (value == JAVA) {
                f.loadJavaVar(var);
            }
            return value;
        }

        @Override
        boolean test(TreeFrame f) {
            Object value = evalJava(f);
            return value == TRUE || value != FALSE && isTrue(f, value);
        }
    }

    static final class SetVar extends TreeNode {
        private final int var;
        private final TreeNode value;

        SetVar(int var, TreeNode value) {
            this.var = var;
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            Object v = value.eval(f);
            if (v == NUMBER) {
                f.nums[var] = f.num;
            }
            f.vars[var] = v;
            return v;
        }

        @Override
        void run(TreeFrame f) {
            Object v = value.evalJava(f);
            if (v == NUMBER) {
                f.nums[var] = f.num;
                f.vars[var] = NUMBER;
            } else {
                storeJava(f, var, v);
            }
        }
    }

    /** Assigns to a constant: an error since ES6, ignored before. */
    static final class SetReadOnlyVar extends TreeNode {
        private final TreeNode value;
        private final String name;

        /** name is null if the assignment is ignored. */
        SetReadOnlyVar(TreeNode value, String name) {
            this.value = value;
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            Object v = value.eval(f);
            if (name != null) {
                throw ScriptRuntime.typeErrorById("msg.modify.readonly", name);
            }
            return v;
        }
    }

    /** Initializes a constant that can only be initialized once. */
    static final class SetConstVar extends TreeNode {
        private final int var;
        private final TreeNode value;
        private final String name;
        private final boolean strict;

        /** The variable that is undefined until the constant is initialized, or -1. */
        int initializedVar;

        SetConstVar(int var, TreeNode value, String name, boolean strict) {
            this.var = var;
            this.value = value;
            this.name = name;
            this.strict = strict;
        }

        @Override
        Object eval(TreeFrame f) {
            Object v = value.eval(f);
            if (initializedVar < 0) {
                if (v == NUMBER) {
                    f.nums[var] = f.num;
                }
                f.vars[var] = v;
            } else if (f.vars[initializedVar] == UNDEFINED) {
                f.setVar(var, v);
                f.vars[initializedVar] = TRUE;
            } else if (strict) {
                throw Context.reportRuntimeErrorById("msg.var.redecl", name);
            }
            return v;
        }

        @Override
        void run(TreeFrame f) {
            if (initializedVar < 0) {
                storeJava(f, var, value.evalJava(f));
            } else {
                eval(f);
            }
        }
    }

    static final class VarNotConst extends TreeNode {
        private final TreeNode value;
        private final String name;

        VarNotConst(TreeNode value, String name) {
            this.value = value;
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            value.eval(f);
            throw Context.reportRuntimeErrorById("msg.var.redecl", name);
        }
    }

    static final class IncrementVar extends TreeNode {
        private final int var;
        private final double delta;
        private final boolean post;

        IncrementVar(int var, double delta, boolean post) {
            this.var = var;
            this.delta = delta;
            this.post = post;
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = f.vars[var];
            if (value == NUMBER) {
                double d = f.nums[var];
                f.nums[var] = d + delta;
                f.num = post ? d : d + delta;
                return NUMBER;
            }
            return slow(f, value);
        }

        @Override
        void run(TreeFrame f) {
            if (f.vars[var] == NUMBER) {
                f.nums[var] += delta;
            } else {
                slow(f, f.vars[var]);
            }
        }

        private Object slow(TreeFrame f, Object value) {
            Number number = ScriptRuntime.toNumeric(value == JAVA ? f.wrapVar(var) : value);
            if (number instanceof BigInteger) {
                BigInteger result = ((BigInteger) number).add(BigInteger.valueOf((long) delta));
                f.vars[var] = result;
                return post ? number : result;
            }
            double d = number.doubleValue();
            f.vars[var] = NUMBER;
            f.nums[var] = d + delta;
            f.num = post ? d : d + delta;
            return NUMBER;
        }
    }

    /** Increments a constant, which is only allowed and does nothing before ES6. */
    static final class IncrementReadOnlyVar extends TreeNode {
        private final int var;
        private final double delta;
        private final boolean post;
        private final String name;

        /** name is null if the assignment is ignored. */
        IncrementReadOnlyVar(int var, double delta, boolean post, String name) {
            this.var = var;
            this.delta = delta;
            this.post = post;
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            if (name != null) {
                throw ScriptRuntime.typeErrorById("msg.modify.readonly", name);
            }
            Object value = f.getVar(var);
            if (post) {
                return value;
            }
            return TreeOperators.add(
                    f, ScriptRuntime.toNumeric(box(value, f.num)), 0, NUMBER, delta);
        }
    }

    static final class This extends TreeNode {
        @Override
        Object eval(TreeFrame f) {
            return f.thisObj;
        }

        // the same, to save a call
        @Override
        Object evalJava(TreeFrame f) {
            return f.thisObj;
        }
    }

    static final class ThisFunction extends TreeNode {
        @Override
        Object eval(TreeFrame f) {
            return f.function;
        }
    }

    static final class NewTarget extends TreeNode {
        @Override
        Object eval(TreeFrame f) {
            return f.newTarget;
        }
    }

    static final class Super extends TreeNode {
        @Override
        Object eval(TreeFrame f) {
            Scriptable home = f.function.getHomeObject();
            return home == null ? UNDEFINED : home.getPrototype();
        }
    }

    static final class Closure extends TreeNode {
        private final int index;

        /** The variable that holds the object literal a method is defined in, or -1. */
        private final int homeVar;

        // the same for every call, as each function has its own tree
        private JSDescriptor<JSFunction> descriptor;

        Closure(int index, int homeVar) {
            this.index = index;
            this.homeVar = homeVar;
        }

        @Override
        Object eval(TreeFrame f) {
            JSDescriptor<JSFunction> descriptor = this.descriptor;
            if (descriptor == null) {
                descriptor = this.descriptor = f.frameDescriptor().getFunction(index);
            }
            boolean isArrow = descriptor.getFunctionType() == FunctionNode.ARROW_FUNCTION;
            Scriptable home = null;
            if (homeVar >= 0) {
                home = (Scriptable) f.vars[homeVar];
            } else if (isArrow) {
                home = f.function.getHomeObject();
            }
            Object newTarget = isArrow ? f.newTarget : UNDEFINED;
            return new JSFunction(f.cx, f.scope, descriptor, f.thisObj, newTarget, home);
        }
    }

    static final class RegExp extends TreeNode {
        private final Object compiled;

        RegExp(Object compiled) {
            this.compiled = compiled;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.wrapRegExp(f.cx, f.scope, compiled);
        }
    }

    static final class TemplateCallSite extends TreeNode {
        private final Object[] literals;
        private final int index;

        TemplateCallSite(Object[] literals, int index) {
            this.literals = literals;
            this.index = index;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.getTemplateLiteralCallSite(f.cx, f.scope, literals, index);
        }
    }

    static final class Name extends TreeNode {
        final String name;
        private NameLookup lookup;

        Name(String name) {
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            NameLookup lookup = this.lookup;
            if (lookup != null) {
                Object value = lookup.read(f);
                if (value != NOT_FOUND) {
                    return value;
                }
            }
            return find(f);
        }

        // the same, to save a call
        @Override
        Object evalJava(TreeFrame f) {
            NameLookup lookup = this.lookup;
            if (lookup != null) {
                Object value = lookup.read(f);
                if (value != NOT_FOUND) {
                    return value;
                }
            }
            return find(f);
        }

        private Object find(TreeFrame f) {
            Object value = ScriptRuntime.name(f.cx, f.scope, name);
            lookup = NameLookup.find(f.cx, f.scope, name, lookup);
            return value;
        }
    }

    static final class BindName extends TreeNode {
        final String name;

        BindName(String name) {
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.bind(f.cx, f.scope, name);
        }
    }

    static final class TypeOfName extends TreeNode {
        private final String name;

        TypeOfName(String name) {
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.typeofName(f.cx, f.scope, name);
        }
    }

    static final class SetName extends TreeNode {
        private final TreeNode target, value;
        private final String name;
        private final boolean strict;
        private NameLookup lookup;

        SetName(TreeNode target, TreeNode value, String name, boolean strict) {
            this.target = target;
            this.value = value;
            this.name = name;
            this.strict = strict;
        }

        @Override
        Object eval(TreeFrame f) {
            NameLookup lookup = this.lookup;
            if (lookup != null) {
                // evaluating the value can't change the scope
                ScopeSlotMap map = lookup.map(f.scope);
                if (map != null) {
                    Object v = value.eval(f);
                    double num = f.num;
                    if (map.write(lookup.index(), v, num)) {
                        return v;
                    }
                    return set(f, (VarScope) target.eval(f), box(v, num));
                }
                Slot<?> slot = lookup.writableSlot(f.scope);
                if (slot != null) {
                    Object v = value.eval(f);
                    double num = f.num;
                    // the value may have changed the binding
                    if (lookup.writableSlot(f.scope) == slot) {
                        slot.store(v, num);
                        f.num = num;
                        return v;
                    }
                    return set(f, (VarScope) target.eval(f), box(v, num));
                }
            }
            VarScope bound = (VarScope) target.eval(f);
            this.lookup = NameLookup.find(f.cx, f.scope, name, lookup);
            return set(f, bound, value.value(f));
        }

        private Object set(TreeFrame f, VarScope bound, Object v) {
            return strict
                    ? ScriptRuntime.strictSetName(bound, v, f.cx, f.scope, name)
                    : ScriptRuntime.setName(bound, v, f.cx, f.scope, name);
        }
    }

    static final class SetConst extends TreeNode {
        private final TreeNode target, value;
        private final String name;
        private NameLookup lookup;

        SetConst(TreeNode target, TreeNode value, String name) {
            this.target = target;
            this.value = value;
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            NameLookup lookup = this.lookup;
            if (lookup != null) {
                ScopeSlotMap map = lookup.map(f.scope);
                if (map != null) {
                    Object v = value.eval(f);
                    double num = f.num;
                    if (map.initialize(lookup.index(), v, num)) {
                        return v;
                    }
                    return ScriptRuntime.setConst(
                            (VarScope) target.eval(f), box(v, num), f.cx, name);
                }
            }
            VarScope bound = (VarScope) target.eval(f);
            this.lookup = NameLookup.find(f.cx, f.scope, name, lookup);
            return ScriptRuntime.setConst(bound, value.value(f), f.cx, name);
        }
    }

    static final class IncrementName extends TreeNode {
        private final String name;
        private final int mask;
        private NameLookup lookup;

        IncrementName(String name, int mask) {
            this.name = name;
            this.mask = mask;
        }

        @Override
        Object eval(TreeFrame f) {
            NameLookup lookup = this.lookup;
            ScopeSlotMap map = lookup == null ? null : lookup.map(f.scope);
            Slot<?> slot = lookup == null || map != null ? null : lookup.writableSlot(f.scope);
            if (slot != null) {
                Object value = slot.read(f);
                if (isNumber(value)) {
                    double old = number(value, f.num);
                    double updated = (mask & Node.DECR_FLAG) == 0 ? old + 1 : old - 1;
                    slot.store(NUMBER, updated);
                    f.num = (mask & Node.POST_FLAG) == 0 ? updated : old;
                    return NUMBER;
                }
            } else if (map == null) {
                this.lookup = NameLookup.find(f.cx, f.scope, name, lookup);
            } else {
                Object value = map.read(f, lookup.index());
                if (isNumber(value)) {
                    double old = number(value, f.num);
                    double updated = (mask & Node.DECR_FLAG) == 0 ? old + 1 : old - 1;
                    if (map.write(lookup.index(), NUMBER, updated)) {
                        f.num = (mask & Node.POST_FLAG) == 0 ? updated : old;
                        return NUMBER;
                    }
                }
            }
            return ScriptRuntime.nameIncrDecr(f.scope, name, f.cx, mask);
        }
    }

    static final class GetProperty extends TreeNode {
        final TreeNode object;
        final String name;
        private final boolean warn, isLength;
        private final JavaSite site;
        private final PropertySite property;

        GetProperty(TreeNode object, String name, boolean warn) {
            this.object = object;
            this.name = name;
            this.warn = warn;
            isLength = name.equals("length");
            site = new JavaSite(name, false);
            property = new PropertySite(name);
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = evalJava(f);
            return toEval(f, value);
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
            if (member != null) {
                Object value = member.get(f);
                if (value != NOT_FOUND) {
                    return value;
                }
            }
            if (o instanceof ScriptableObject) {
                if (isLength && o.getClass() == NativeArray.class) {
                    f.num = ((NativeArray) o).getLength();
                    return NUMBER;
                }
                Object value = property.get(f, (ScriptableObject) o);
                if (value != NOT_FOUND) {
                    return value;
                }
            } else if (isLength && o != null) {
                if (o == JAVA && f.javaClass.componentType != null) {
                    f.num = JavaElements.length(f.java);
                    return INTEGER;
                } else if (o.getClass() == NativeJavaArray.class) {
                    f.num = ((NativeJavaArray) o).length;
                    return INTEGER;
                }
            }
            o = toValue(f, o);
            return warn
                    ? ScriptRuntime.getObjectProp(o, name, f.cx, f.scope)
                    : ScriptRuntime.getObjectPropNoWarn(o, name, f.cx, f.scope);
        }

        @Override
        boolean test(TreeFrame f) {
            Object value = evalJava(f);
            return value == TRUE || value != FALSE && isTrue(f, value);
        }
    }

    /** Evaluates an expression on an object, or to undefined if there is no object. */
    static final class Optional extends TreeNode {
        private final TreeNode object, access;
        private final int var;

        /** The object is stored in a variable for access to read. */
        Optional(TreeNode object, int var, TreeNode access) {
            this.object = object;
            this.var = var;
            this.access = access;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.eval(f);
            if (isNullish(o)) {
                return UNDEFINED;
            }
            f.setVar(var, o);
            return access.eval(f);
        }
    }

    static final class GetSuperProperty extends TreeNode {
        private final TreeNode object;
        private final String name;
        private final boolean noWarn;

        GetSuperProperty(TreeNode object, String name, boolean noWarn) {
            this.object = object;
            this.name = name;
            this.noWarn = noWarn;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.getSuperProp(
                    object.eval(f), name, f.cx, f.scope, f.thisObj, noWarn);
        }
    }

    static final class SetProperty extends TreeNode {
        private final TreeNode object, value;
        private final String name;
        private final JavaSite site;
        private final PropertySite property;

        SetProperty(TreeNode object, String name, TreeNode value) {
            this.object = object;
            this.name = name;
            this.value = value;
            site = new JavaSite(name, false);
            property = new PropertySite(name);
        }

        @Override
        Object eval(TreeFrame f) {
            Object v = evalJava(f);
            return toEval(f, v);
        }

        @Override
        void run(TreeFrame f) {
            evalJava(f);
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
            if (member == null) {
                o = toValue(f, o);
                return set(f, o, name, property, value.eval(f), f.num);
            }
            Object target = f.javaObject;
            wrapper = f.javaWrapper;
            PlainClass type = f.javaClass;
            Object v = value.evalJava(f);
            if (v == INTEGER) {
                v = NUMBER;
            }
            double num = f.num;
            f.javaObject = target;
            f.javaWrapper = wrapper;
            if (member.set(f, v, num)) {
                f.num = num;
                return v;
            }
            v = v == JAVA ? wrapJava(f) : box(v, num);
            if (o == JAVA) {
                o = type.wrap(f.topLevel(), target);
            }
            return ScriptRuntime.setObjectProp(o, name, v, f.cx, f.scope);
        }

        /** Sets a property of an object that isn't a Java object. */
        static Object set(
                TreeFrame f,
                Object o,
                String name,
                PropertySite property,
                Object v,
                double num) {
            if (o instanceof ScriptableObject
                    && (property.set((ScriptableObject) o, v, num)
                            || property.callSetter(f, (ScriptableObject) o, v, num)
                            || v == NUMBER
                                    && o instanceof NativeArray
                                    && name.equals("length")
                                    && ((NativeArray) o).setPlainLength(num))) {
                f.num = num;
                return v;
            }
            return ScriptRuntime.setObjectProp(o, name, box(v, num), f.cx, f.scope);
        }
    }

    /** Sets a property to a value computed from its current one, which is stored in a variable. */
    static final class UpdateProperty extends TreeNode {
        private final TreeNode object, value;
        private final String name;
        private final int var;
        private final JavaSite site;
        private final PropertySite property;

        UpdateProperty(TreeNode object, String name, int var, TreeNode value) {
            this.object = object;
            this.name = name;
            this.var = var;
            this.value = value;
            site = new JavaSite(name, false);
            property = new PropertySite(name);
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.evalJava(f);
            Object java = o == JAVA ? f.java : null;
            PlainClass type = f.javaClass;
            JavaMember member = o instanceof ScriptableObject ? null : site.find(f, o);
            if (member != null) {
                Object target = f.javaObject;
                NativeJavaObject wrapper = f.javaWrapper;
                Object old = member.get(f);
                if (old != NOT_FOUND) {
                    f.setVar(var, toEval(f, old));
                    Object v = value.eval(f);
                    double num = f.num;
                    f.javaObject = target;
                    f.javaWrapper = wrapper;
                    if (member.set(f, v, num)) {
                        f.num = num;
                        return v;
                    }
                    if (java != null) {
                        o = type.wrap(f.topLevel(), java);
                    }
                    return ScriptRuntime.setObjectProp(o, name, box(v, num), f.cx, f.scope);
                }
            }
            if (java != null) {
                o = type.wrap(f.topLevel(), java);
            } else if (o == NUMBER) {
                o = ScriptRuntime.wrapNumber(f.num);
            }
            Object old = NOT_FOUND;
            if (o instanceof ScriptableObject) {
                old = property.get(f, (ScriptableObject) o);
            }
            if (old == NOT_FOUND) {
                old = ScriptRuntime.getObjectProp(o, name, f.cx, f.scope);
            }
            f.setVar(var, old);
            return SetProperty.set(f, o, name, property, value.eval(f), f.num);
        }
    }

    static final class SetSuperProperty extends TreeNode {
        private final TreeNode object, value;
        private final String name;
        private final int var;

        /** var is where the current value is stored for value to read, or -1. */
        SetSuperProperty(TreeNode object, String name, int var, TreeNode value) {
            this.object = object;
            this.name = name;
            this.var = var;
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.eval(f);
            if (var >= 0) {
                f.setVar(
                        var,
                        ScriptRuntime.getSuperProp(o, name, f.cx, f.scope, f.thisObj, false));
            }
            return ScriptRuntime.setSuperProp(
                    o, name, value.value(f), f.cx, f.scope, f.thisObj);
        }
    }

    static final class IncrementProperty extends TreeNode {
        private final TreeNode object;
        private final String name;
        private final int mask;
        private final JavaSite site;
        private final PropertySite property;

        IncrementProperty(TreeNode object, String name, int mask) {
            this.object = object;
            this.name = name;
            this.mask = mask;
            site = new JavaSite(name, false);
            property = new PropertySite(name, false);
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.value(f);
            JavaMember member = site.find(f, o);
            if (member != null) {
                Object value = member.get(f);
                if (value != NOT_FOUND && isNumber(value)) {
                    double old = number(value, f.num);
                    double updated = (mask & Node.DECR_FLAG) == 0 ? old + 1 : old - 1;
                    if (member.set(f, NUMBER, updated)) {
                        f.num = (mask & Node.POST_FLAG) == 0 ? updated : old;
                        return NUMBER;
                    }
                }
            } else if (o instanceof ScriptableObject) {
                ScriptableObject object = (ScriptableObject) o;
                Object value = property.get(f, object);
                if (isNumber(value)) {
                    double old = number(value, f.num);
                    double updated = (mask & Node.DECR_FLAG) == 0 ? old + 1 : old - 1;
                    if (property.set(object, NUMBER, updated)) {
                        f.num = (mask & Node.POST_FLAG) == 0 ? updated : old;
                        return NUMBER;
                    }
                }
            }
            return ScriptRuntime.propIncrDecr(o, name, f.cx, f.scope, mask);
        }
    }

    static final class GetElement extends TreeNode {
        final TreeNode object, index;
        private final JavaElements elements = new JavaElements();

        GetElement(TreeNode object, TreeNode index) {
            this.object = object;
            this.index = index;
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = evalJava(f);
            return toEval(f, value);
        }

        @Override
        Object evalJava(TreeFrame f) {
            Object o = object.evalJava(f);
            if (o == JAVA && f.javaClass.componentType != null) {
                Object array = f.java;
                PlainClass type = f.javaClass;
                return getJava(f, elements, array, type, index.eval(f), f.num);
            }
            o = toValue(f, o);
            return get(f, elements, o, index.eval(f), f.num);
        }

        /** Returns an element of an array that isn't wrapped. */
        static Object getJava(
                TreeFrame f,
                JavaElements elements,
                Object array,
                PlainClass type,
                Object i,
                double iNum) {
            int index = (int) iNum;
            if (i == NUMBER && index == iNum) {
                Object value = elements.get(f, array, type.componentType, index);
                if (value != NOT_FOUND) {
                    return value;
                }
            }
            return get(f, elements, type.wrap(f.topLevel(), array), i, iNum);
        }

        /** Returns the index if this is an index of an array, or -1. */
        private static int arrayIndex(Object o, String name) {
            if (o.getClass() != NativeArray.class || name.isEmpty() || name.charAt(0) > '9') {
                return -1;
            }
            long index = ScriptRuntime.indexFromString(name);
            return index <= Integer.MAX_VALUE ? (int) index : -1;
        }

        static Object get(TreeFrame f, JavaElements elements, Object o, Object i, double iNum) {
            if (i != NUMBER) {
                if (i instanceof CharSequence && o instanceof ScriptableObject) {
                    // names that are indexes aren't found
                    i = i.toString();
                    int index = arrayIndex(o, (String) i);
                    Object value =
                            index >= 0
                                    ? ((NativeArray) o).getPlainElement(index)
                                    : ((ScriptableObject) o).getPlainProperty(f, (String) i);
                    if (value != NOT_FOUND) {
                        return value;
                    }
                }
                return ScriptRuntime.getObjectElem(o, i, f.cx, f.scope);
            }
            int index = (int) iNum;
            if (index == iNum && o != null) {
                Object value = NOT_FOUND;
                if (o.getClass() == NativeArray.class) {
                    value = ((NativeArray) o).getPlainElement(index);
                } else if (o.getClass() == NativeJavaArray.class) {
                    NativeJavaArray java = (NativeJavaArray) o;
                    value = elements.get(f, java.array, java.componentType, index);
                }
                if (value != NOT_FOUND) {
                    return value;
                }
            }
            return ScriptRuntime.getObjectIndex(o, iNum, f.cx, f.scope);
        }

        static Object set(
                TreeFrame f, Object o, Object i, double iNum, Object value, double num) {
            if (i != NUMBER) {
                if (i instanceof CharSequence && o instanceof ScriptableObject) {
                    i = i.toString();
                    int index = arrayIndex(o, (String) i);
                    if (index >= 0) {
                        value = box(value, num);
                    }
                    if (index >= 0
                            ? ((NativeArray) o).setPlainElement(index, value)
                            : ((ScriptableObject) o).setPlainProperty((String) i, value, num)) {
                        f.num = num;
                        return value;
                    }
                }
                return ScriptRuntime.setObjectElem(o, i, box(value, num), f.cx, f.scope);
            }
            int index = (int) iNum;
            boolean set = false;
            if (index == iNum && o != null) {
                if (o.getClass() == NativeArray.class) {
                    value = box(value, num);
                    set = ((NativeArray) o).setPlainElement(index, value);
                } else if (o.getClass() == NativeJavaArray.class) {
                    NativeJavaArray java = (NativeJavaArray) o;
                    set = JavaElements.set(f, java.array, java.componentType, index, value, num);
                }
            }
            if (!set) {
                value = box(value, num);
                ScriptRuntime.setObjectIndex(o, iNum, value, f.cx, f.scope);
            }
            f.num = num;
            return value;
        }
    }

    static final class GetSuperElement extends TreeNode {
        private final TreeNode object, index;

        GetSuperElement(TreeNode object, TreeNode index) {
            this.object = object;
            this.index = index;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.eval(f);
            return get(f, o, index.eval(f), f.num);
        }

        static Object get(TreeFrame f, Object o, Object i, double iNum) {
            return i == NUMBER
                    ? ScriptRuntime.getSuperIndex(o, iNum, f.cx, f.scope, f.thisObj)
                    : ScriptRuntime.getSuperElem(o, i, f.cx, f.scope, f.thisObj);
        }
    }

    static final class SetElement extends TreeNode {
        private final TreeNode object, index, value;
        private final int var;
        private final JavaElements elements = new JavaElements();

        /** var is where the current value is stored for value to read, or -1. */
        SetElement(TreeNode object, TreeNode index, int var, TreeNode value) {
            this.object = object;
            this.index = index;
            this.var = var;
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.evalJava(f);
            if (o == JAVA && f.javaClass.componentType != null) {
                return setJava(f, f.java, f.javaClass);
            }
            o = toValue(f, o);
            Object i = index.eval(f);
            double iNum = f.num;
            if (var >= 0) {
                Object old = GetElement.get(f, elements, o, i, iNum);
                f.setVar(var, toEval(f, old));
            }
            Object v = value.eval(f);
            return GetElement.set(f, o, i, iNum, v, f.num);
        }

        private Object setJava(TreeFrame f, Object array, PlainClass type) {
            Object i = index.eval(f);
            double iNum = f.num;
            if (var >= 0) {
                Object old = GetElement.getJava(f, elements, array, type, i, iNum);
                f.setVar(var, toEval(f, old));
            }
            Object v = value.eval(f);
            double num = f.num;
            int index = (int) iNum;
            if (i == NUMBER
                    && index == iNum
                    && JavaElements.set(f, array, type.componentType, index, v, num)) {
                f.num = num;
                return v;
            }
            return GetElement.set(f, type.wrap(f.topLevel(), array), i, iNum, v, num);
        }
    }

    static final class SetSuperElement extends TreeNode {
        private final TreeNode object, index, value;
        private final int var;

        /** var is where the current value is stored for value to read, or -1. */
        SetSuperElement(TreeNode object, TreeNode index, int var, TreeNode value) {
            this.object = object;
            this.index = index;
            this.var = var;
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.eval(f);
            Object i = index.eval(f);
            double iNum = f.num;
            if (var >= 0) {
                f.setVar(
                        var,
                        i == NUMBER
                                ? ScriptRuntime.getObjectIndex(o, iNum, f.cx, f.scope)
                                : ScriptRuntime.getObjectElem(o, i, f.cx, f.scope));
            }
            return set(f, o, i, iNum, value.value(f));
        }

        static Object set(TreeFrame f, Object o, Object i, double iNum, Object v) {
            return i == NUMBER
                    ? ScriptRuntime.setSuperIndex(o, iNum, v, f.cx, f.scope, f.thisObj)
                    : ScriptRuntime.setSuperElem(o, i, v, f.cx, f.scope, f.thisObj);
        }
    }

    static final class IncrementElement extends TreeNode {
        private final TreeNode object, index;
        private final int mask;
        private final JavaElements elements = new JavaElements();

        IncrementElement(TreeNode object, TreeNode index, int mask) {
            this.object = object;
            this.index = index;
            this.mask = mask;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.value(f);
            Object i = index.eval(f);
            double iNum = f.num;
            if (i == NUMBER
                    && o != null
                    && (o.getClass() == NativeArray.class || o.getClass() == NativeJavaArray.class)) {
                Object value = GetElement.get(f, elements, o, i, iNum);
                if (isNumber(value)) {
                    double old = number(value, f.num);
                    double updated = (mask & Node.DECR_FLAG) == 0 ? old + 1 : old - 1;
                    GetElement.set(f, o, i, iNum, NUMBER, updated);
                    f.num = (mask & Node.POST_FLAG) == 0 ? updated : old;
                    return NUMBER;
                }
            }
            return ScriptRuntime.elemIncrDecr(o, box(i, iNum), f.cx, f.scope, mask);
        }
    }

    /** Increments a property of super, whose key is a string if index is null. */
    static final class IncrementSuper extends TreeNode {
        private final TreeNode object, index;
        private final String name;
        private final int mask;

        IncrementSuper(TreeNode object, TreeNode index, String name, int mask) {
            this.object = object;
            this.index = index;
            this.name = name;
            this.mask = mask;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.eval(f);
            Object i = index == null ? null : index.eval(f);
            double iNum = f.num;
            Object value =
                    index == null
                            ? ScriptRuntime.getSuperProp(o, name, f.cx, f.scope, f.thisObj, false)
                            : GetSuperElement.get(f, o, i, iNum);
            Number old = ScriptRuntime.toNumeric(value);
            Number updated = ScriptRuntime.incrDecrNumber(old, mask);
            if (index == null) {
                ScriptRuntime.setSuperProp(o, name, updated, f.cx, f.scope, f.thisObj);
            } else {
                SetSuperElement.set(f, o, i, iNum, updated);
            }
            return (mask & Node.POST_FLAG) != 0 ? old : updated;
        }
    }

    static final class Delete extends TreeNode {
        private final TreeNode object, id;
        private final boolean isName;

        Delete(TreeNode object, TreeNode id, boolean isName) {
            this.object = object;
            this.id = id;
            this.isName = isName;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = object.value(f);
            return ScriptRuntime.delete(o, id.value(f), f.cx, f.scope, isName);
        }
    }

    static final class DeleteSuper extends TreeNode {
        private final TreeNode object, id;

        DeleteSuper(TreeNode object, TreeNode id) {
            this.object = object;
            this.id = id;
        }

        @Override
        Object eval(TreeFrame f) {
            object.eval(f);
            id.eval(f);
            ScriptRuntime.throwDeleteOnSuperPropertyNotAllowed();
            return FALSE;
        }
    }

    static final class SpecialReference extends TreeNode {
        private final TreeNode object;
        private final String name;

        SpecialReference(TreeNode object, String name) {
            this.object = object;
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.specialRef(object.value(f), name, f.cx, f.scope);
        }
    }

    static final class GetReference extends TreeNode {
        private final TreeNode reference;
        private final boolean optional, delete;

        GetReference(TreeNode reference, boolean optional, boolean delete) {
            this.reference = reference;
            this.optional = optional;
            this.delete = delete;
        }

        @Override
        Object eval(TreeFrame f) {
            Object ref = reference.eval(f);
            if (optional && isNullish(ref)) {
                return ref;
            }
            return delete
                    ? ScriptRuntime.refDel((Ref) ref, f.cx)
                    : ScriptRuntime.refGet((Ref) ref, f.cx);
        }
    }

    static final class SetReference extends TreeNode {
        private final TreeNode reference, value;
        private final int var;

        /** var is where the current value is stored for value to read, or -1. */
        SetReference(TreeNode reference, int var, TreeNode value) {
            this.reference = reference;
            this.var = var;
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            Ref ref = (Ref) reference.eval(f);
            if (var >= 0) {
                f.setVar(var, ScriptRuntime.refGet(ref, f.cx));
            }
            return ScriptRuntime.refSet(ref, value.value(f), f.cx, f.scope);
        }
    }

    static final class IncrementReference extends TreeNode {
        private final TreeNode reference;
        private final int mask;

        IncrementReference(TreeNode reference, int mask) {
            this.reference = reference;
            this.mask = mask;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.refIncrDecr((Ref) reference.eval(f), f.cx, f.scope, mask);
        }
    }

    static final class NextElement extends TreeNode {
        private final int var;

        NextElement(int var) {
            this.var = var;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.enumNext(f.vars[var], f.cx);
        }
    }

    static final class ElementId extends TreeNode {
        private final int var;

        ElementId(int var) {
            this.var = var;
        }

        @Override
        Object eval(TreeFrame f) {
            return ScriptRuntime.enumId(f.vars[var], f.cx);
        }
    }

    static final class Intrinsic extends TreeNode {
        private final int id;
        private final TreeNode[] args;

        Intrinsic(int id, TreeNode[] args) {
            this.id = id;
            this.args = args;
        }

        @Override
        Object eval(TreeFrame f) {
            Object a0 = null, a1 = null, a2 = null, a3 = null;
            switch (args.length) {
                case 4:
                    a0 = args[0].value(f);
                    a1 = args[1].value(f);
                    a2 = args[2].value(f);
                    a3 = args[3].value(f);
                    break;
                case 3:
                    a0 = args[0].value(f);
                    a1 = args[1].value(f);
                    a2 = args[2].value(f);
                    break;
                case 2:
                    a0 = args[0].value(f);
                    a1 = args[1].value(f);
                    break;
                case 1:
                    a0 = args[0].value(f);
                    break;
                default:
                    break;
            }
            return Intrinsics.invoke(a0, a1, a2, a3, id, f.cx, f.scope);
        }
    }

    /** Reads a variable that may not be initialized yet. */
    static final class CheckInitialized extends TreeNode {
        private final TreeNode value;
        private final String name;

        CheckInitialized(TreeNode value, String name) {
            this.value = value;
            this.name = name;
        }

        @Override
        Object eval(TreeFrame f) {
            Object v = value.eval(f);
            return v == NUMBER ? v : ScriptRuntime.checkInitialized(v, name);
        }
    }

    static final class IteratorGuard extends TreeNode {
        private final TreeNode guarded, iterator;

        IteratorGuard(TreeNode guarded, TreeNode iterator) {
            this.guarded = guarded;
            this.iterator = iterator;
        }

        @Override
        Object eval(TreeFrame f) {
            VarScope scope = f.scope;
            NativeCall activation = f.cx.currentActivationCall;
            boolean strict = f.cx.isStrictMode();
            try {
                return guarded.eval(f);
            } catch (ContinuationPending e) {
                throw e;
            } catch (Throwable e) {
                if (e instanceof Error
                        && !f.cx.hasFeature(Context.FEATURE_ENHANCED_JAVA_ACCESS)) {
                    throw e;
                }
                f.unwind(activation, strict);
                f.scope = scope;
                Object it = iterator.value(f);
                Intrinsics.invoke(it, e, null, null, Intrinsics.DSTR_ABRUPT, f.cx, f.scope);
                throw rethrow(e);
            }
        }
    }

    static final class ObjectRest extends TreeNode {
        private final TreeNode source;
        private final Object[] names;
        private final TreeNode[] computed;

        ObjectRest(TreeNode source, Object[] names, TreeNode[] computed) {
            this.source = source;
            this.names = names;
            this.computed = computed;
        }

        @Override
        Object eval(TreeFrame f) {
            Object o = source.value(f);
            Object[] keys = Arrays.copyOf(names, names.length + computed.length);
            for (int i = 0; i < computed.length; i++) {
                keys[names.length + i] = computed[i].value(f);
            }
            return ScriptRuntime.doObjectRest(f.cx, f.scope, o, keys);
        }
    }

    /** Runs statements, such as the loops of an array comprehension, before an expression. */
    static final class StatementExpression extends TreeNode {
        private final TreeStatement first;
        private final TreeNode value;

        StatementExpression(TreeStatement first, TreeNode value) {
            this.first = first;
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            TreeStatement outer = f.statement;
            TreeStatement statement = first;
            while (statement != null) {
                statement = statement.exec(f);
            }
            f.statement = outer;
            return value.eval(f);
        }
    }

    static final class With extends TreeNode {
        private final TreeNode object, value;

        With(TreeNode object, TreeNode value) {
            this.object = object;
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            f.scope = ScriptRuntime.enterWith(object.value(f), f.cx, f.scope);
            Object v = value.eval(f);
            f.scope = ScriptRuntime.leaveScope(f.scope);
            return v;
        }
    }

    static final class Scoped extends TreeNode {
        private final TreeStatement.ScopeVariables variables;
        private final TreeNode value;

        Scoped(TreeStatement.ScopeVariables variables, TreeNode value) {
            this.variables = variables;
            this.value = value;
        }

        @Override
        Object eval(TreeFrame f) {
            variables.enter(f);
            Object v = value.eval(f);
            f.scope = ScriptRuntime.leaveScope(f.scope);
            return v;
        }
    }

    static final class ArrayLiteral extends TreeNode {
        private final TreeNode[] values;
        private final boolean[] spread;
        private final int spreadCount;
        private final int[] skipIndexes, positions;

        /** spread, skipIndexes and positions are null if they aren't needed. */
        ArrayLiteral(
                TreeNode[] values,
                boolean[] spread,
                int spreadCount,
                int[] skipIndexes,
                int[] positions) {
            this.values = values;
            this.spread = spread;
            this.spreadCount = spreadCount;
            this.skipIndexes = skipIndexes;
            this.positions = positions;
        }

        @Override
        Object eval(TreeFrame f) {
            if (spread == null && skipIndexes == null) {
                Object[] elements =
                        values.length == 0 ? ScriptRuntime.emptyArgs : new Object[values.length];
                for (int i = 0; i < elements.length; i++) {
                    elements[i] = values[i].value(f);
                }
                return ScriptRuntime.newArrayLiteral(elements, null, f.cx, f.scope);
            }
            NewLiteralStorage storage =
                    NewLiteralStorage.create(f.cx, values.length - spreadCount, false);
            if (skipIndexes != null) {
                storage.setSkipIndexes(skipIndexes);
            }
            for (int i = 0; i < values.length; i++) {
                Object value = values[i].value(f);
                if (spread != null && spread[i]) {
                    storage.spread(
                            f.cx, f.scope, value, positions == null ? 0 : positions[i]);
                } else {
                    storage.pushValue(value);
                }
            }
            int[] skips = skipIndexes == null ? null : storage.getAdjustedSkipIndexes();
            return ScriptRuntime.newArrayLiteral(storage.getValues(), skips, f.cx, f.scope);
        }
    }

    static final class ObjectLiteral extends TreeNode {
        static final int VALUE = 0, GETTER = 1, SETTER = 2, SPREAD = 3;

        private final Object[] ids;
        // nodes of computed keys, or null
        private final TreeNode[] computed;
        private final TreeNode[] values;
        private final byte[] kinds;
        private final int spreadCount;
        private final int objectVar;
        // of the object if it only has plain properties, or null
        private final ObjectLayout layout;

        ObjectLiteral(
                Object[] ids,
                TreeNode[] computed,
                TreeNode[] values,
                byte[] kinds,
                int spreadCount,
                int objectVar) {
            this.ids = ids;
            this.computed = computed;
            this.values = values;
            this.kinds = kinds;
            this.spreadCount = spreadCount;
            this.objectVar = objectVar;
            layout = computed == null ? findLayout() : null;
        }

        private ObjectLayout findLayout() {
            ObjectLayout result = ObjectLayout.EMPTY;
            for (int i = 0; i < ids.length && result != null; i++) {
                if (kinds[i] != VALUE
                        || !(ids[i] instanceof String)
                        || ids[i].equals(NativeObject.PROTO_PROPERTY)
                        || ScriptRuntime.indexFromString((String) ids[i]) >= 0
                        || result.indexOf((String) ids[i]) >= 0) {
                    return null;
                }
                result = result.with((String) ids[i], true);
            }
            return result;
        }

        private Object createPlain(TreeFrame f, ScriptableObject object) {
            int count = values.length;
            ObjectSlotMap map = new ObjectSlotMap(layout, new Object[count == 0 ? 4 : count]);
            for (int i = 0; i < count; i++) {
                Object value = values[i].eval(f);
                map.store(i, value, f.num);
                if (value instanceof BaseFunction) {
                    NewLiteralStorage.inferFunctionName(ids[i], value, 0);
                }
                f.vars[objectVar] = object;
            }
            // nothing else could add properties before
            object.useObjectMap(map);
            return object;
        }

        @Override
        Object eval(TreeFrame f) {
            Context cx = f.cx;
            Scriptable object = cx.newObject(f.scope);
            // home object of methods
            f.vars[objectVar] = object;
            if (layout != null && ScopeSlotMap.isSupported(cx)) {
                return createPlain(f, (ScriptableObject) object);
            }
            NewLiteralStorage storage;
            if (spreadCount > 0) {
                storage = NewLiteralStorage.create(cx, ids.length - spreadCount, true);
            } else {
                storage =
                        NewLiteralStorage.create(
                                cx, computed == null ? ids : Arrays.copyOf(ids, ids.length));
            }
            for (int i = 0; i < values.length; i++) {
                int kind = kinds[i];
                if (kind == SPREAD) {
                    storage.spread(cx, f.scope, values[i].value(f), 0);
                    continue;
                }
                if (computed != null && computed[i] != null) {
                    storage.pushKey(computed[i].value(f));
                } else if (spreadCount > 0) {
                    storage.pushKey(ids[i]);
                }
                Object value = values[i].value(f);
                if (kind == VALUE) {
                    storage.pushValue(value);
                } else if (kind == GETTER) {
                    storage.pushGetter(value);
                } else {
                    storage.pushSetter(value);
                }
                f.vars[objectVar] = object;
            }
            ScriptRuntime.fillObjectLiteral(
                    object,
                    storage.getKeys(),
                    storage.getValues(),
                    storage.getGetterSetters(),
                    cx,
                    f.scope);
            return object;
        }
    }
}
