/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package rhino;

import java.lang.reflect.Array;
import rhino.lc.type.TypeInfo;

/** Accesses elements of Java arrays for one place in the source. */
final class JavaElements extends JavaMember {
    // on iOS, reading fields of other classes checks if they're initialized
    private static final Object NUMBER = TreeNode.NUMBER;

    // tests of Object[] are slow on iOS, so they come last

    static int length(Object array) {
        if (array instanceof float[]) {
            return ((float[]) array).length;
        } else if (array instanceof int[]) {
            return ((int[]) array).length;
        } else if (array instanceof Object[]) {
            return ((Object[]) array).length;
        }
        return Array.getLength(array);
    }

    /** Returns an element of an array like {@link TreeNode#evalJava}, or {@link #UNKNOWN}. */
    Object get(TreeFrame f, Object array, TypeInfo type, int index) {
        if (index < 0) {
            return UNKNOWN;
        }
        if (array instanceof float[]) {
            float[] floats = (float[]) array;
            if (index >= floats.length) {
                return UNKNOWN;
            }
            f.num = floats[index];
            return NUMBER;
        } else if (array instanceof int[]) {
            int[] ints = (int[]) array;
            if (index >= ints.length) {
                return UNKNOWN;
            }
            f.num = ints[index];
            return TreeNode.INTEGER;
        } else if (index >= length(array)) {
            return UNKNOWN;
        } else if (array instanceof byte[]) {
            f.num = ((byte[]) array)[index];
        } else if (array instanceof boolean[]) {
            return ((boolean[]) array)[index] ? TreeNode.TRUE : TreeNode.FALSE;
        } else if (array instanceof short[]) {
            f.num = ((short[]) array)[index];
        } else if (array instanceof double[]) {
            f.num = ((double[]) array)[index];
        } else if (array instanceof Object[]) {
            Object value = ((Object[]) array)[index];
            return value == null ? null : toScript(f, value, type);
        } else {
            return UNKNOWN;
        }
        return NUMBER;
    }

    /** Sets an element of an array, or returns false if only the general code can do that. */
    static boolean set(
            TreeFrame f, Object array, TypeInfo type, int index, Object value, double num) {
        if (index < 0) {
            return false;
        }
        boolean isNumber = value == NUMBER || JavaField.isNumber(value);
        if (isNumber) {
            num = TreeNode.number(value, num);
        }
        if (array instanceof float[]) {
            float[] floats = (float[]) array;
            if (!isNumber || index >= floats.length) {
                return false;
            }
            floats[index] = (float) num;
        } else if (array instanceof int[]) {
            int[] ints = (int[]) array;
            if (!isNumber || index >= ints.length || !JavaField.isInt(num)) {
                return false;
            }
            ints[index] = (int) num;
        } else if (index >= length(array)) {
            return false;
        } else if (array instanceof boolean[]) {
            if (value != TreeNode.TRUE && value != TreeNode.FALSE) {
                return false;
            }
            ((boolean[]) array)[index] = value == TreeNode.TRUE;
        } else if (array instanceof double[]) {
            if (!isNumber) {
                return false;
            }
            ((double[]) array)[index] = num;
        } else if (array instanceof Object[]) {
            Object converted = null;
            if (value != null) {
                converted = JavaField.convert(f, value, type.asClass());
                if (converted == null) {
                    return false;
                }
            }
            ((Object[]) array)[index] = converted;
        } else {
            return false;
        }
        return true;
    }
}
