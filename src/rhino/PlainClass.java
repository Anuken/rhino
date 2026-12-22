/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package rhino;

import java.lang.reflect.Member;
import rhino.lc.type.TypeInfo;

/**
 * A class of Java objects for which a {@link WrapFactory} creates wrappers that do nothing special,
 * so that scripts can use the objects without creating the wrappers.
 */
final class PlainClass {
    private static final int MAX_KNOWN = 8;

    final Class<?> cl;
    final WrapFactory factory;
    final JavaMembers members;

    /** The static type of the wrappers. */
    final TypeInfo type;

    /** The type the factory got. */
    final TypeInfo declaredType;

    /** The type of the elements if this is an array class, or null. */
    final TypeInfo componentType;

    /** Another class of objects that the same code used before, or null. */
    final PlainClass next;

    private final int known;

    PlainClass(WrapFactory factory, NativeJavaObject wrapper, TypeInfo declaredType) {
        this(factory, wrapper, declaredType, null);
    }

    PlainClass(
            WrapFactory factory,
            NativeJavaObject wrapper,
            TypeInfo declaredType,
            PlainClass previous) {
        next = previous == null || previous.known == MAX_KNOWN ? null : previous;
        known = next == null ? 1 : next.known + 1;
        this.factory = factory;
        this.declaredType = declaredType;
        cl = wrapper.unwrap().getClass();
        members = wrapper.members;
        type = wrapper.staticType;
        componentType =
                wrapper instanceof NativeJavaArray
                        ? ((NativeJavaArray) wrapper).componentType
                        : null;
    }

    /** Returns whether a class can be plain if the factory created this wrapper for an object. */
    static boolean isPlain(Object wrapper, Object value) {
        if (wrapper == null) {
            return false;
        }
        if (wrapper.getClass() == NativeJavaArray.class) {
            NativeJavaArray array = (NativeJavaArray) wrapper;
            return array.array == value && array.prototype == null;
        }
        if (wrapper.getClass() != NativeJavaObject.class) {
            return false;
        }
        NativeJavaObject object = (NativeJavaObject) wrapper;
        return object.javaObject == value
                && object.prototype == null
                && !object.isAdapter
                && !(value instanceof Class)
                // the wrap factory may check each member, like each class
                && !(value instanceof Member)
                && !(value instanceof CharSequence)
                && !(value instanceof Number)
                && !(value instanceof Boolean)
                && !(value instanceof Character);
    }

    NativeJavaObject wrap(VarScope topLevel, Object value) {
        return componentType == null
                ? new NativeJavaObject(topLevel, value, type, members)
                : new NativeJavaArray(topLevel, value, type, members);
    }
}
