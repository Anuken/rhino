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
    private ObjectLayout layout;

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
        // storing a reference is more expensive than this check
        if (f.scope != scope) {
            f.scope = scope;
        }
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
        if (object instanceof NativeJavaObject) {
            Object value = readJava(object, cx, scope);
            if (value != NOT_FOUND) {
                return value;
            }
        } else if (object instanceof ScriptableObject) {
            PropertySite property = this.property;
            if (property != null) {
                Object value = property.getStored((ScriptableObject) object);
                if (value != NOT_FOUND) {
                    return value;
                }
            }
        }
        return search(object, cx, scope);
    }

    private Object search(Object object, Context cx, VarScope scope) {
        Object value =
                object instanceof ScriptableObject ? read(object, cx, scope) : NOT_FOUND;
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
                return ((NativeArray) object).getLengthAsNumber();
            }
            PropertySite property = property();
            Object value = property.getRemembered((ScriptableObject) object);
            if (value != NOT_FOUND) {
                return value;
            }
            TreeFrame f = frame(cx, scope);
            return TreeNode.box(property.get(f, (ScriptableObject) object), f.num);
        }
        return object instanceof NativeJavaObject ? readJava(object, cx, scope) : NOT_FOUND;
    }

    private Object readJava(Object object, Context cx, VarScope scope) {
        if (isLength && object.getClass() == NativeJavaArray.class) {
            return ((NativeJavaArray) object).length;
        }
        TreeFrame f = frame(cx, scope);
        JavaMember member = java(false).find(f, object);
        if (member != null) {
            Object value = member.get(f);
            return TreeNode.toValue(f, value);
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

    /** See {@link ScriptRuntime#propIncrDecr(Object, String, Context, VarScope, int)}. */
    public Object propIncrement(Object object, Context cx, VarScope scope, int mask) {
        if (object instanceof ScriptableObject) {
            ScriptableObject target = (ScriptableObject) object;
            PropertySite property = property();
            Object value = property.getRemembered(target);
            if (value == NOT_FOUND) {
                TreeFrame f = frame(cx, scope);
                value = TreeNode.box(property.get(f, target), f.num);
            }
            if (value instanceof Number) {
                Number updated = ScriptRuntime.incrDecrNumber((Number) value, mask);
                if (property.set(target, updated, 0)) {
                    return (mask & Node.POST_FLAG) == 0 ? updated : value;
                }
            }
        } else if (object instanceof NativeJavaObject) {
            TreeFrame f = frame(cx, scope);
            JavaMember member = java(false).find(f, object);
            Object value = member == null ? NOT_FOUND : TreeNode.toValue(f, member.get(f));
            if (value instanceof Number) {
                Number updated = ScriptRuntime.incrDecrNumber((Number) value, mask);
                if (member.set(f, updated, 0)) {
                    return (mask & Node.POST_FLAG) == 0 ? updated : value;
                }
            }
        }
        return ScriptRuntime.propIncrDecr(object, name, cx, scope, mask);
    }

    /** See {@link ScriptRuntime#getObjectElem(Object, Object, Context, VarScope)}. */
    public Object propGetElement(Object object, Object element, Context cx, VarScope scope) {
        return isNumber(element)
                ? propGetIndex(object, ((Number) element).doubleValue(), cx, scope)
                : read(object, element, 0, cx, scope);
    }

    /** See {@link ScriptRuntime#getObjectIndex(Object, double, Context, VarScope)}. */
    public Object propGetIndex(Object object, double index, Context cx, VarScope scope) {
        if (object != null && object.getClass() == NativeArray.class) {
            int i = (int) index;
            Object value = i == index ? ((NativeArray) object).getPlainElement(i) : NOT_FOUND;
            return value != NOT_FOUND
                    ? value
                    : ScriptRuntime.getObjectIndex(object, index, cx, scope);
        }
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
        if (object != null && object.getClass() == NativeArray.class) {
            int i = (int) index;
            return i == index && ((NativeArray) object).setPlainElement(i, value)
                    ? value
                    : ScriptRuntime.setObjectIndex(object, index, value, cx, scope);
        }
        TreeFrame f = frame(cx, scope);
        return TreeExpressions.GetElement.set(f, object, TreeNode.NUMBER, index, value, 0);
    }

    private static boolean isNumber(Object value) {
        return value instanceof Integer || value instanceof Double;
    }

    /**
     * See {@link ScriptRuntime#getPropCallTarget}. This only leaves a this object in the context if
     * it isn't the object, see {@link ScriptRuntime#takeLookupThis(Object, Context)}.
     */
    public Object propGetWithThis(Object object, Context cx, VarScope scope) {
        Object target = readFunction(object, cx, scope);
        return target != null
                ? ScriptRuntime.withUsualThis(target, cx)
                : ScriptRuntime.getPropCallTarget(object, name, cx, scope, false);
    }

    /** Like {@link #propGetWithThis}, for a call that does nothing if there is no function. */
    public Object propGetWithThisOptional(Object object, Context cx, VarScope scope) {
        Object target = readFunction(object, cx, scope);
        return target != null
                ? ScriptRuntime.withUsualThis(target, cx)
                : ScriptRuntime.getPropCallTarget(object, name, cx, scope, true);
    }

    private Object readFunction(Object object, Context cx, VarScope scope) {
        Object target = null;
        if (object instanceof NativeJavaObject) {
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
        } else if (object instanceof ScriptableObject) {
            PropertySite property = this.property;
            if (property != null) {
                target = property.getStored((ScriptableObject) object);
            }
            if (!(target instanceof JSFunction)) {
                target = searchFunction((ScriptableObject) object, cx, scope);
            }
        }
        return target;
    }

    private Object searchFunction(ScriptableObject object, Context cx, VarScope scope) {
        PropertySite property = property();
        Object target = property.getRemembered(object);
        if (target == NOT_FOUND) {
            target = property.get(frame(cx, scope), object);
        }
        return target instanceof JSFunction ? target : null;
    }

    /** See {@link ScriptRuntime#name}. */
    public Object nameGet(VarScope scope, Context cx) {
        Object value = read(scope);
        if (value == NOT_FOUND) {
            value = ScriptRuntime.name(cx, scope, name);
            lookup = NameLookup.find(cx, scope, name, lookup);
        }
        return value;
    }

    private Object read(VarScope scope) {
        NameLookup lookup = this.lookup;
        return lookup == null ? NOT_FOUND : lookup.get(scope);
    }

    /**
     * See {@link ScriptRuntime#getNameCallTarget}. This only leaves a this object in the context if
     * it isn't undefined.
     */
    public Object nameGetWithThis(VarScope scope, Context cx) {
        return readFunction(scope, cx, false);
    }

    /** Like {@link #nameGetWithThis}, for a call that does nothing if there is no function. */
    public Object nameGetWithThisOptional(VarScope scope, Context cx) {
        return readFunction(scope, cx, true);
    }

    private Object readFunction(VarScope scope, Context cx, boolean optional) {
        Object target = read(scope);
        if (target instanceof Callable) {
            return ScriptRuntime.withUsualThis(target, cx);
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

    /** See {@link ScriptRuntime#nameIncrDecr(VarScope, String, Context, int)}. */
    public Object nameIncrement(VarScope scope, Context cx, int mask) {
        NameLookup lookup = this.lookup;
        Object value = lookup == null ? NOT_FOUND : lookup.get(scope);
        if (value instanceof Number) {
            Number updated = ScriptRuntime.incrDecrNumber((Number) value, mask);
            ScopeSlotMap map = lookup.map(scope);
            Slot<?> slot = map == null ? lookup.writableSlot(scope) : null;
            if (slot != null) {
                slot.store(updated, 0);
            }
            if (slot != null || map != null && map.write(lookup.index(), updated, 0)) {
                return (mask & Node.POST_FLAG) == 0 ? updated : value;
            }
        } else if (value == NOT_FOUND) {
            this.lookup = NameLookup.find(cx, scope, name, lookup);
        }
        return ScriptRuntime.nameIncrDecr(scope, name, cx, mask);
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
        } else if (target instanceof JSFunction) {
            return ((JSFunction) target).call(cx, scope, thisObj, args);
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

    /**
     * Returns the names of the properties of an object literal as one string for {@link
     * #fillLiteral}, or null if that can't create it.
     */
    public static String joinNames(Object[] ids) {
        if (ObjectLayout.forLiteral(ids) == null) {
            return null;
        }
        StringBuilder names = new StringBuilder();
        for (Object id : ids) {
            if (((String) id).indexOf(0) >= 0) {
                return null;
            }
            names.append((String) id).append((char) 0);
        }
        return names.toString();
    }

    private static ObjectLayout splitNames(String names) {
        ObjectLayout result = ObjectLayout.EMPTY;
        for (int start = 0; start < names.length(); ) {
            int end = names.indexOf(0, start);
            result = result.with(names.substring(start, end).intern(), true);
            start = end + 1;
        }
        return result;
    }

    /** Returns an object for {@link #fillLiteral}, which has to be called before it's used. */
    public static Scriptable newLiteral(Context cx, VarScope scope) {
        if (!ScopeSlotMap.isSupported(cx)) {
            return cx.newObject(scope);
        }
        NativeObject object = new NativeObject((ObjectSlotMap) null);
        ScriptRuntime.setBuiltinProtoAndParent(object, scope, TopLevel.Builtins.Object);
        return object;
    }

    /** Adds the properties of an object literal, whose names are from {@link #joinNames}. */
    public void fillLiteral(
            Scriptable object, Object[] values, String names, Context cx, VarScope scope) {
        ObjectLayout layout = this.layout;
        if (layout == null) {
            layout = splitNames(names);
            this.layout = layout;
        }
        if (!ScopeSlotMap.isSupported(cx)) {
            ScriptRuntime.fillObjectLiteral(object, layout.names, values, null, cx, scope);
            return;
        }
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof BaseFunction) {
                NewLiteralStorage.inferFunctionName(layout.names[i], values[i], 0);
            }
        }
        ((NativeObject) object)
                .useObjectMap(new ObjectSlotMap(layout, values.length == 0 ? new Object[4] : values));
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
