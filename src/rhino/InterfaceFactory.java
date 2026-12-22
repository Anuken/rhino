/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// API class

package rhino;

/**
 * Implements common interfaces for script functions with ordinary classes or lambdas, because a
 * {@link java.lang.reflect.Proxy} is slow to call, especially on iOS. Set {@link
 * InterfaceAdapter#factory} to use one.
 */
public interface InterfaceFactory {
    /**
     * Returns an object that calls a function in every abstract method of an interface, or null to
     * use a proxy. For example, <code>type == Runnable.class ? (Runnable) function::run : null
     * </code>.
     */
    Object create(Class<?> type, ScriptCallback function);
}
