/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;

/**
 * The properties of an extensible script object without special behavior, stored in an array. Slots
 * are only created for code that asks for them, and hold the value from then on. Anything but
 * plain properties with a name replaces this map.
 */
final class ObjectSlotMap implements SlotMap<Scriptable> {
    private static final Object NUMBER = TreeNode.NUMBER;

    ObjectLayout layout;
    // NUMBER for a value in nums, or a StandardSlot if there is a slot
    private Object[] values;
    private double[] nums;

    ObjectSlotMap(int capacity) {
        this(ObjectLayout.EMPTY, new Object[capacity]);
    }

    /** The array of values becomes part of this map. */
    ObjectSlotMap(ObjectLayout layout, Object[] values) {
        this.layout = layout;
        this.values = values;
    }

    /** Returns the value of a property, or NOT_FOUND. */
    Object get(String name) {
        int index = layout.indexOf(name);
        return index < 0 ? Scriptable.NOT_FOUND : get(index);
    }

    /** Returns the value of a property. */
    Object get(int index) {
        Object value = values[index];
        if (value == NUMBER) {
            return ScriptRuntime.wrapNumber(nums[index]);
        }
        return value instanceof StandardSlot ? ((StandardSlot<?>) value).stored() : value;
    }

    /** Returns the value of a property, or NOT_FOUND if it's a primitive number or in a slot. */
    Object getStored(int index) {
        Object value = values[index];
        return value == NUMBER || value instanceof StandardSlot ? Scriptable.NOT_FOUND : value;
    }

    /** Returns the value of a property like {@link TreeNode#eval}. The frame may be null. */
    Object read(TreeFrame f, int index) {
        Object value = values[index];
        if (value == NUMBER) {
            if (f != null) {
                f.num = nums[index];
            }
            return value;
        }
        return value instanceof StandardSlot ? ((StandardSlot<?>) value).read(f) : value;
    }

    /** Sets a property to a result of {@link TreeNode#eval}. Returns false if it is read-only. */
    boolean write(int index, Object value, double num) {
        Object old = values[index];
        if (old instanceof StandardSlot) {
            StandardSlot<?> slot = (StandardSlot<?>) old;
            if ((slot.getAttributes() & ScriptableObject.READONLY) != 0) {
                return false;
            }
            slot.store(value, num);
            return true;
        }
        store(index, value, num);
        return true;
    }

    /** Stores the value of a property that has no slot. */
    void store(int index, Object value, double num) {
        if (value == NUMBER) {
            double[] nums = this.nums;
            if (nums == null || index >= nums.length) {
                nums =
                        this.nums =
                                nums == null
                                        ? new double[values.length]
                                        : Arrays.copyOf(nums, values.length);
            }
            nums[index] = num;
        }
        values[index] = value;
    }

    /** Adds a property, where the next layout is the one with it. */
    void append(SlotMapOwner<Scriptable> owner, ObjectLayout next, Object value, double num) {
        owner.slotsChanged();
        int index = layout.names.length;
        if (index >= values.length) {
            values = Arrays.copyOf(values, Math.max(4, index * 2));
        }
        layout = next;
        store(index, value, num);
    }

    /** Sets or adds a property. Returns false if this takes more than storing the value. */
    boolean put(SlotMapOwner<Scriptable> owner, String name, Object value) {
        int index = layout.indexOf(name);
        if (index >= 0) {
            return write(index, value, 0);
        }
        ObjectLayout next = layout.with(name, false);
        if (next == null) {
            return false;
        }
        append(owner, next, value, 0);
        return true;
    }

    /** Adds a property of a class. Returns false if this takes more than storing the value. */
    boolean define(SlotMapOwner<Scriptable> owner, String name, Object value) {
        if (layout.indexOf(name) >= 0 || ScriptRuntime.indexFromString(name) >= 0) {
            return false;
        }
        ObjectLayout next = layout.with(name, true);
        if (next == null) {
            return false;
        }
        append(owner, next, value, 0);
        return true;
    }

    /** Returns the names of the properties. */
    Object[] getNames(boolean getNonEnumerable) {
        String[] names = layout.names;
        Object[] result = new Object[names.length];
        int count = 0;
        for (int i = 0; i < names.length; i++) {
            Object value = values[i];
            if (getNonEnumerable
                    || !(value instanceof StandardSlot)
                    || (((StandardSlot<?>) value).getAttributes() & ScriptableObject.DONTENUM)
                            == 0) {
                result[count++] = names[i];
            }
        }
        return count == result.length ? result : Arrays.copyOf(result, count);
    }

    private Slot<Scriptable> slot(int index) {
        Object value = values[index];
        if (value instanceof StandardSlot) {
            @SuppressWarnings("unchecked")
            var slot = (Slot<Scriptable>) value;
            return slot;
        }
        var slot = new StandardSlot<Scriptable>(layout.names[index], 0, ScriptableObject.EMPTY);
        slot.store(value, value == NUMBER ? nums[index] : 0);
        values[index] = slot;
        return slot;
    }

    /** Gives the object a map that can hold any property. */
    SlotMap<Scriptable> replace(SlotMapOwner<Scriptable> owner) {
        int size = layout.names.length;
        var map = new EmbeddedSlotMap<Scriptable>(size * 4 / 3 + 2);
        for (int i = 0; i < size; i++) {
            map.add(owner, slot(i));
        }
        owner.setMap(map);
        return map;
    }

    private int indexOf(Object key) {
        return key instanceof String ? layout.indexOf((String) key) : -1;
    }

    @Override
    public int size() {
        return layout.names.length;
    }

    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    @Override
    public Slot<Scriptable> query(Object key, int index) {
        int i = indexOf(key);
        return i < 0 ? null : slot(i);
    }

    @Override
    public Slot<Scriptable> modify(
            SlotMapOwner<Scriptable> owner, Object key, int index, int attributes) {
        int i = indexOf(key);
        return i < 0 ? replace(owner).modify(owner, key, index, attributes) : slot(i);
    }

    @Override
    public <S extends Slot<Scriptable>> S compute(
            SlotMapOwner<Scriptable> owner,
            CompoundOperationMap<Scriptable> compoundOp,
            Object key,
            int index,
            SlotComputer<S, Scriptable> c) {
        return replace(owner).compute(owner, compoundOp, key, index, c);
    }

    @Override
    public void add(SlotMapOwner<Scriptable> owner, Slot<Scriptable> newSlot) {
        replace(owner).add(owner, newSlot);
    }

    @Override
    public Iterator<Slot<Scriptable>> iterator() {
        int size = size();
        var slots = new ArrayList<Slot<Scriptable>>(size);
        for (int i = 0; i < size; i++) {
            slots.add(slot(i));
        }
        return slots.iterator();
    }
}
