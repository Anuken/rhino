/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

/** Gets or sets a named property in one place of a script, and remembers where it was last. */
final class PropertySite {
    // after this many different results, objects here are too different to remember more
    private static final int MAX_MISSES = 32;

    // stands for objects without properties, or arrays that only have a length
    private static final ObjectLayout NONE = ObjectLayout.EMPTY.with("length", true);

    private final String name;
    private final boolean isLength, callsGetters;
    // immutable, as other threads can run the same code
    private Entry entry = new Entry(null, 0, 0);
    private Holder holder = new Holder(null, null, 0, 0);
    private Addition addition = new Addition(null, null, null, 0, 0);

    /** Where the property is in objects with a layout. */
    private static final class Entry {
        final ObjectLayout layout;
        // -1 if the property is in the slot for objects with this prototype, or missing without one
        final int index;
        final int misses;
        final Scriptable prototype;
        final Slot<?> slot;
        // the slot instead if it has a getter
        final AccessorSlot accessor;
        final int version;

        Entry(ObjectLayout layout, int index, int misses) {
            this(layout, index, null, null, null, 0, misses);
        }

        Entry(
                ObjectLayout layout,
                int index,
                Scriptable prototype,
                Slot<?> slot,
                AccessorSlot accessor,
                int version,
                int misses) {
            this.layout = layout;
            this.index = index;
            this.prototype = prototype;
            this.slot = slot;
            this.accessor = accessor;
            this.version = version;
            this.misses = misses;
        }
    }

    /** The layout that objects get by adding the property, unless a prototype has it. */
    private static final class Addition {
        final ObjectLayout from, to;
        final Scriptable prototype;
        final int version;
        final int misses;

        Addition(
                ObjectLayout from, ObjectLayout to, Scriptable prototype, int version, int misses) {
            this.from = from;
            this.to = to;
            this.prototype = prototype;
            this.version = version;
            this.misses = misses;
        }
    }

    /** The slot of the property if it's in a function or a built-in object. */
    private static final class Holder {
        final ScriptableObject object;
        final Slot<?> slot;
        final int version;
        final int misses;

        Holder(ScriptableObject object, Slot<?> slot, int version, int misses) {
            this.object = object;
            this.slot = slot;
            this.version = version;
            this.misses = misses;
        }
    }

    PropertySite(String name) {
        this(name, true);
    }

    /** If callsGetters is false, {@link #get} fails for properties with getters. */
    PropertySite(String name, boolean callsGetters) {
        this.name = name;
        this.callsGetters = callsGetters;
        isLength = name.equals("length");
    }

    /** Like {@link ScriptableObject#getPlainProperty}, but may return undefined if it's missing. */
    Object get(TreeFrame f, ScriptableObject object) {
        ObjectSlotMap map = object.objectMap;
        if (map != null) {
            Entry entry = this.entry;
            if (entry.layout == map.layout && entry.index >= 0) {
                return map.read(f, entry.index);
            }
        }
        return search(f, object);
    }

    private Object search(TreeFrame f, ScriptableObject object) {
        SlotMap<Scriptable> slots = object.slotMap;
        ObjectSlotMap map = null;
        ObjectLayout layout;
        if (slots instanceof ObjectSlotMap) {
            map = (ObjectSlotMap) slots;
            layout = map.layout;
        } else if (!isLength
                && (slots == null
                        ? object.getClass() == NativeArray.class
                        : slots == SlotMapOwner.EMPTY_SLOT_MAP && object.hasPlainProperties())) {
            layout = NONE;
        } else {
            Holder holder = this.holder;
            return holder.object == object && holder.version == SlotMapOwner.bindingsVersion
                    ? holder.slot.read(f)
                    : findInHolder(f, object, holder.misses);
        }
        Entry entry = this.entry;
        if (entry.layout == layout) {
            if (entry.index >= 0) {
                return map.read(f, entry.index);
            } else if (entry.version == SlotMapOwner.bindingsVersion
                    && entry.prototype == object.prototypeObject) {
                Slot<?> slot = entry.slot;
                if (slot != null) {
                    return slot.read(f);
                }
                return entry.accessor == null
                        ? Undefined.instance
                        : callGetter(f, entry.accessor, object);
            }
        }
        int index = layout.indexOf(name);
        if (index >= 0) {
            if (entry.misses < MAX_MISSES) {
                this.entry = new Entry(layout, index, entry.misses + 1);
            }
            return map.read(f, index);
        }
        if (entry.misses < MAX_MISSES) {
            Slot<?> slot = findInherited(object);
            AccessorSlot accessor = null;
            if (slot instanceof AccessorSlot) {
                accessor = (AccessorSlot) slot;
                slot = null;
            }
            if (slot != null
                    || accessor != null
                    || isAbsentFromPrototypes(object)
                            && !f.cx.hasFeature(Context.FEATURE_STRICT_MODE)) {
                this.entry =
                        new Entry(
                                layout,
                                -1,
                                object.prototypeObject,
                                slot,
                                accessor,
                                SlotMapOwner.bindingsVersion,
                                entry.misses + 1);
                return slot != null
                        ? slot.read(f)
                        : accessor != null
                                ? callGetter(f, accessor, object)
                                : Undefined.instance;
            }
        }
        return find(f, object);
    }

