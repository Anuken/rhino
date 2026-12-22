/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package rhino;

import rhino.lc.type.TypeInfo;

/**
 * A class of Java objects for which a {@link WrapFactory} creates wrappers that do nothing special,
 * so that scripts can use the objects without creating the wrappers.
 */
final class PlainClass {
    final Class<?> cl;
    final WrapFactory factory;
    final JavaMembers members;

    /** The static type of the wrappers. */
    final TypeInfo type;

    /** The type the factory got. */
    final TypeInfo declaredType;

    PlainClass(WrapFactory factory, NativeJavaObject wrapper, TypeInfo declaredType) {
        this.factory = factory;
        this.declaredType = declaredType;
        cl = wrapper.javaObject.getClass();
        members = wrapper.members;
        type = wrapper.staticType;
    }

    /** Returns whether a class can be plain if the factory created this wrapper for an object. */
    static boolean isPlain(Object wrapper, Object value) {
        if (wrapper == null || wrapper.getClass() != NativeJavaObject.class) {
            return false;
        }
        NativeJavaObject object = (NativeJavaObject) wrapper;
        return object.javaObject == value
                && object.prototype == null
                && !object.isAdapter
                && !(value instanceof Class)
                && !(value instanceof CharSequence)
                && !(value instanceof Number)
                && !(value instanceof Boolean)
                && !(value instanceof Character);
    }

    NativeJavaObject wrap(VarScope topLevel, Object value) {
        return new NativeJavaObject(topLevel, value, type, members);
    }
}
