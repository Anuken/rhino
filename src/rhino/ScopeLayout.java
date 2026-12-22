/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

/**
 * The variables that every scope of the same function or block starts out with. Sharing them lets
 * scopes store values in an array, and lets code that uses a variable remember its index.
 */
final class ScopeLayout {
    /** Initial value of a function that is yet to be declared. */
    static final Object ABSENT = Scriptable.NOT_FOUND;

    final String[] names;
    final int[] attributes;
    final Object[] initialValues;
    // hash table of indices plus one
    private final int[] table;

    /** If a name is repeated, the last one is used. */
    ScopeLayout(String[] names, int[] attributes, Object[] initialValues) {
        this.names = names;
        this.attributes = attributes;
        this.initialValues = initialValues;
        int size = 4;
        while (size < names.length * 2) {
            size *= 2;
        }
        table = new int[size];
        for (int i = names.length - 1; i >= 0; i--) {
            if (indexOf(names[i]) >= 0) continue;
            int slot = names[i].hashCode() & (size - 1);
            while (table[slot] != 0) {
                slot = (slot + 1) & (size - 1);
            }
            table[slot] = i + 1;
        }
    }

    /** Returns the index of a variable, or -1. */
    int indexOf(String name) {
        int[] table = this.table;
        String[] names = this.names;
        int mask = table.length - 1;
        for (int slot = name.hashCode() & mask; ; slot = (slot + 1) & mask) {
            int index = table[slot] - 1;
            if (index < 0) {
                return -1;
            }
            String other = names[index];
            if (other == name || other.equals(name)) {
                return index;
            }
        }
    }
}