    private Object findInHolder(TreeFrame f, ScriptableObject object, int misses) {
        // properties of other objects are added and removed more often
        if (misses < MAX_MISSES
                && !(object instanceof NativeObject)
                && object.hasPlainProperties()) {
            Slot<?> slot = object.watch(name);
            if (slot != null && isPlain(slot)) {
                holder = new Holder(object, slot, SlotMapOwner.bindingsVersion, misses + 1);
            }
        }
        return find(f, object);
    }

    private static boolean isPlain(Slot<?> slot) {
        return slot.getClass() == StandardSlot.class
                || slot instanceof LazyLoadSlot && !(slot.stored() instanceof LazilyLoadedCtor);
    }

    private Object find(TreeFrame f, ScriptableObject object) {
        Object value = object.getPlainProperty(f, name);
        if (value == Scriptable.NOT_FOUND && callsGetters) {
            AccessorSlot accessor = findAccessor(object);
            if (accessor != null) {
                return callGetter(f, accessor, object);
            }
        }
        return value;
    }

    /** Returns the slot of the property if it has a getter or setter, or null. */
    private AccessorSlot findAccessor(ScriptableObject object) {
        while (object.hasPlainProperties()) {
            Slot<?> slot = object.getMap().query(name, 0);
            if (slot != null) {
                return slot.getClass() == AccessorSlot.class ? (AccessorSlot) slot : null;
            }
            Scriptable prototype = object.prototypeObject;
            if (!(prototype instanceof ScriptableObject)) {
                break;
            }
            object = (ScriptableObject) prototype;
        }
        return null;
    }

    /** Returns the result of a getter, or NOT_FOUND if it isn't a script function. */
    private static Object callGetter(TreeFrame f, AccessorSlot slot, ScriptableObject object) {
        if (slot.getter instanceof AccessorSlot.FunctionGetter) {
            Object getter = ((AccessorSlot.FunctionGetter) slot.getter).target;
            if (getter instanceof JSFunction) {
                return TreeCalls.invoke(f, (JSFunction) getter, object, ScriptRuntime.emptyArgs);
            }
        }
        return Scriptable.NOT_FOUND;
    }

    /** Calls the setter of the property, or returns false if it isn't a script function. */
    boolean callSetter(TreeFrame f, ScriptableObject object, Object value, double num) {
        AccessorSlot slot = findAccessor(object);
        if (slot != null && slot.setter instanceof AccessorSlot.FunctionSetter) {
            Object setter = ((AccessorSlot.FunctionSetter) slot.setter).target;
            if (setter instanceof JSFunction) {
                Object[] args = {TreeNode.box(value, num)};
                TreeCalls.invoke(f, (JSFunction) setter, object, args);
                return true;
            }
        }
        return false;
    }

    /** Returns the slot of a plain property of a prototype, or null. */
    private Slot<?> findInherited(ScriptableObject object) {
        Scriptable prototype = object.prototypeObject;
        while (prototype instanceof ScriptableObject
                && ((ScriptableObject) prototype).hasPlainProperties()) {
            Slot<?> slot = ((ScriptableObject) prototype).watch(name);
            if (slot != null) {
                return isPlain(slot) || callsGetters && slot.getClass() == AccessorSlot.class
                        ? slot
                        : null;
            }
            prototype = ((ScriptableObject) prototype).prototypeObject;
        }
        return null;
    }

    /**
     * Sets the property to a result of {@link TreeNode#eval} if that needs no code to run, or
     * otherwise returns false.
     */
    boolean set(ScriptableObject object, Object value, double num) {
        ObjectSlotMap map = object.objectMap;
        if (map != null) {
            Entry entry = this.entry;
            if (entry.layout == map.layout && entry.index >= 0) {
                return map.write(entry.index, value, num);
            }
        }
        return search(object, value, num);
    }

    private boolean search(ScriptableObject object, Object value, double num) {
        SlotMap<Scriptable> slots = object.slotMap;
        if (!(slots instanceof ObjectSlotMap)) {
            return object.setPlainProperty(name, value, num);
        }
        ObjectSlotMap map = (ObjectSlotMap) slots;
        ObjectLayout layout = map.layout;
        Entry entry = this.entry;
        if (entry.layout == layout && entry.index >= 0) {
            return map.write(entry.index, value, num);
        }
        Addition addition = this.addition;
        if (addition.from == layout
                && addition.prototype == object.prototypeObject
                && addition.version == SlotMapOwner.bindingsVersion) {
            map.append(object, addition.to, value, num);
            return true;
        }
        int index = layout.indexOf(name);
        if (index >= 0) {
            if (entry.misses < MAX_MISSES) {
                this.entry = new Entry(layout, index, entry.misses + 1);
            }
            return map.write(index, value, num);
        }
        if (!isAbsentFromPrototypes(object)) {
            return false;
        }
        ObjectLayout next = layout.with(name, true);
        if (next == null) {
            return false;
        }
        if (addition.misses < MAX_MISSES) {
            this.addition =
                    new Addition(
                            layout,
                            next,
                            object.prototypeObject,
                            SlotMapOwner.bindingsVersion,
                            addition.misses + 1);
        }
        map.append(object, next, value, num);
        return true;
    }

    private boolean isAbsentFromPrototypes(ScriptableObject object) {
        Scriptable prototype = object.prototypeObject;
        while (prototype != null) {
            if (!(prototype instanceof ScriptableObject)
                    || !((ScriptableObject) prototype).hasPlainProperties()
                    || ((ScriptableObject) prototype).watch(name) != null) {
                return false;
            }
            prototype = ((ScriptableObject) prototype).prototypeObject;
        }
        return true;
    }
}
