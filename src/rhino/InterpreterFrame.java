/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

/**
 * An active script or function call of either interpreter: an {@link ACallFrame} running bytecode or
 * a {@link TreeFrame} running a tree. They are linked through {@link Context#lastInterpreterFrame}.
 */
public abstract class InterpreterFrame {
    /** Returns the descriptor of the running script or function. */
    abstract JSDescriptor<?> frameDescriptor();

    /** Returns the line being executed, or -1. */
    abstract int currentLine();

    /**
     * Returns the innermost frame that was active when this one was entered. Bytecode frames that
     * share an interpreter loop skip to the caller of the loop.
     */
    abstract InterpreterFrame previousFrame();
}
