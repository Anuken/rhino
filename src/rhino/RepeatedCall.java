package rhino;

/** Calls the same function many times with up to three arguments, for the likes of forEach(). */
final class RepeatedCall {
    private final Context cx;
    private final Callable function;
    private final VarScope scope;
    private final TreeFrame caller;

    RepeatedCall(Context cx, Callable function, VarScope scope) {
        this.cx = cx;
        this.function = function;
        this.scope = scope;
        caller =
                function instanceof JSFunction
                                && ((JSFunction) function).getDescriptor().getTree() != null
                        ? TreeFrame.current(cx)
                        : null;
    }

    Object call(Object thisObj, Object first, Object second) {
        TreeFrame f = frame(first);
        if (f == null) {
            return function.call(cx, scope, thisObj, new Object[] {first, second});
        }
        if (f.code.paramCount > 1) {
            f.vars[1] = second;
        }
        return call(f, thisObj);
    }

    Object call(Object thisObj, Object first, Object second, Object third) {
        TreeFrame f = frame(first);
        if (f == null) {
            return function.call(cx, scope, thisObj, new Object[] {first, second, third});
        }
        if (f.code.paramCount > 1) {
            f.vars[1] = second;
            if (f.code.paramCount > 2) {
                f.vars[2] = third;
            }
        }
        return call(f, thisObj);
    }

    /** Calls the function with an element of an array or something like it. */
    Object callWithElement(Object thisObj, Object element, long index, Object array) {
        TreeFrame f = frame(element);
        if (f == null) {
            return function.call(
                    cx, scope, thisObj, new Object[] {element, Long.valueOf(index), array});
        }
        if (f.code.paramCount > 1) {
            f.nums[1] = index;
            f.vars[1] = TreeNode.NUMBER;
            if (f.code.paramCount > 2) {
                f.vars[2] = array;
            }
        }
        return call(f, thisObj);
    }

    /** Calls the function with what it returned before and the next element. */
    Object reduce(Object thisObj, Object value, Object element, long index, Object array) {
        TreeFrame f = frame(value);
        if (f == null) {
            return function.call(
                    cx, scope, thisObj, new Object[] {value, element, Long.valueOf(index), array});
        }
        if (f.code.paramCount > 1) {
            f.vars[1] = element;
            if (f.code.paramCount > 2) {
                f.nums[2] = index;
                f.vars[2] = TreeNode.NUMBER;
                if (f.code.paramCount > 3) {
                    f.vars[3] = array;
                }
            }
        }
        return call(f, thisObj);
    }

    private TreeFrame frame(Object first) {
        if (caller == null) {
            return null;
        }
        TreeFrame f = TreeFunction.frameForJava(cx, caller, (JSFunction) function);
        if (f != null && f.code.paramCount > 0) {
            f.vars[0] = first;
        }
        return f;
    }

    private Object call(TreeFrame f, Object thisObj) {
        return TreeFunction.callFromJava(cx, caller, f, (JSFunction) function, scope, thisObj);
    }
}
