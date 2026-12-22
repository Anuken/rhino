/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package rhino;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Calls Java methods for interpreted code, on platforms that have something faster than {@link
 * Method#invoke}. It should be set before any script runs.
 *
 * <p>Arguments are in registers: longs has the integers, chars and booleans, doubles has the floats
 * and doubles, and objects has the rest. The first elements of args are the indexes of the
 * registers with the object to call the method on, unless it is static, and then with each argument.
 * Objects always have the right type. What the method throws is not wrapped. If
 * virtual is false, overrides of the method are ignored.
 */
public abstract class MethodCaller {
    /** The caller to use, or null for reflection. */
    public static volatile MethodCaller instance;

    /** Returns what the other methods need to call a method, or 0 if reflection has to do it. */
    public abstract long prepare(Method method);

    /** Like {@link #prepare}, for {@link #construct}. */
    public long prepareConstructor(Constructor<?> constructor) {
        return 0;
    }

    /** Creates an object. The first element of args is for the first argument. */
    public Object construct(
            long constructor, int[] args, long[] longs, double[] doubles, Object[] objects) {
        throw new UnsupportedOperationException();
    }

    /** Calls a method that returns an integer, a char, a boolean or nothing. */
    public abstract long callLong(
            long call,
            boolean virtual,
            int[] args,
            long[] longs,
            double[] doubles,
            Object[] objects);

    /** Calls a method that returns a float or double. */
    public abstract double callDouble(
            long call,
            boolean virtual,
            int[] args,
            long[] longs,
            double[] doubles,
            Object[] objects);

    /** Calls a method that returns an object. */
    public abstract Object callObject(
            long call,
            boolean virtual,
            int[] args,
            long[] longs,
            double[] doubles,
            Object[] objects);
}
