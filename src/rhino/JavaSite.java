/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package rhino;

/**
 * Remembers what the name in a property access or method call means for the Java objects seen so
 * far. This object can change at any time if other threads run the same code.
 */
final class JavaSite {
    private static final Plain NO_PLAIN = new Plain(null, null);
    private static final int MAX_ENTRIES = 6;

    // on iOS, reading fields of other classes checks if they're initialized
    private static final Object JAVA = TreeNode.JAVA;

    private final String name;
    private final boolean call;
    Plain plain = NO_PLAIN;
    // the last class of objects that aren't Java objects
    private Class<?> scriptClass;
    Entry first;
    private int entries;

    /** If call is true, the members are what a method call uses, which prefers methods to fields. */
    JavaSite(String name, boolean call) {
        this.name = name;
        this.call = call;
    }

    /** The last class of objects without wrappers. */
    static final class Plain {
        final PlainClass type;
        final JavaMember member;

        Plain(PlainClass type, JavaMember member) {
            this.type = type;
            this.member = member;
        }
    }

    static final class Entry {
        final JavaMembers members;
        final Class<?> wrapperClass;
        final JavaMember member;
        final Entry next;

        Entry(JavaMembers members, Class<?> wrapperClass, JavaMember member, Entry next) {
            this.members = members;
            this.wrapperClass = wrapperClass;
            this.member = member;
            this.next = next;
        }
    }

    /**
     * Returns the member of a result of {@link TreeNode#evalJava}, whose object is then in the
     * frame, or null if only the general code can handle the object. Hot callers check {@link
     * #plain} and {@link #first} themselves, and skip this for script objects.
     */
    JavaMember find(TreeFrame f, Object object) {
        if (object == null) {
            return null;
        } else if (object == JAVA) {
            f.javaObject = f.java;
            f.javaWrapper = null;
            Plain plain = this.plain;
            if (plain.type == f.javaClass) {
                return plain.member;
            }
            return search(f, object);
        }
        Entry entry = first;
        if (entry == null) {
            if (scriptClass == object.getClass()) {
                return null;
            }
        } else if (entry.wrapperClass == object.getClass()) {
            NativeJavaObject wrapper = (NativeJavaObject) object;
            if (entry.members == wrapper.members) {
                f.javaObject = wrapper.javaObject;
                f.javaWrapper = wrapper;
                return entry.member;
            }
        }
        return search(f, object);
    }

    private JavaMember search(TreeFrame f, Object object) {
        if (object != JAVA) {
            if (!(object instanceof NativeJavaObject)) {
                scriptClass = object.getClass();
                return null;
            }
            NativeJavaObject wrapper = (NativeJavaObject) object;
            f.javaObject = wrapper.javaObject;
            f.javaWrapper = wrapper;
            return search(f, wrapper.members, wrapper.getClass());
        }
        PlainClass type = f.javaClass;
        if (type.componentType != null) {
            return null;
        }
        JavaMember member = search(f, type.members, NativeJavaObject.class);
        if (member != null) {
            plain = new Plain(type, member);
        }
        return member;
    }

    private JavaMember search(TreeFrame f, JavaMembers members, Class<?> wrapperClass) {
        for (Entry e = first; e != null; e = e.next) {
            if (e.members == members && e.wrapperClass == wrapperClass) {
                return e.member;
            }
        }
        return resolve(f, members, wrapperClass);
    }

    private JavaMember resolve(TreeFrame f, JavaMembers members, Class<?> wrapperClass) {
        NativeJavaObject wrapper = f.javaWrapper;
        if (wrapper != null && wrapper.javaObject == null) {
            return null;
        }
        JavaMember member =
                wrapper == null ? members.resolve(name, false, call) : wrapper.resolve(name, call);
        if (member == null) {
            return null;
        }
        if (entries < MAX_ENTRIES) {
            entries++;
            first = new Entry(members, wrapperClass, member, first);
        }
        return member;
    }
}
