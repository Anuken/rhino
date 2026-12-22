/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

/**
 * What one property access, name or call in compiled code remembers, for the next time it runs. The
 * methods do what {@link ScriptRuntime} does for the same operation, and are the implementations of
 * operations in {@link rhino.optimizer.DynamicOp}. Other threads can run the same code.
 */
public final class CodeSite {
    private static final Object NOT_FOUND = Scriptable.NOT_FOUND;

    private final String name;
    private final boolean isLength;
    private JavaSite java;
    private PropertySite property;
    private NameLookup lookup;
    private JavaMethod.Site method;
    private JavaElements elements;

    /** Creates a site for a property or variable with this name, or for something else if null. */
    public CodeSite(String name) {
        this.name = name;
        isLength = "length".equals(name);
    }

    /** Returns one of the sites of a script, creating it if this is the first use. */
    public static CodeSite get(CodeSite[] sites, int index, String name) {
        CodeSite site = sites[index];
        if (site == null) {
            site = new CodeSite(name);
            sites[index] = site;
        }
        return site;
    }

    private static TreeFrame frame(Context cx, VarScope scope) {
        TreeFrame f = cx.siteFrame;
        f.scope = scope;
        return f;
    }

    private JavaSite java(boolean call) {
        JavaSite java = this.java;
        if (java == null) {
            java = new JavaSite(name, call);
            this.java = java;
        }
        return java;
    }

    private PropertySite property() {
        PropertySite property = this.property;
        if (property == null) {
            property = new PropertySite(name, false);
            this.property = property;
        }
        return property;
    }

    /** See {@link ScriptRuntime#getObjectProp(Object, String, Context, VarScope)}. */
    public Object propGet(Object object, Context cx, VarScope scope) {
        Object value = read(object, cx, scope);
        return value != NOT_FOUND ? value : ScriptRuntime.getObjectProp(object, name, cx, scope);
    }

    /** See {@link ScriptRuntime#getObjectPropNoWarn(Object, String, Context, VarScope)}. */
    public Object propGetNoWarn(Object object, Context cx, VarScope scope) {
        Object value = read(object, cx, scope);
        return value != NOT_FOUND
                ? value
                : ScriptRuntime.getObjectPropNoWarn(object, name, cx, scope);
    }

    /** Returns the value of the property, or NOT_FOUND if only the general code can get it. */
    private Object read(Object object, Context cx, VarScope scope) {
        if (object instanceof ScriptableObject) {
            if (isLength && object.getClass() == NativeArray.class) {
                return ScriptRuntime.wrapNumber(((NativeArray) object).getLength());
            }
            TreeFrame f = frame(cx, scope);
            return TreeNode.box(property().get(f, (ScriptableObject) object), f.num);
        }
        if (object instanceof NativeJavaObject) {
            if (isLength && object.getClass() == NativeJavaArray.class) {
                return ((NativeJavaArray) object).length;
            }
            TreeFrame f = frame(cx, scope);
            JavaMember member = java(false).find(f, object);
            if (member != null) {
                Object value = member.get(f);
                return TreeNode.toValue(f, value);
            }
        }
        return NOT_FOUND;
    }

    /** See {@link ScriptRuntime#setObjectProp(Object, String, Object, Context, VarScope)}. */
    public Object propSet(Object object, Object value, Context cx, VarScope scope) {
        if (object instanceof ScriptableObject) {
            if (property().set((ScriptableObject) object, value, 0)) {
                return value;
            }
        } else if (object instanceof NativeJavaObject) {
            TreeFrame f = frame(cx, scope);
            JavaMember member = java(false).find(f, object);
            if (member != null && member.set(f, value, 0)) {
                return value;
            }
        }
        return ScriptRuntime.setObjectProp(object, name, value, cx, scope);
    }

    /** See {@link ScriptRuntime#getObjectElem(Object, Object, Context, VarScope)}. */
    public Object propGetElement(Object object, Object element, Context cx, VarScope scope) {
        return isNumber(element)
                ? propGetIndex(object, ((Number) element).doubleValue(), cx, scope)
                : read(object, element, 0, cx, scope);
    }

    /** See {@link ScriptRuntime#getObjectIndex(Object, double, Context, VarScope)}. */
    public Object propGetIndex(Object object, double index, Context cx, VarScope scope) {
        return read(object, TreeNode.NUMBER, index, cx, scope);
    }

    private Object read(Object object, Object element, double index, Context cx, VarScope scope) {
        JavaElements elements = this.elements;
        if (elements == null) {
            elements = new JavaElements();
            this.elements = elements;
        }
        TreeFrame f = frame(cx, scope);
        Object value = TreeExpressions.GetElement.get(f, elements, object, element, index);
        return TreeNode.toValue(f, value);
    }

    /** See {@link ScriptRuntime#setObjectElem(Object, Object, Object, Context, VarScope)}. */
    public Object propSetElement(
            Object object, Object element, Object value, Context cx, VarScope scope) {
        if (isNumber(element)) {
            return propSetIndex(object, ((Number) element).doubleValue(), value, cx, scope);
        }
        TreeFrame f = frame(cx, scope);
        return TreeExpressions.GetElement.set(f, object, element, 0, value, 0);
    }

    /** See {@link ScriptRuntime#setObjectIndex(Object, double, Object, Context, VarScope)}. */
    public Object propSetIndex(
            Object object, double index, Object value, Context cx, VarScope scope) {
        TreeFrame f = frame(cx, scope);
        return TreeExpressions.GetElement.set(f, object, TreeNode.NUMBER, index, value, 0);
    }

