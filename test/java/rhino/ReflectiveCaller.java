/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/** Tests the code for platforms with a {@link MethodCaller} on those without. */
public class ReflectiveCaller extends MethodCaller {
    private final List<Executable> executables = new ArrayList<>();

    private long add(Executable executable) {
        if (!Modifier.isPublic(executable.getDeclaringClass().getModifiers())
                || !Modifier.isPublic(executable.getModifiers())) {
            return 0;
        }
        executables.add(executable);
        return executables.size();
    }

    @Override
    public long prepare(Method method) {
        return add(method);
    }

    @Override
    public long prepareConstructor(Constructor<?> constructor) {
        return add(constructor);
    }

    @Override
    public Object construct(
            long constructor, int[] args, long[] longs, double[] doubles, Object[] objects) {
        return invoke(constructor, args, longs, doubles, objects);
    }

    @Override
    public long callLong(
            long call,
            boolean virtual,
            int[] args,
            long[] longs,
            double[] doubles,
            Object[] objects) {
        assertTrue(virtual);
        Object result = invoke(call, args, longs, doubles, objects);
        if (result instanceof Boolean) {
            return (Boolean) result ? 1 : 0;
        } else if (result instanceof Character) {
            return (Character) result;
        }
        return result == null ? 0 : ((Number) result).longValue();
    }

    @Override
    public double callDouble(
            long call,
            boolean virtual,
            int[] args,
            long[] longs,
            double[] doubles,
            Object[] objects) {
        assertTrue(virtual);
        return ((Number) invoke(call, args, longs, doubles, objects)).doubleValue();
    }

    @Override
    public Object callObject(
            long call,
            boolean virtual,
            int[] args,
            long[] longs,
            double[] doubles,
            Object[] objects) {
        assertTrue(virtual);
        return invoke(call, args, longs, doubles, objects);
    }

    private Object invoke(
            long call, int[] registers, long[] longs, double[] doubles, Object[] objects) {
        Executable executable = executables.get((int) call - 1);
        int next = 0;
        Object target = null;
        if (executable instanceof Method && !Modifier.isStatic(executable.getModifiers())) {
            target = objects[registers[next++]];
        }
        Class<?>[] types = executable.getParameterTypes();
        Object[] values = new Object[types.length];
        for (int i = 0; i < values.length; i++) {
            int register = registers[next++];
            Class<?> type = types[i];
            if (!type.isPrimitive()) {
                values[i] = objects[register];
            } else if (type == boolean.class) {
                values[i] = longs[register] != 0;
            } else if (type == char.class) {
                values[i] = (char) longs[register];
            } else if (type == byte.class) {
                values[i] = (byte) longs[register];
            } else if (type == short.class) {
                values[i] = (short) longs[register];
            } else if (type == int.class) {
                values[i] = (int) longs[register];
            } else if (type == long.class) {
                values[i] = longs[register];
            } else if (type == float.class) {
                values[i] = (float) doubles[register];
            } else {
                values[i] = doubles[register];
            }
        }
        try {
            return executable instanceof Method
                    ? ((Method) executable).invoke(target, values)
                    : ((Constructor<?>) executable).newInstance(values);
        } catch (InvocationTargetException e) {
            throw ReflectiveCaller.<RuntimeException>rethrow(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T rethrow(Throwable e) throws T {
        throw (T) e;
    }
}
