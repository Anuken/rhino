/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import rhino.lc.member.NativeJavaField;
import rhino.lc.type.TypeInfo;

/** A Java field. The subclasses for each type avoid boxing. */
class JavaField extends JavaMember {
    private static final boolean IS_ROBOVM = Kit.classOrNull("org.robovm.rt.VM") != null;

    final Field field;
    final TypeInfo type;
    final Class<?> cl;

    /** Whether objects can set this. Otherwise, {@link #isSettable} decides. */
    final boolean writable;

    JavaField(NativeJavaField member) {
        field = member.raw();
        type = member.type();
        cl = field.getType();
        writable = (field.getModifiers() & (Modifier.FINAL | Modifier.STATIC)) == 0;
    }

    static JavaField of(NativeJavaField member) {
        JavaField field = (JavaField) member.accessor;
        if (field == null) {
            field = create(member);
            member.accessor = field;
        }
        return field;
    }

    private static JavaField create(NativeJavaField member) {
        Class<?> cl = member.raw().getType();
        if (IS_ROBOVM) {
            JavaField field = UnsafeField.create(member);
            if (field != null) {
                return field;
            }
        }
        if (cl == float.class || cl == double.class) {
            return new Real(member);
        } else if (cl == int.class || cl == short.class || cl == byte.class || cl == char.class) {
            return new Int(member);
        } else if (cl == long.class) {
            return new LongField(member);
        } else if (cl == boolean.class) {
            return new Bool(member);
        }
        return new JavaField(member);
    }

    @Override
    Object get(TreeFrame f) {
        Object value;
        try {
            value = field.get(f.javaObject);
        } catch (IllegalAccessException e) {
            throw Context.throwAsScriptRuntimeEx(e);
        }
        return value == null ? null : cl.isPrimitive() ? value : toScript(f, value, type);
    }

    @Override
    boolean set(TreeFrame f, Object value, double num) {
        if (cl.isPrimitive() || !writable && !isSettable(f)) {
            return false;
        }
        Object converted = null;
        if (value != null) {
            converted = convert(f, value, cl);
            if (converted == null) {
                return false;
            }
        }
        try {
            field.set(f.javaObject, converted);
        } catch (IllegalAccessException e) {
            throw Context.throwAsScriptRuntimeEx(e);
        }
        return true;
    }

    /** Converts a result of evalJava to a class of objects if that is trivial, or returns null. */
    static Object convert(TreeFrame f, Object value, Class<?> cl) {
        if (value == TreeNode.JAVA) {
            return cl.isInstance(f.java) ? f.java : null;
        }
        return convert(value, cl);
    }

    /** Like the above, for a value that scripts can see. */
    static Object convert(Object value, Class<?> cl) {
        Class<?> valueClass = value.getClass();
        if (valueClass == cl) {
            return cl == Class.class || cl == UniqueTag.class ? null : value;
        }
        if (cl != String.class) {
            Object object = unwrap(value);
            return cl.isInstance(object) ? object : null;
        }
        return null;
    }

    /** Returns the object of a wrapper, or null for anything else and for wrappers of classes. */
    static Object unwrap(Object value) {
        if (value.getClass() == NativeJavaObject.class) {
            return ((NativeJavaObject) value).javaObject;
        }
        return value instanceof NativeJavaObject && !(value instanceof NativeJavaClass)
                ? ((NativeJavaObject) value).unwrap()
                : null;
    }

    /** Returns whether this can be set, which adapters don't do for static fields. */
    final boolean isSettable(TreeFrame f) {
        NativeJavaObject wrapper = f.javaWrapper;
        return !Modifier.isFinal(field.getModifiers())
                && (writable || wrapper == null || wrapper.prototype == null);
    }

    static boolean isInt(double num) {
        return num > -2147483649.0 && num < 2147483648.0;
    }

    /** Returns whether {@link TreeNode#number} can convert a value, including Java's numbers. */
    static boolean isNumber(Object value) {
        return TreeNode.isNumber(value) || value instanceof Float || value instanceof Long;
    }

    /** Returns whether a number is an integer that a long and a double can both represent. */
    static boolean isLong(double num) {
        return Math.abs(num) < 0x1p53;
    }

    /** A field of type float or double. */
    private static final class Real extends JavaField {
        private final boolean isFloat;

        Real(NativeJavaField member) {
            super(member);
            isFloat = cl == float.class;
        }

        @Override
        Object get(TreeFrame f) {
            try {
                f.num = field.getDouble(f.javaObject);
            } catch (IllegalAccessException e) {
                throw Context.throwAsScriptRuntimeEx(e);
            }
            return TreeNode.NUMBER;
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f) || !isNumber(value)) {
                return false;
            }
            num = TreeNode.number(value, num);
            try {
                if (isFloat) {
                    field.setFloat(f.javaObject, (float) num);
                } else {
                    field.setDouble(f.javaObject, num);
                }
            } catch (IllegalAccessException e) {
                throw Context.throwAsScriptRuntimeEx(e);
            }
            return true;
        }
    }

    /** A field whose values are integers. */
    private static final class Int extends JavaField {
        Int(NativeJavaField member) {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            try {
                f.num = field.getInt(f.javaObject);
            } catch (IllegalAccessException e) {
                throw Context.throwAsScriptRuntimeEx(e);
            }
            return cl == int.class ? TreeNode.INTEGER : TreeNode.NUMBER;
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f) || cl != int.class || !isNumber(value)) {
                return false;
            }
            num = TreeNode.number(value, num);
            if (!isInt(num)) {
                return false;
            }
            try {
                field.setInt(f.javaObject, (int) num);
            } catch (IllegalAccessException e) {
                throw Context.throwAsScriptRuntimeEx(e);
            }
            return true;
        }
    }

    private static final class LongField extends JavaField {
        LongField(NativeJavaField member) {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            try {
                return field.getLong(f.javaObject);
            } catch (IllegalAccessException e) {
                throw Context.throwAsScriptRuntimeEx(e);
            }
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f) || !isNumber(value)) {
                return false;
            }
            num = TreeNode.number(value, num);
            if (!isLong(num) && !(value instanceof Long)) {
                return false;
            }
            try {
                field.setLong(f.javaObject, value instanceof Long ? (Long) value : (long) num);
            } catch (IllegalAccessException e) {
                throw Context.throwAsScriptRuntimeEx(e);
            }
            return true;
        }
    }

    private static final class Bool extends JavaField {
        Bool(NativeJavaField member) {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            try {
                return field.getBoolean(f.javaObject) ? TreeNode.TRUE : TreeNode.FALSE;
            } catch (IllegalAccessException e) {
                throw Context.throwAsScriptRuntimeEx(e);
            }
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f) || value != TreeNode.TRUE && value != TreeNode.FALSE) {
                return false;
            }
            try {
                field.setBoolean(f.javaObject, value == TreeNode.TRUE);
            } catch (IllegalAccessException e) {
                throw Context.throwAsScriptRuntimeEx(e);
            }
            return true;
        }
    }
}
