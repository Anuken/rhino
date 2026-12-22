/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package rhino;

/**
 * Remembers what the name in a property access or method call means for the Java objects seen so
 * far. This object can change at any time if other threads run the same code.
 */
final class JavaSite {
    private static final int MAX_ENTRIES = 6;

    private final String name;
    private final boolean call;
    private Entry first;
    private int entries;

    /** If call is true, the members are what a method call uses, which prefers methods to fields. */
    JavaSite(String name, boolean call) {
        this.name = name;
        this.call = call;
    }

    private static final class Entry {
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
     * frame, or null if only the general code can handle the object.
     */
    JavaMember find(TreeFrame f, Object object) {
        JavaMembers members;
        Class<?> wrapperClass;
        if (object == TreeNode.JAVA) {
            members = f.javaClass.members;
            wrapperClass = NativeJavaObject.class;
            f.javaObject = f.java;
            f.javaWrapper = null;
        } else if (object instanceof NativeJavaObject) {
            NativeJavaObject wrapper = (NativeJavaObject) object;
            members = wrapper.members;
            wrapperClass = wrapper.getClass();
            f.javaObject = wrapper.javaObject;
            f.javaWrapper = wrapper;
        } else {
            return null;
        }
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
