/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package rhino;

import java.lang.reflect.Array;
import rhino.lc.type.TypeInfo;

/** Accesses elements of Java arrays for one place in the source. */
final class JavaElements extends JavaMember {
    static int length(Object array) {
        if (array instanceof Object[]) {
            return ((Object[]) array).length;
        } else if (array instanceof float[]) {
            return ((float[]) array).length;
        } else if (array instanceof int[]) {
            return ((int[]) array).length;
        }
        return Array.getLength(array);
    }

    /** Returns an element of an array like {@link TreeNode#evalJava}, or {@link #UNKNOWN}. */
    Object get(TreeFrame f, Object array, TypeInfo type, int index) {
        if (index < 0 || index >= length(array)) {
            return UNKNOWN;
        }
        if (array instanceof float[]) {
            f.num = ((float[]) array)[index];
        } else if (array instanceof int[]) {
            f.num = ((int[]) array)[index];
            return TreeNode.INTEGER;
        } else if (array instanceof Object[]) {
            Object value = ((Object[]) array)[index];
            return value == null ? null : toScript(f, value, type);
        } else if (array instanceof byte[]) {
            f.num = ((byte[]) array)[index];
        } else if (array instanceof boolean[]) {
            return ((boolean[]) array)[index] ? TreeNode.TRUE : TreeNode.FALSE;
        } else if (array instanceof short[]) {
            f.num = ((short[]) array)[index];
        } else if (array instanceof double[]) {
            f.num = ((double[]) array)[index];
        } else {
            return UNKNOWN;
        }
        return TreeNode.NUMBER;
    }

    /** Sets an element of an array, or returns false if only the general code can do that. */
    static boolean set(
            TreeFrame f, Object array, TypeInfo type, int index, Object value, double num) {
        if (index < 0 || index >= length(array)) {
            return false;
        }
        if (array instanceof Object[]) {
            Object converted = null;
            if (value != null) {
                converted = JavaField.convert(f, value, type.asClass());
                if (converted == null) {
                    return false;
                }
            }
            ((Object[]) array)[index] = converted;
            return true;
        }
        if (value == TreeNode.TRUE || value == TreeNode.FALSE) {
            if (array instanceof boolean[]) {
                ((boolean[]) array)[index] = value == TreeNode.TRUE;
                return true;
            }
            return false;
        }
        if (!JavaField.isNumber(value)) {
            return false;
        }
        num = TreeNode.number(value, num);
        if (array instanceof float[]) {
            ((float[]) array)[index] = (float) num;
        } else if (array instanceof int[] && JavaField.isInt(num)) {
            ((int[]) array)[index] = (int) num;
        } else if (array instanceof double[]) {
            ((double[]) array)[index] = num;
        } else {
            return false;
        }
        return true;
    }
}
