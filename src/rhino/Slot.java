package rhino;

import rhino.ScriptableObject.DescriptorInfo;

/**
 * A Slot is the base class for all properties stored in the ScriptableObject class. There are a
 * number of different types of slots. This base class represents an "ordinary" property such as a
 * primitive type or another object. Separate classes are used to represent properties that have
 * various types of getter and setter methods.
 */
public abstract class Slot<T extends PropHolder<T>> {
    // TreeNode.NUMBER if the value is a number, which isn't an object until something needs it
    private Object value;
    private double number;
    Slot<T> next; // next in hash table bucket
    Slot<T> orderedNext; // next in linked list

    Slot() {}

    /** Returns the value in this slot, without calling getters. */
    final Object stored() {
        Object value = this.value;
        return value == TreeNode.NUMBER ? ScriptRuntime.wrapNumber(number) : value;
    }

    /** Returns the value in this slot, or NOT_FOUND if it's a primitive number. */
    final Object getStored() {
        Object value = this.value;
        return value == TreeNode.NUMBER ? Scriptable.NOT_FOUND : value;
    }

    /** Like {@link #stored}, but returns the value like {@link TreeNode#eval}. */
    final Object read(TreeFrame f) {
        Object value = this.value;
        if (value == TreeNode.NUMBER && f != null) {
            f.num = number;
        }
        return value;
    }

    /** Changes the value in this slot, without calling setters. */
    final void store(Object value) {
        this.value = value;
    }

    /** Stores a result of {@link TreeNode#eval}. */
    final void store(Object value, double num) {
        number = num;
        this.value = value;
    }

    abstract Slot<T> copySlot();

    /**
     * Return true if this is a base-class "Slot". Sadly too much code breaks if we try to do this
     * any other way.
     */
    boolean isValueSlot() {
        return true;
    }

    /**
     * Return true if this is a "setter slot" which, which we need to know for some legacy support.
     */
    boolean isSetterSlot() {
        return false;
    }

    protected Slot(Slot<T> oldSlot) {
        value = oldSlot.value;
        number = oldSlot.number;
        next = oldSlot.next;
        orderedNext = oldSlot.orderedNext;
    }

    public final boolean setValue(Object value, T owner, T start) {
        return setValue(value, owner, start, Context.isCurrentContextStrict());
    }

    public abstract boolean setValue(Object value, T owner, T start, boolean isThrow);

    public Object getValue(T start) {
        return stored();
    }

    abstract int getAttributes();

    abstract void setAttributes(int value);

    DescriptorInfo getPropertyDescriptor(Context cx, T scope) {
        return ScriptableObject.buildDataDescriptor(stored(), getAttributes());
    }

    protected abstract void throwNoSetterException(T start, Object newValue);

    /**
     * Return a JavaScript function that represents the "setter". This is used by some legacy
     * functionality. Return null if there is no setter.
     */
    Function getSetterFunction(String name, T scope) {
        return null;
    }

    /** Same for the "getter." */
    Function getGetterFunction(String name, T scope) {
        return null;
    }

    /**
     * Compare the JavaScript function that represents the "setter" to the provided Object. We do
     * this to avoid generating a new function object when it might not be required. Specifically,
     * if we have a cached funciion object that has not yet been generated then we don't have to
     * generate it because it cannot be the same as the provided function.
     */
    boolean isSameSetterFunction(Object function) {
        return false;
    }

    /** Same for the "getter" function. */
    boolean isSameGetterFunction(Object function) {
        return false;
    }

    public abstract boolean keyMatches(Object key, int indexOrHash);

    public abstract Object getKey();

    public abstract Object getName();

    public abstract int getIndexOrHash();
}
