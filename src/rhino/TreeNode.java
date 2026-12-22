/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.math.BigInteger;

/**
 * An expression of a {@link TreeFunction}. Nodes are immutable except for their inline caches, and
 * shared by every call of the function.
 */
abstract class TreeNode {
    /** Returned by {@link #eval} for a number, whose value is then in {@link TreeFrame#num}. */
    static final Object NUMBER = UniqueTag.DOUBLE_MARK;

    /**
     * Returned by {@link #evalJava} for a Java int in {@link TreeFrame#num}, which is still an
     * Integer if a function returns it to Java. Everything else treats it like {@link #NUMBER}.
     */
    static final Object INTEGER = new Object();

    /** Returned by {@link #evalJava} for an object in {@link TreeFrame#java}. */
    static final Object JAVA = new Object();

    // copies, since reading another class's static fields has to check that it is initialized
    static final Object UNDEFINED = Undefined.instance, NOT_FOUND = Scriptable.NOT_FOUND;
    static final Boolean TRUE = Boolean.TRUE, FALSE = Boolean.FALSE;

    /** Evaluates this expression, returning {@link #NUMBER} for most numbers. */
    abstract Object eval(TreeFrame f);

    /**
     * Like {@link #eval}, but may also return {@link #INTEGER}, or {@link #JAVA} for a Java object
     * instead of creating a wrapper for it.
     */
    Object evalJava(TreeFrame f) {
        return eval(f);
    }

    /** Evaluates this expression for its side effects. */
    void run(TreeFrame f) {
        eval(f);
    }

    /** Evaluates this expression as a condition. */
    boolean test(TreeFrame f) {
        Object value = eval(f);
        return value == TRUE || value != FALSE && isTrue(f, value);
    }

    /** Converts a result of {@link #evalJava} to a condition. */
    static boolean isTrue(TreeFrame f, Object value) {
        if (value == TRUE) {
            return true;
        }
        if (value == FALSE || value == UNDEFINED || value == null) {
            return false;
        }
        if (value == NUMBER || value == INTEGER) {
            double d = f.num;
            return d == d && d != 0;
        }
        if (value == JAVA) {
            return f.cx.isVersionECMA1() || ScriptRuntime.toBoolean(wrapJava(f));
        }
        return toBoolean(f.cx, value);
    }

    /** Evaluates this expression to an object scripts can see. */
    final Object value(TreeFrame f) {
        Object value = eval(f);
        return value == NUMBER ? ScriptRuntime.wrapNumber(f.num) : value;
    }

    /** Creates a wrapper for the last object {@link #evalJava} returned. */
    static Object wrapJava(TreeFrame f) {
        return f.javaClass.wrap(f.topLevel(), f.java);
    }

    /** Converts the last result of {@link #evalJava} to an object scripts can see. */
    static Object toValue(TreeFrame f, Object value) {
        return value == JAVA ? wrapJava(f) : box(value, f.num);
    }

    /** Converts the last result of {@link #evalJava} to a result of {@link #eval}. */
    static Object toEval(TreeFrame f, Object value) {
        return value == JAVA ? wrapJava(f) : value == INTEGER ? NUMBER : value;
    }

    /** Stores the last result of {@link #evalJava} in a variable. */
    static void storeJava(TreeFrame f, int var, Object value) {
        if (value == NUMBER || value == INTEGER) {
            f.nums[var] = f.num;
            value = NUMBER;
        } else if (value == JAVA) {
            f.setJavaVar(var, f.java, f.javaClass);
            return;
        }
        f.vars[var] = value;
    }

    static Object box(Object value, double num) {
        return value == NUMBER
                ? ScriptRuntime.wrapNumber(num)
                : value == INTEGER ? ScriptRuntime.wrapInt((int) num) : value;
    }

    /** Returns whether {@link #number} can convert a value. */
    static boolean isNumber(Object value) {
        return value == NUMBER
                || value == INTEGER
                || value instanceof Double
                || value instanceof Integer;
    }

    static double number(Object value, double num) {
        return value == NUMBER || value == INTEGER ? num : ((Number) value).doubleValue();
    }

    /** Returns the result of an operation, moving it to the frame if it is not a BigInt. */
    static Object result(TreeFrame f, Number value) {
        if (value instanceof BigInteger) {
            return value;
        }
        f.num = value.doubleValue();
        return NUMBER;
    }

    static boolean isNullish(Object value) {
        return value == null || value == UNDEFINED || Undefined.isUndefined(value);
    }

    private static boolean toBoolean(Context cx, Object value) {
        if (value instanceof ScriptableObject
                && cx.isVersionECMA1()
                && !((ScriptableObject) value).avoidObjectDetection()) {
            return true;
        }
        return ScriptRuntime.toBoolean(value);
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> RuntimeException rethrow(Throwable e) throws T {
        throw (T) e;
    }
}
