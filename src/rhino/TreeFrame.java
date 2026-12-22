/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.Arrays;

/**
 * The state of a call running a {@link TreeFunction}. Frames are reused: each owns the frame of the
 * calls it makes, so a call allocates nothing once its depth has been reached before. All variables
 * of an idle frame are undefined.
 */
final class TreeFrame extends InterpreterFrame {
    private static final int INITIAL_SIZE = 16;
    private static final Object[] NO_VALUES = {};
    private static final double[] NO_NUMS = {};
    private static final long[] NO_LONGS = {};

    final Context cx;

    /**
     * Parameters and variables, followed by temporaries. {@link TreeNode#NUMBER} stands for one in
     * nums, and {@link TreeNode#JAVA} for a Java object without a wrapper in javaVars.
     */
    Object[] vars = new Object[INITIAL_SIZE];

    double[] nums = new double[INITIAL_SIZE];

    // with the length of vars, or null if this frame never held a Java object
    private Object[] javaVars;
    private PlainClass[] javaClasses;
    private boolean holdsJava;

    /** The value of the last expression that evaluated to {@link TreeNode#NUMBER}. */
    double num;

    /** The value of the last expression that evaluated to {@link TreeNode#JAVA}, and its class. */
    Object java;

    PlainClass javaClass;

    /** The object that {@link JavaSite#find} found a member of, and its wrapper if it has one. */
    Object javaObject;

    NativeJavaObject javaWrapper;

    /** Arguments of calls to Java that are being evaluated, and how many there are. */
    Object[] registerValues = NO_VALUES;

    double[] registerNums = NO_NUMS;
    long[] registerLongs = NO_LONGS;

    int registers;

    private Object[][] argumentArrays;

    TreeFunction code;
    ScriptOrFn<?> function;
    VarScope scope;
    Object thisObj;
    Object newTarget;

    TreeStatement statement;

    /** What a script or a return through a finally block evaluates to. */
    Object result = Undefined.instance;

    double resultNum;

    InterpreterFrame previous;

    int depth;

    /** The frame of the next call made from this one, or null if none was needed yet. */
    TreeFrame callee;

    TreeFrame(Context cx, int depth) {
        this.cx = cx;
        this.depth = depth;
        Arrays.fill(vars, Undefined.instance);
    }

    /** Returns the frame below which calls made now have to run. */
    static TreeFrame current(Context cx) {
        InterpreterFrame frame = cx.lastInterpreterFrame;
        while (frame != null) {
            if (frame instanceof TreeFrame) {
                return (TreeFrame) frame;
            }
            frame = frame.previousFrame();
        }
        TreeFrame base = cx.baseTreeFrame;
        if (base == null) {
            base = new TreeFrame(cx, 0);
            cx.baseTreeFrame = base;
        }
        return base;
    }

    /**
     * Takes the callee frame out of this one, so that calls made while evaluating the arguments of
     * the call leave it alone. {@link #putCallee} puts it back.
     */
    TreeFrame takeCallee(int size) {
        TreeFrame frame = callee;
        if (frame == null) {
            frame = new TreeFrame(cx, depth + 1);
        } else {
            callee = frame.callee;
        }
        if (frame.vars.length < size) {
            frame.grow(size);
        }
        return frame;
    }

    void putCallee(TreeFrame frame) {
        if (frame.callee == null && callee != null) {
            frame.callee = callee;
            callee.depth = frame.depth + 1;
        }
        callee = frame;
    }

    private void grow(int size) {
        int length = Math.max(size, vars.length * 2);
        vars = new Object[length];
        nums = new double[length];
        javaVars = null;
        Arrays.fill(vars, Undefined.instance);
    }

    /** Clears this frame after its call has ended. */
    void release() {
        Object[] vars = this.vars;
        Object undefined = TreeNode.UNDEFINED;
        for (int i = code.frameSize - 1; i >= 0; i--) {
            vars[i] = undefined;
        }
        if (holdsJava) {
            holdsJava = false;
            Arrays.fill(javaVars, 0, code.frameSize, null);
        }
        code = null;
        function = null;
        scope = null;
        thisObj = null;
        newTarget = null;
        previous = null;
        result = undefined;
        java = null;
        javaObject = null;
        javaWrapper = null;
        registers = 0;
    }

    /** Clears the frames of calls that an exception ended. */
    void releaseCallees() {
        TreeFrame frame = callee;
        if (frame != null && frame.depth != depth + 1) {
            // the callee was taken while evaluating arguments
            callee = null;
            return;
        }
        while (frame != null && frame.code != null) {
            frame.release();
            frame = frame.callee;
        }
    }

    /** Makes this the running frame again after catching an exception. */
    void unwind(NativeCall activation, boolean strict) {
        cx.lastInterpreterFrame = this;
        cx.setIsStrictMode(strict);
        while (cx.currentActivationCall != activation) {
            ScriptRuntime.exitActivationFunction(cx);
        }
        releaseCallees();
        registers = 0;
    }

    /** Makes sure that there are this many registers, and marks them as used. */
    void reserveRegisters(int count) {
        if (count > registerValues.length) {
            int length = Math.max(count, registerValues.length * 2 + 8);
            registerValues = Arrays.copyOf(registerValues, length);
            registerNums = Arrays.copyOf(registerNums, length);
            registerLongs = Arrays.copyOf(registerLongs, length);
        }
        registers = count;
    }

    /** Returns an array to pass to a method, which every call with as many arguments uses. */
    Object[] argumentArray(int length) {
        Object[][] arrays = argumentArrays;
        if (arrays == null || length >= arrays.length) {
            arrays = arrays == null ? new Object[length + 4][] : Arrays.copyOf(arrays, length + 4);
            argumentArrays = arrays;
        }
        Object[] array = arrays[length];
        if (array == null) {
            array = arrays[length] = new Object[length];
        }
        return array;
    }

    TopLevel topLevel() {
        return ScriptableObject.getTopLevelScope(scope);
    }

    /** Stores the value of an expression that was just evaluated by this frame. */
    void setVar(int index, Object value) {
        if (value == TreeNode.NUMBER) {
            nums[index] = num;
        }
        vars[index] = value;
    }

    Object getVar(int index) {
        Object value = vars[index];
        if (value == TreeNode.NUMBER) {
            num = nums[index];
        } else if (value == TreeNode.JAVA) {
            value = wrapVar(index);
        }
        return value;
    }

    /** Stores a Java object without a wrapper. */
    void setJavaVar(int index, Object object, PlainClass type) {
        if (javaVars == null) {
            javaVars = new Object[vars.length];
            javaClasses = new PlainClass[vars.length];
        }
        holdsJava = true;
        javaVars[index] = object;
        javaClasses[index] = type;
        vars[index] = TreeNode.JAVA;
    }

    /** Makes a Java object that a variable holds the last result of {@link TreeNode#evalJava}. */
    void loadJavaVar(int index) {
        java = javaVars[index];
        javaClass = javaClasses[index];
    }

    /** Replaces a Java object that a variable holds by its wrapper, and returns that. */
    Object wrapVar(int index) {
        loadJavaVar(index);
        Object wrapper = TreeNode.wrapJava(this);
        vars[index] = wrapper;
        return wrapper;
    }

    @Override
    JSDescriptor<?> frameDescriptor() {
        return function.getDescriptor();
    }

    @Override
    int currentLine() {
        return statement == null ? -1 : statement.line;
    }

    @Override
    InterpreterFrame previousFrame() {
        return previous;
    }
}
