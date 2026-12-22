/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.ArrayList;
import java.util.List;

/**
 * The interpreted calls that were active when an exception was created. They are grouped like on
 * the Java stack: each call run by a tree has its own Java method call, while bytecode calls made
 * from bytecode share one. This is the innermost group.
 */
final class InterpreterStack {
    /** The Java methods that are on the stack once for each group. */
    private static final String BYTECODE_METHOD = "rhino.Interpreter.interpretLoop",
            TREE_METHOD = "rhino.TreeFunction.invoke";

    /** The next group on the stack, or null. */
    InterpreterStack next;

    // null for a tree
    private final ACallFrame<?, ?> frame;
    private final JSDescriptor<?> descriptor;
    private final int line;

    private InterpreterStack(InterpreterFrame frame) {
        // other frames have already been reused when the stack is read
        this.frame = frame instanceof ACallFrame ? (ACallFrame<?, ?>) frame : null;
        descriptor = frame.frameDescriptor();
        line = frame.currentLine();
    }

    /** Returns the stack of a running frame, or null for null. */
    static InterpreterStack capture(InterpreterFrame frame) {
        InterpreterStack first = null, last = null;
        for (; frame != null; frame = frame.previousFrame()) {
            InterpreterStack group = new InterpreterStack(frame);
            if (last == null) {
                first = group;
            } else {
                last.next = group;
            }
            last = group;
        }
        return first;
    }

    /** Returns the start of the line that a Java stack trace has for this group. */
    String javaMethod() {
        return frame == null ? TREE_METHOD : BYTECODE_METHOD;
    }

    /** Returns the calls of this group, innermost first. */
    ScriptStackElement[] elements() {
        List<ScriptStackElement> elements = new ArrayList<>();
        elements.add(element(descriptor, line));
        if (frame != null) {
            ACallFrame<?, ?> callee = frame;
            for (ACallFrame<?, ?> caller = frame.parentFrame;
                    caller != null;
                    caller = caller.parentFrame) {
                int pc = callee.parentPC;
                int callLine = pc < 0 ? -1 : caller.compilerData.getLineNumberFromPc(pc, pc);
                elements.add(element(caller.descriptor, callLine));
                callee = caller;
            }
        }
        return elements.toArray(new ScriptStackElement[0]);
    }

    private static ScriptStackElement element(JSDescriptor<?> descriptor, int line) {
        String name = descriptor.getName();
        return new ScriptStackElement(
                descriptor.getSourceName(), name == null || name.isEmpty() ? null : name, line);
    }
}
