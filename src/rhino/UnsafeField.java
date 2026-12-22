/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import rhino.lc.member.NativeJavaField;
import sun.misc.Unsafe;

/**
 * A Java field on RoboVM, which compiles the volatile and ordered methods of Unsafe to single
 * instructions, while a call of a Field is about 100 times slower. Other platforms can't load this
 * class, since they may not have Unsafe.
 */
abstract class UnsafeField extends JavaField {
    // for a static field, the offset is relative to this class
    private final Class<?> base;
    final long offset;

    private UnsafeField(NativeJavaField member) throws ReflectiveOperationException {
        super(member);
        offset = Memory.offset(field);
        base = Modifier.isStatic(field.getModifiers()) ? field.getDeclaringClass() : null;
    }

    static JavaField create(NativeJavaField member) {
        Class<?> cl = member.raw().getType();
        try {
            if (cl == float.class) {
                return new FloatField(member);
            } else if (cl == int.class) {
                return new IntField(member);
            } else if (cl == double.class) {
                return new DoubleField(member);
            } else if (cl == long.class) {
                return new LongField(member);
            } else if (cl == boolean.class) {
                return new BooleanField(member);
            } else if (!cl.isPrimitive()) {
                return new ObjectField(member);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // reflection still works
        }
        return null;
    }

    private static final class Memory {
        static final Unsafe UNSAFE;
        private static final Method FIELD_POINTER, STATIC_ADDRESS, OBJECT_ADDRESS;

        static {
            try {
                Field field = Unsafe.class.getDeclaredField("theUnsafe");
                field.setAccessible(true);
                UNSAFE = (Unsafe) field.get(null);
                Class<?> vm = Class.forName("org.robovm.rt.VM");
                FIELD_POINTER = vm.getMethod("getFieldAddress", Field.class);
                STATIC_ADDRESS = vm.getMethod("getClassFieldAddress", long.class);
                OBJECT_ADDRESS = vm.getMethod("getObjectAddress", Object.class);
            } catch (ReflectiveOperationException e) {
                throw new LinkageError("Unsafe", e);
            }
        }

        static long offset(Field field) throws ReflectiveOperationException {
            if (!Modifier.isStatic(field.getModifiers())) {
                return UNSAFE.objectFieldOffset(field);
            }
            // reflection would have initialized the class
            field.get(null);
            Object pointer = FIELD_POINTER.invoke(null, field);
            return (Long) STATIC_ADDRESS.invoke(null, pointer)
                    - (Long) OBJECT_ADDRESS.invoke(null, field.getDeclaringClass());
        }
    }


    final Object base(TreeFrame f) {
        return base != null ? base : f.javaObject;
    }

    private static final class FloatField extends UnsafeField {
        private static final Unsafe UNSAFE = Memory.UNSAFE;

        FloatField(NativeJavaField member) throws ReflectiveOperationException {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            f.num = Float.intBitsToFloat(UNSAFE.getIntVolatile(base(f), offset));
            return TreeNode.NUMBER;
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f) || !isNumber(value)) {
                return false;
            }
            UNSAFE.putOrderedInt(
                    base(f), offset, Float.floatToRawIntBits((float) TreeNode.number(value, num)));
            return true;
        }
    }

    private static final class DoubleField extends UnsafeField {
        private static final Unsafe UNSAFE = Memory.UNSAFE;

        DoubleField(NativeJavaField member) throws ReflectiveOperationException {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            f.num = Double.longBitsToDouble(UNSAFE.getLongVolatile(base(f), offset));
            return TreeNode.NUMBER;
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f) || !isNumber(value)) {
                return false;
            }
            UNSAFE.putOrderedLong(
                    base(f), offset, Double.doubleToRawLongBits(TreeNode.number(value, num)));
            return true;
        }
    }

    private static final class IntField extends UnsafeField {
        private static final Unsafe UNSAFE = Memory.UNSAFE;

        IntField(NativeJavaField member) throws ReflectiveOperationException {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            f.num = UNSAFE.getIntVolatile(base(f), offset);
            return TreeNode.INTEGER;
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f) || !isNumber(value)) {
                return false;
            }
            num = TreeNode.number(value, num);
            if (!isInt(num)) {
                return false;
            }
            UNSAFE.putOrderedInt(base(f), offset, (int) num);
            return true;
        }
    }

    private static final class LongField extends UnsafeField {
        private static final Unsafe UNSAFE = Memory.UNSAFE;

        LongField(NativeJavaField member) throws ReflectiveOperationException {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            return UNSAFE.getLongVolatile(base(f), offset);
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f)) {
                return false;
            }
            if (value instanceof Long) {
                UNSAFE.putOrderedLong(base(f), offset, (Long) value);
                return true;
            }
            if (!isNumber(value)) {
                return false;
            }
            num = TreeNode.number(value, num);
            if (!isLong(num)) {
                return false;
            }
            UNSAFE.putOrderedLong(base(f), offset, (long) num);
            return true;
        }
    }

    private static final class BooleanField extends UnsafeField {
        private static final Unsafe UNSAFE = Memory.UNSAFE;

        BooleanField(NativeJavaField member) throws ReflectiveOperationException {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            // the compiler only replaces calls that read an aligned int or long
            int bytes = UNSAFE.getIntVolatile(base(f), offset & ~3L);
            return (byte) (bytes >> ((offset & 3) << 3)) != 0 ? TreeNode.TRUE : TreeNode.FALSE;
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f) || value != TreeNode.TRUE && value != TreeNode.FALSE) {
                return false;
            }
            UNSAFE.putBoolean(base(f), offset, value == TreeNode.TRUE);
            return true;
        }
    }

    private static final class ObjectField extends UnsafeField {
        private static final Unsafe UNSAFE = Memory.UNSAFE;

        ObjectField(NativeJavaField member) throws ReflectiveOperationException {
            super(member);
        }

        @Override
        Object get(TreeFrame f) {
            Object value = UNSAFE.getObjectVolatile(base(f), offset);
            return value == null ? null : toScript(f, value, type);
        }

        @Override
        boolean set(TreeFrame f, Object value, double num) {
            if (!writable && !isSettable(f)) {
                return false;
            }
            if (value != null) {
                value = convert(f, value, cl);
                if (value == null) {
                    return false;
                }
            }
            UNSAFE.putOrderedObject(base(f), offset, value);
            return true;
        }
    }
}
