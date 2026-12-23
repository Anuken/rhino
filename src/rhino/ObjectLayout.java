/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.Arrays;

/**
 * The names of the properties of objects with an {@link ObjectSlotMap}, in the order they were
 * added. Objects that got the same properties in the same order share their layout, so code that
 * uses a property can remember where it is, see {@link PropertySite}.
 */
final class ObjectLayout {
    static final ObjectLayout EMPTY = new ObjectLayout(new String[0]);

    private static final int MAX_SIZE = 128;
    // limits for names that aren't known to be in the source code
    private static final int MAX_DYNAMIC_SIZE = 16, MAX_DYNAMIC_NEXT = 16;

    final String[] names;
    // hash table of indices plus one
    private final byte[] table;
    // layouts with one more name, which is the last one; replaced to change it
    private volatile ObjectLayout[] next = {};

    private ObjectLayout(String[] names) {
        this.names = names;
        int size = 4;
        while (size < names.length * 2) {
            size *= 2;
        }
        table = new byte[size];
        for (int i = 0; i < names.length; i++) {
            int slot = names[i].hashCode() & (size - 1);
            while (table[slot] != 0) {
                slot = (slot + 1) & (size - 1);
            }
            table[slot] = (byte) (i + 1);
        }
    }

    /**
     * Returns the layout of an object literal with these keys, or null if an object with them isn't
     * plain or two are the same.
     */
    static ObjectLayout forLiteral(Object[] ids) {
        ObjectLayout result = EMPTY;
        for (int i = 0; i < ids.length && result != null; i++) {
            if (!(ids[i] instanceof String)
                    || ids[i].equals(NativeObject.PROTO_PROPERTY)
                    || ScriptRuntime.indexFromString((String) ids[i]) >= 0
                    || result.indexOf((String) ids[i]) >= 0) {
                return null;
            }
            result = result.with((String) ids[i], true);
        }
        return result;
    }

    /** Returns the index of a property, or -1. */
    int indexOf(String name) {
        byte[] table = this.table;
        String[] names = this.names;
        int mask = table.length - 1;
        for (int slot = name.hashCode() & mask; ; slot = (slot + 1) & mask) {
            int index = (table[slot] & 0xff) - 1;
            if (index < 0) {
                return -1;
            }
            String other = names[index];
            if (other == name || other.equals(name)) {
                return index;
            }
        }
    }

    /**
     * Returns the layout with another property that this one doesn't have, or null if there are too
     * many. Constant names are part of the source code, which limits how many layouts they make.
     */
    ObjectLayout with(String name, boolean constant) {
        ObjectLayout result = find(name);
        if (result != null) {
            return result;
        }
        int size = names.length;
        if (size >= (constant ? MAX_SIZE : MAX_DYNAMIC_SIZE)
                || !constant && next.length >= MAX_DYNAMIC_NEXT) {
            return null;
        }
        synchronized (this) {
            result = find(name);
            if (result == null) {
                String[] newNames = Arrays.copyOf(names, size + 1);
                newNames[size] = name;
                result = new ObjectLayout(newNames);
                ObjectLayout[] newNext = Arrays.copyOf(next, next.length + 1);
                newNext[next.length] = result;
                next = newNext;
            }
        }
        return result;
    }

    private ObjectLayout find(String name) {
        int index = names.length;
        for (ObjectLayout layout : next) {
            if (layout.names[index].equals(name)) {
                return layout;
            }
        }
        return null;
    }
}