    private static boolean isNumber(Object value) {
        return value instanceof Integer || value instanceof Double;
    }

    /** See {@link ScriptRuntime#getPropCallTarget}. */
    public Object propGetWithThis(Object object, Context cx, VarScope scope) {
        Object target = readFunction(object, cx, scope);
        return target != null
                ? target
                : ScriptRuntime.getPropCallTarget(object, name, cx, scope, false);
    }

    /** Like {@link #propGetWithThis}, for a call that does nothing if there is no function. */
    public Object propGetWithThisOptional(Object object, Context cx, VarScope scope) {
        Object target = readFunction(object, cx, scope);
        return target != null
                ? target
                : ScriptRuntime.getPropCallTarget(object, name, cx, scope, true);
    }

    private Object readFunction(Object object, Context cx, VarScope scope) {
        Object target = null;
        if (object instanceof ScriptableObject) {
            target = property().get(frame(cx, scope), (ScriptableObject) object);
            if (!(target instanceof JSFunction)) {
                return null;
            }
        } else if (object instanceof NativeJavaObject) {
            TreeFrame f = frame(cx, scope);
            JavaMember member = java(true).find(f, object);
            if (member == null) {
                return null;
            }
            target = member.function;
            if (target == null && member instanceof JavaMember.Absent) {
                target = member.get(f);
                if (!(target instanceof JSFunction)) {
                    return null;
                }
            }
        }
        if (target != null) {
            cx.lookupThis = object;
        }
        return target;
    }

    /** See {@link ScriptRuntime#name}. */
    public Object nameGet(VarScope scope, Context cx) {
        Object value = read(scope, cx);
        if (value == NOT_FOUND) {
            value = ScriptRuntime.name(cx, scope, name);
            lookup = NameLookup.find(cx, scope, name, lookup);
        }
        return value;
    }

    private Object read(VarScope scope, Context cx) {
        NameLookup lookup = this.lookup;
        if (lookup == null) {
            return NOT_FOUND;
        }
        TreeFrame f = frame(cx, scope);
        return TreeNode.box(lookup.read(f), f.num);
    }

    /** See {@link ScriptRuntime#getNameCallTarget}. */
    public Object nameGetWithThis(VarScope scope, Context cx) {
        return readFunction(scope, cx, false);
    }

    /** Like {@link #nameGetWithThis}, for a call that does nothing if there is no function. */
    public Object nameGetWithThisOptional(VarScope scope, Context cx) {
        return readFunction(scope, cx, true);
    }

    private Object readFunction(VarScope scope, Context cx, boolean optional) {
        Object target = read(scope, cx);
        if (target instanceof Callable) {
            cx.lookupThis = Undefined.SCRIPTABLE_UNDEFINED;
            return target;
        }
        lookup = NameLookup.find(cx, scope, name, lookup);
        return ScriptRuntime.getNameCallTarget(name, cx, scope, optional);
    }

    /** See {@link ScriptRuntime#setName}. */
    public Object nameSet(VarScope bound, Object value, Context cx, VarScope scope) {
        return write(bound, value, cx)
                ? value
                : ScriptRuntime.setName(bound, value, cx, scope, name);
    }

    /** See {@link ScriptRuntime#strictSetName}. */
    public Object nameSetStrict(VarScope bound, Object value, Context cx, VarScope scope) {
        return write(bound, value, cx)
                ? value
                : ScriptRuntime.strictSetName(bound, value, cx, scope, name);
    }

    /** Sets the variable in the scope that has it, or returns false. */
    private boolean write(VarScope bound, Object value, Context cx) {
        if (bound == null) {
            return false;
        }
        NameLookup lookup = this.lookup;
        if (lookup != null) {
            ScopeSlotMap map = lookup.map(bound);
            if (map != null) {
                return map.write(lookup.index(), value, 0);
            }
            Slot<?> slot = lookup.writableSlot(bound);
            if (slot != null) {
                slot.store(value, 0);
                return true;
            }
        }
        this.lookup = NameLookup.find(cx, bound, name, lookup);
        return false;
    }

    /** Calls the result of a call target lookup, see {@link ScriptRuntime#toCallable}. */
    public Object call(Object target, Object thisObj, Object[] args, Context cx, VarScope scope) {
        if (target instanceof NativeJavaMethod && thisObj instanceof NativeJavaObject) {
            Object result =
                    JavaMethod.call(
                            frame(cx, scope),
                            (NativeJavaMethod) target,
                            (NativeJavaObject) thisObj,
                            args,
                            method());
            if (result != NOT_FOUND) {
                return result;
            }
        }
        return ScriptRuntime.toCallable(target).call(cx, scope, thisObj, args);
    }

    /** See {@link ScriptRuntime#newObject(Object, Context, VarScope, Object[])}. */
    public Object create(Object constructor, Context cx, VarScope scope, Object[] args) {
        if (constructor != null && constructor.getClass() == NativeJavaClass.class) {
            Object result =
                    JavaMethod.construct(
                            frame(cx, scope), (NativeJavaClass) constructor, args, method());
            if (result != NOT_FOUND) {
                return result;
            }
        }
        return ScriptRuntime.newObject(constructor, cx, scope, args);
    }

    private JavaMethod.Site method() {
        JavaMethod.Site method = this.method;
        if (method == null) {
            method = new JavaMethod.Site();
            this.method = method;
        }
        return method;
    }
}
