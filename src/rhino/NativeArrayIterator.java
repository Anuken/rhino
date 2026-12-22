/* -*- Mode: java; tab-width: 8; indent-tabs-mode: nil; c-basic-offset: 4 -*-
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import rhino.typedarrays.NativeTypedArrayView;

public final class NativeArrayIterator extends ES6Iterator {
    public enum ARRAY_ITERATOR_TYPE {
        ENTRIES,
        KEYS,
        VALUES
    }

    private static final String ITERATOR_TAG = "ArrayIterator";

    private static final ClassDescriptor DESCRIPTOR =
            ES6Iterator.makeDescriptor(ITERATOR_TAG, "Array Iterator");

    /** The descriptor of %ArrayIteratorPrototype%.next. */
    static final JSDescriptor<JSFunction> NEXT_DESCRIPTOR =
            DESCRIPTOR.findCtorDesc(ES6Iterator.NEXT_METHOD);

    private ARRAY_ITERATOR_TYPE type;

    /** The slots that decide how arrays with a prototype are iterated, while they are normal. */
    static final class Defaults {
        final Scriptable prototype;
        final Slot<?> iterator, next;
        final Object iteratorFunction, nextFunction;
        final int version;

        Defaults(Scriptable prototype, Slot<?> iterator, Slot<?> next, int version) {
            this.prototype = prototype;
            this.iterator = iterator;
            this.next = next;
            iteratorFunction = iterator.stored();
            nextFunction = next.stored();
            this.version = version;
        }

        boolean isValid(NativeArray array) {
            return version == SlotMapOwner.bindingsVersion
                    && prototype == array.prototypeObject
                    && iterator.stored() == iteratorFunction
                    && next.stored() == nextFunction;
        }
    }

    /** Returns %ArrayIteratorPrototype% of the realm of a scope. */
    static Object getPrototype(VarScope scope) {
        return ScriptableObject.getTopScopeValue(scope, ITERATOR_TAG);
    }

    /** Returns whether iterating a value would call the built-in iterator of an array. */
    static boolean isDefaultFor(Object value, VarScope scope) {
        if (!(value instanceof NativeArray)) {
            return false;
        }
        NativeArray array = (NativeArray) value;
        TopLevel top = ScriptableObject.getTopLevelScope(scope);
        if (array.hasOnlyElements()) {
            Defaults defaults = top.arrayIteration;
            if (defaults != null && defaults.isValid(array)) {
                return true;
            }
        }
        Object iteratorFn = ScriptableObject.getProperty(array, SymbolKey.ITERATOR);
        if (!(iteratorFn instanceof JSFunction)
                || ((JSFunction) iteratorFn).getDescriptor() != NativeArray.VALUES_DESCRIPTOR) {
            return false;
        }
        Object proto = top.getAssociatedValue(ITERATOR_TAG);
        if (!(proto instanceof ScriptableObject)) {
            return false;
        }
        Object nextFn = ScriptableObject.getProperty((Scriptable) proto, NEXT_METHOD);
        if (!(nextFn instanceof JSFunction)
                || ((JSFunction) nextFn).getDescriptor() != NEXT_DESCRIPTOR) {
            return false;
        }
        if (array.prototypeObject instanceof NativeArray) {
            Slot<?> iterator = ((NativeArray) array.prototypeObject).watch(SymbolKey.ITERATOR);
            Slot<?> next = ((ScriptableObject) proto).watch(NEXT_METHOD);
            if (iterator != null && next != null) {
                top.arrayIteration =
                        new Defaults(
                                array.prototypeObject,
                                iterator,
                                next,
                                SlotMapOwner.bindingsVersion);
            }
        }
        return true;
    }

    static void init(Context cx, VarScope scope, boolean sealed) {
        ES6Iterator.initialize(
                DESCRIPTOR, cx, (TopLevel) scope, new NativeArrayIterator(), sealed, ITERATOR_TAG);
    }

    /** Only for constructing the prototype object. */
    private NativeArrayIterator() {
        super();
    }

    public NativeArrayIterator(VarScope scope, Object arrayLike, ARRAY_ITERATOR_TYPE type) {
        super(scope, ITERATOR_TAG);
        this.index = 0;
        this.arrayLike = (Scriptable) arrayLike;
        this.type = type;
    }

    @Override
    public String getClassName() {
        return "Array Iterator";
    }

    @Override
    protected boolean isDone(Context cx, VarScope scope) {
        if (arrayLike instanceof NativeTypedArrayView) {
            NativeTypedArrayView<?> typedArray = (NativeTypedArrayView<?>) arrayLike;
            if (typedArray.isTypedArrayOutOfBounds()) {
                throw ScriptRuntime.typeErrorById("msg.typed.array.out.of.bounds");
            }
        }
        return index >= NativeArray.getLengthProperty(cx, arrayLike);
    }

    @Override
    protected Object nextValue(Context cx, VarScope scope) {
        if (type == ARRAY_ITERATOR_TYPE.KEYS) {
            return Integer.valueOf(index++);
        }

        // A hole reads through to the prototype chain
        Object value = ScriptableObject.getProperty(arrayLike, index);
        if (value == Scriptable.NOT_FOUND) {
            value = Undefined.instance;
        }

        if (type == ARRAY_ITERATOR_TYPE.ENTRIES) {
            value = cx.newArray(scope, new Object[] {Integer.valueOf(index), value});
        }

        index++;
        return value;
    }

    @Override
    protected String getTag() {
        return ITERATOR_TAG;
    }

    private Scriptable arrayLike;
    private int index;
}
