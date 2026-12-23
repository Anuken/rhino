/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.ArrayList;
import java.util.Iterator;

/**
 * The variables of a function call or block, stored in an array. Slots are only created for code
 * that asks for them, and hold the value from then on. Adding other variables or removing any
 * replaces this map.
 */
final class ScopeSlotMap implements SlotMap<VarScope> {
    private static final Object NUMBER = UniqueTag.DOUBLE_MARK, ABSENT = ScopeLayout.ABSENT;

    final ScopeLayout layout;
    // NUMBER for a value in nums, or a StandardSlot if there is a slot
    private final Object[] values;
    private double[] nums;

    ScopeSlotMap(ScopeLayout layout) {
        this(layout, layout.initialValues.clone());
    }

    /** The array of values becomes part of this map. */
    ScopeSlotMap(ScopeLayout layout, Object[] values) {
        this.layout = layout;
        this.values = values;
    }

    /** Returns whether scopes can use this. */
    static boolean isSupported(Context cx) {
        return cx.getLanguageVersion() >= Context.VERSION_ES6 && !cx.useThreadSafeObjects();
    }

    /** Returns the value of a variable, or NOT_FOUND. */
    Object get(String name) {
        int index = layout.indexOf(name);
        return index < 0 ? Scriptable.NOT_FOUND : get(index);
    }

    /** Returns the value of a variable, or NOT_FOUND. */
    Object get(int index) {
        Object value = values[index];
        if (value == NUMBER) {
            double[] nums = this.nums;
            return ScriptRuntime.wrapNumber(nums == null ? 0 : nums[index]);
        }
        return value instanceof StandardSlot ? ((StandardSlot<?>) value).stored() : value;
    }

    /** Returns the value of a variable like {@link TreeNode#eval}, or NOT_FOUND. */
    Object read(TreeFrame f, int index) {
        Object value = values[index];
        if (value == NUMBER) {
            double[] nums = this.nums;
            f.num = nums == null ? 0 : nums[index];
            return value;
        }
        return value instanceof StandardSlot ? ((StandardSlot<?>) value).stored() : value;
    }

    /**
     * Sets a variable to a value, which is in num if it is {@link TreeNode#NUMBER}. Returns false
     * if this takes more than storing the value.
     */
    boolean write(int index, Object value, double num) {
        Object old = values[index];
        if ((layout.attributes[index] & ScriptableObject.READONLY) != 0
                || old == ABSENT
                || old instanceof StandardSlot) {
            return false;
        }
        store(index, value, num);
        return true;
    }

    /** Sets a constant. Returns false if this takes more than storing the value. */
    boolean initialize(int index, Object value, double num) {
        if (layout.attributes[index] != ScriptableObject.CONST
                || values[index] != UniqueTag.UNINITIALIZED) {
            return false;
        }
        store(index, value, num);
        return true;
    }

    private void store(int index, Object value, double num) {
        if (value == NUMBER) {
            double[] nums = this.nums;
            if (nums == null) {
                nums = this.nums = new double[values.length];
            }
            nums[index] = num;
        }
        values[index] = value;
    }

    boolean has(String name) {
        int index = layout.indexOf(name);
        return index >= 0 && values[index] != ABSENT;
    }

    /** Sets a variable. Returns false if this takes more than storing the value. */
    boolean put(String name, Object value) {
        int index = layout.indexOf(name);
        return index >= 0 && write(index, value, 0);
    }

    /** Declares a variable. Returns false if this takes more than storing the value. */
    boolean define(String name, Object value, int attributes) {
        int index = layout.indexOf(name);
        if (index < 0
                || layout.attributes[index] != attributes
                || (attributes & ScriptableObject.READONLY) != 0
                || values[index] instanceof StandardSlot) {
            return false;
        }
        values[index] = value;
        return true;
    }

    private Slot<VarScope> slot(int index) {
        Object value = values[index];
        if (value == ABSENT) {
            return null;
        }
        if (value instanceof StandardSlot) {
            @SuppressWarnings("unchecked")
            var slot = (Slot<VarScope>) value;
            return slot;
        }
        int attributes = layout.attributes[index];
        if (value != UniqueTag.UNINITIALIZED) {
            attributes &= ~ScriptableObject.UNINITIALIZED_CONST;
        }
        return createSlot(index, attributes, get(index));
    }

    private Slot<VarScope> createSlot(int index, int attributes, Object value) {
        var slot = new StandardSlot<VarScope>(layout.names[index], 0, attributes);
        slot.store(value);
        values[index] = slot;
        return slot;
    }

    private SlotMap<VarScope> replace(SlotMapOwner<VarScope> owner) {
        var map = new EmbeddedSlotMap<VarScope>(values.length + 1);
        for (Slot<VarScope> slot : this) {
            map.add(owner, slot);
        }
        owner.setMap(map);
        return map;
    }

    private int indexOf(Object key) {
        return key instanceof String ? layout.indexOf((String) key) : -1;
    }

    @Override
    public int size() {
        int size = 0;
        for (Slot<VarScope> slot : this) {
            size++;
        }
        return size;
    }

    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    @Override
    public Slot<VarScope> query(Object key, int index) {
        int i = indexOf(key);
        return i < 0 ? null : slot(i);
    }

    @Override
    public Slot<VarScope> modify(
            SlotMapOwner<VarScope> owner, Object key, int index, int attributes) {
        int i = indexOf(key);
        if (i < 0) {
            return replace(owner).modify(owner, key, index, attributes);
        }
        Slot<VarScope> slot = slot(i);
        return slot != null ? slot : createSlot(i, attributes, null);
    }

    @Override
    public <S extends Slot<VarScope>> S compute(
            SlotMapOwner<VarScope> owner,
            CompoundOperationMap<VarScope> compoundOp,
            Object key,
            int index,
            SlotComputer<S, VarScope> c) {
        return replace(owner).compute(owner, compoundOp, key, index, c);
    }

    @Override
    public void add(SlotMapOwner<VarScope> owner, Slot<VarScope> newSlot) {
        replace(owner).add(owner, newSlot);
    }

    @Override
    public Iterator<Slot<VarScope>> iterator() {
        var slots = new ArrayList<Slot<VarScope>>(values.length);
        for (int i = 0; i < values.length; i++) {
            // skips repeated names
            Slot<VarScope> slot = layout.indexOf(layout.names[i]) == i ? slot(i) : null;
            if (slot != null) {
                slots.add(slot);
            }
        }
        return slots.iterator();
    }

    @Override
    public SlotMap<VarScope> copyMap() {
        var copy = new ScopeSlotMap(layout, values.clone());
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof StandardSlot) {
                copy.values[i] = ((StandardSlot<?>) values[i]).copySlot();
            }
        }
        if (nums != null) {
            copy.nums = nums.clone();
        }
        return copy;
    }
}
