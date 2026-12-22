/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import rhino.lc.member.ExecutableBox;
import rhino.lc.type.TypeInfo;

/**
 * What a name means for the Java objects or the class of a {@link JavaMembers}, resolved once so
 * that {@link TreeFunction} code can use it without another lookup, and without boxing numbers.
 */
abstract class JavaMember {
    /** Returned by get if only the general code can handle this. */
    static final Object UNKNOWN = Scriptable.NOT_FOUND;

    /** Used for names that only the general code can handle. */
    static final JavaMember NONE = new JavaMember() {};

    /** The method, or several with the same name, if this is a {@link Function}, or null. */
    final NativeJavaMethod function;

    /** The classes of the last objects this member returned that were plain. */
    PlainClass plainClass;

    JavaMember() {
        this(null);
    }

    JavaMember(NativeJavaMethod function) {
        this.function = function;
    }

    /**
     * Returns the value of this member for the object in {@link TreeFrame#javaObject}, like {@link
     * TreeNode#evalJava}, or {@link #UNKNOWN}.
     */
    Object get(TreeFrame f) {
        return UNKNOWN;
    }

    /**
     * Sets this member for the object in {@link TreeFrame#javaObject}. The value is a result of
     * {@link TreeNode#evalJava}, with num as its number. Returns false if only the general code can
     * do this.
     */
    boolean set(TreeFrame f, Object value, double num) {
        return false;
    }

    /**
     * Converts a non-null object to a script value, or puts it in the frame and returns {@link
     * TreeNode#JAVA} if wrapping it would do nothing special.
     */
    final Object toScript(TreeFrame f, Object value, TypeInfo type) {
        WrapFactory factory = f.cx.getWrapFactory();
        Class<?> cl = value.getClass();
        for (PlainClass plain = plainClass; plain != null; plain = plain.next) {
            if (plain.cl == cl && plain.factory == factory && plain.declaredType == type) {
                f.java = value;
                f.javaClass = plain;
                return TreeNode.JAVA;
            }
        }
        if ((cl == String.class || cl == Boolean.class) && !factory.isJavaPrimitiveWrap()) {
            return value;
        }
        Object wrapped = factory.wrap(f.cx, f.topLevel(), value, type);
        if (PlainClass.isPlain(wrapped, value)) {
            plainClass =
                    new PlainClass(factory, (NativeJavaObject) wrapped, type, plainClass);
        }
        return wrapped;
    }

    /** A method, or several with the same name. */
    static final class Function extends JavaMember {
        Function(NativeJavaMethod function) {
            super(function);
        }

        @Override
        Object get(TreeFrame f) {
            return function;
        }
    }

    /** A property that is read with a getter. */
    static final class Property extends JavaMember {
        private final ExecutableBox getter;

        Property(ExecutableBox getter) {
            this.getter = getter;
        }

        @Override
        Object get(TreeFrame f) {
            Object value = getter.invoke(f.javaObject, ScriptRuntime.emptyArgs);
            if (value == null) {
                return null;
            }
            TypeInfo type = getter.getReturnType();
            return type.isPrimitive()
                    ? f.cx.getWrapFactory().wrap(f.cx, f.scope, value, type)
                    : toScript(f, value, type);
        }
    }

    /** A class inside of the class that has this member. */
    static final class NestedClass extends JavaMember {
        private final Class<?> cl;
        private WrapFactory factory;
        private NativeJavaClass wrapper;

        NestedClass(Class<?> cl) {
            this.cl = cl;
        }

        @Override
        Object get(TreeFrame f) {
            WrapFactory current = f.cx.getWrapFactory();
            NativeJavaClass wrapper = this.wrapper;
            if (wrapper != null && factory == current) {
                return wrapper;
            }
            Scriptable wrapped = current.wrapJavaClass(f.cx, f.topLevel(), cl);
            wrapped.setParentScope(f.javaWrapper.getParentScope());
            if (wrapped.getClass() == NativeJavaClass.class) {
                factory = current;
                this.wrapper = (NativeJavaClass) wrapped;
            }
            return wrapped;
        }
    }

    /** A name that no member has, but that the prototype of the object may have. */
    static final class Absent extends JavaMember {
        private final String name;

        Absent(String name) {
            this.name = name;
        }

        private Slot<Scriptable> find(NativeJavaObject object) {
            Scriptable prototype = object == null ? null : object.prototype;
            if (prototype == null || prototype.getClass() != NativeObject.class) {
                return null;
            }
            Slot<Scriptable> slot = ((NativeObject) prototype).getMap().query(name, 0);
            return slot != null && slot.getClass() == StandardSlot.class ? slot : null;
        }

        @Override
        Object get(TreeFrame f) {
            Slot<Scriptable> slot = find(f.javaWrapper);
            return slot == null ? UNKNOWN : slot.read(f);
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            NativeJavaObject object = f.javaWrapper;
            Slot<Scriptable> slot = find(object);
            if (slot == null
                    || slot.getAttributes() != ScriptableObject.EMPTY
                    || ((NativeObject) object.prototype).isSealed()) {
                return false;
            }
            if (value == TreeNode.JAVA) {
                value = TreeNode.wrapJava(f);
            } else if (value == TreeNode.INTEGER) {
                value = TreeNode.NUMBER;
            }
            slot.store(value, num);
            return true;
        }
    }
}
