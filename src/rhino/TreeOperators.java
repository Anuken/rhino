/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

/** Nodes of arithmetic, comparisons and other operators. */
final class TreeOperators {
    private TreeOperators() {}

    static boolean strictEquals(Object l, double lNum, Object r, double rNum) {
        if (TreeNode.isNumber(l) && TreeNode.isNumber(r)) {
            return TreeNode.number(l, lNum) == TreeNode.number(r, rNum);
        }
        return l == r && l != TreeNode.NUMBER && !(l instanceof Number)
                || ScriptRuntime.shallowEq(TreeNode.box(l, lNum), TreeNode.box(r, rNum));
    }

    /** Compares results of evalJava, one of which is an object that wasn't wrapped. */
    private static boolean javaEquals(
            TreeFrame f,
            Object l,
            double lNum,
            Object java,
            PlainClass type,
            Object r,
            boolean strict) {
        if (l == TreeNode.JAVA && r == TreeNode.JAVA) {
            return java == f.java;
        }
        if (l == null || r == null || l == TreeNode.UNDEFINED || r == TreeNode.UNDEFINED) {
            return false;
        }
        double rNum = f.num;
        if (r == TreeNode.JAVA) {
            r = TreeNode.wrapJava(f);
        } else {
            l = type.wrap(f.topLevel(), java);
        }
        return strict ? strictEquals(l, lNum, r, rNum) : looseEquals(l, lNum, r, rNum);
    }

    static boolean looseEquals(Object l, double lNum, Object r, double rNum) {
        if (TreeNode.isNumber(l) && TreeNode.isNumber(r)) {
            return TreeNode.number(l, lNum) == TreeNode.number(r, rNum);
        }
        return ScriptRuntime.eq(TreeNode.box(l, lNum), TreeNode.box(r, rNum));
    }

    /** Applies an arithmetic or bitwise operator to operands that are not both plain numbers. */
    private static Object arithmetic(
            TreeFrame f, int op, Object l, double lNum, Object r, double rNum) {
        Number x = ScriptRuntime.toNumeric(TreeNode.box(l, lNum));
        Number y = ScriptRuntime.toNumeric(TreeNode.box(r, rNum));
        switch (op) {
            case Token.SUB:
                return TreeNode.result(f, ScriptRuntime.subtract(x, y));
            case Token.MUL:
                return TreeNode.result(f, ScriptRuntime.multiply(x, y));
            case Token.DIV:
                return TreeNode.result(f, ScriptRuntime.divide(x, y));
            case Token.MOD:
                return TreeNode.result(f, ScriptRuntime.remainder(x, y));
            case Token.EXP:
                return TreeNode.result(f, ScriptRuntime.exponentiate(x, y));
            case Token.BITAND:
                return TreeNode.result(f, ScriptRuntime.bitwiseAND(x, y));
            case Token.BITOR:
                return TreeNode.result(f, ScriptRuntime.bitwiseOR(x, y));
            case Token.BITXOR:
                return TreeNode.result(f, ScriptRuntime.bitwiseXOR(x, y));
            case Token.LSH:
                return TreeNode.result(f, ScriptRuntime.leftShift(x, y));
            case Token.RSH:
                return TreeNode.result(f, ScriptRuntime.signedRightShift(x, y));
            default:
                throw Kit.codeBug();
        }
    }

    static Object add(TreeFrame f, Object l, double lNum, Object r, double rNum) {
        if (TreeNode.isNumber(l) && TreeNode.isNumber(r)) {
            f.num = TreeNode.number(l, lNum) + TreeNode.number(r, rNum);
            return TreeNode.NUMBER;
        }
        if (l instanceof CharSequence) {
            if (r instanceof CharSequence) {
                return new ConsString((CharSequence) l, (CharSequence) r);
            } else if (r == TreeNode.NUMBER) {
                return new ConsString((CharSequence) l, ScriptRuntime.numberToString(rNum, 10));
            }
        }
        Object result =
                ScriptRuntime.add(TreeNode.box(l, lNum), TreeNode.box(r, rNum), f.cx);
        if (result instanceof Double) {
            f.num = (Double) result;
            return TreeNode.NUMBER;
        }
        return result;
    }

    private static boolean compare(int op, Object l, double lNum, Object r, double rNum) {
        return ScriptRuntime.compare(TreeNode.box(l, lNum), TreeNode.box(r, rNum), op);
    }

    abstract static class Binary extends TreeNode {
        final TreeNode left, right;

        Binary(TreeNode left, TreeNode right) {
            this.left = left;
            this.right = right;
        }
    }

    /** An operator with a boolean result. */
    abstract static class Condition extends Binary {
        Condition(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        final Object eval(TreeFrame f) {
            return test(f) ? TRUE : FALSE;
        }

        @Override
        abstract boolean test(TreeFrame f);
    }

    /** An operator whose right operand is a number literal. */
    abstract static class NumberOperand extends TreeNode {
        final TreeNode left;
        final double right;

        NumberOperand(TreeNode left, double right) {
            this.left = left;
            this.right = right;
        }
    }

    abstract static class NumberCondition extends NumberOperand {
        NumberCondition(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        final Object eval(TreeFrame f) {
            return test(f) ? TRUE : FALSE;
        }

        @Override
        abstract boolean test(TreeFrame f);
    }

    static final class Add extends Binary {
        Add(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER) {
                f.num = lNum + f.num;
                return NUMBER;
            }
            return add(f, l, lNum, r, f.num);
        }
    }

    static final class AddNumber extends NumberOperand {
        AddNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (l == NUMBER) {
                f.num += right;
                return NUMBER;
            }
            return add(f, l, 0, NUMBER, right);
        }
    }

    static final class Concat extends Binary {
        Concat(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (r == NUMBER && l instanceof CharSequence) {
                return ScriptRuntime.concat(l, ScriptRuntime.numberToString(f.num, 10));
            }
            return ScriptRuntime.concat(box(l, lNum), box(r, f.num));
        }
    }

    static final class Subtract extends Binary {
        Subtract(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = x - y;
                return NUMBER;
            }
            return arithmetic(f, Token.SUB, l, lNum, r, f.num);
        }
    }

    static final class SubtractNumber extends NumberOperand {
        SubtractNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = x - y;
                return NUMBER;
            }
            return arithmetic(f, Token.SUB, l, 0, NUMBER, right);
        }
    }

    static final class Multiply extends Binary {
        Multiply(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = x * y;
                return NUMBER;
            }
            return arithmetic(f, Token.MUL, l, lNum, r, f.num);
        }
    }

    static final class MultiplyNumber extends NumberOperand {
        MultiplyNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = x * y;
                return NUMBER;
            }
            return arithmetic(f, Token.MUL, l, 0, NUMBER, right);
        }
    }

    static final class Divide extends Binary {
        Divide(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = x / y;
                return NUMBER;
            }
            return arithmetic(f, Token.DIV, l, lNum, r, f.num);
        }
    }

    static final class DivideNumber extends NumberOperand {
        DivideNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = x / y;
                return NUMBER;
            }
            return arithmetic(f, Token.DIV, l, 0, NUMBER, right);
        }
    }

    static final class Remainder extends Binary {
        Remainder(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = remainder(x, y);
                return NUMBER;
            }
            return arithmetic(f, Token.MOD, l, lNum, r, f.num);
        }
    }

    static final class RemainderNumber extends NumberOperand {
        RemainderNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = remainder(x, y);
                return NUMBER;
            }
            return arithmetic(f, Token.MOD, l, 0, NUMBER, right);
        }
    }

    static final class Power extends Binary {
        Power(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = Math.pow(x, y);
                return NUMBER;
            }
            return arithmetic(f, Token.EXP, l, lNum, r, f.num);
        }
    }

    static final class BitAnd extends Binary {
        BitAnd(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = toInt(x) & toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.BITAND, l, lNum, r, f.num);
        }
    }

    static final class BitAndNumber extends NumberOperand {
        BitAndNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = toInt(x) & toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.BITAND, l, 0, NUMBER, right);
        }
    }

    static final class BitOr extends Binary {
        BitOr(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = toInt(x) | toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.BITOR, l, lNum, r, f.num);
        }
    }

    static final class BitOrNumber extends NumberOperand {
        BitOrNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = toInt(x) | toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.BITOR, l, 0, NUMBER, right);
        }
    }

    static final class BitXor extends Binary {
        BitXor(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = toInt(x) ^ toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.BITXOR, l, lNum, r, f.num);
        }
    }

    static final class BitXorNumber extends NumberOperand {
        BitXorNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = toInt(x) ^ toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.BITXOR, l, 0, NUMBER, right);
        }
    }

    static final class ShiftLeft extends Binary {
        ShiftLeft(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = toInt(x) << toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.LSH, l, lNum, r, f.num);
        }
    }

    static final class ShiftLeftNumber extends NumberOperand {
        ShiftLeftNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = toInt(x) << toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.LSH, l, 0, NUMBER, right);
        }
    }

    static final class ShiftRight extends Binary {
        ShiftRight(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                double x = number(l, lNum), y = number(r, f.num);
                f.num = toInt(x) >> toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.RSH, l, lNum, r, f.num);
        }
    }

    static final class ShiftRightNumber extends NumberOperand {
        ShiftRightNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                double x = number(l, f.num), y = right;
                f.num = toInt(x) >> toInt(y);
                return NUMBER;
            }
            return arithmetic(f, Token.RSH, l, 0, NUMBER, right);
        }
    }

    static final class Less extends Condition {
        Less(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                return number(l, lNum) < number(r, f.num);
            }
            return compare(Token.LT, l, lNum, r, f.num);
        }
    }

    static final class LessNumber extends NumberCondition {
        LessNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                return number(l, f.num) < right;
            }
            return compare(Token.LT, l, 0, NUMBER, right);
        }
    }

    static final class LessOrEqual extends Condition {
        LessOrEqual(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                return number(l, lNum) <= number(r, f.num);
            }
            return compare(Token.LE, l, lNum, r, f.num);
        }
    }

    static final class LessOrEqualNumber extends NumberCondition {
        LessOrEqualNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                return number(l, f.num) <= right;
            }
            return compare(Token.LE, l, 0, NUMBER, right);
        }
    }

    static final class Greater extends Condition {
        Greater(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                return number(l, lNum) > number(r, f.num);
            }
            return compare(Token.GT, l, lNum, r, f.num);
        }
    }

    static final class GreaterNumber extends NumberCondition {
        GreaterNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                return number(l, f.num) > right;
            }
            return compare(Token.GT, l, 0, NUMBER, right);
        }
    }

    static final class GreaterOrEqual extends Condition {
        GreaterOrEqual(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                return number(l, lNum) >= number(r, f.num);
            }
            return compare(Token.GE, l, lNum, r, f.num);
        }
    }

    static final class GreaterOrEqualNumber extends NumberCondition {
        GreaterOrEqualNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                return number(l, f.num) >= right;
            }
            return compare(Token.GE, l, 0, NUMBER, right);
        }
    }

    static final class Equal extends Condition {
        Equal(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.evalJava(f);
            double lNum = f.num;
            Object java = f.java;
            PlainClass type = f.javaClass;
            Object r = right.evalJava(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                return number(l, lNum) == number(r, f.num);
            }
            if (l == JAVA || r == JAVA) {
                return javaEquals(f, l, lNum, java, type, r, false);
            }
            return looseEquals(l, lNum, r, f.num);
        }
    }

    static final class EqualNumber extends NumberCondition {
        EqualNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                return number(l, f.num) == right;
            }
            return looseEquals(l, 0, NUMBER, right);
        }
    }

    static final class NotEqual extends Condition {
        NotEqual(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.evalJava(f);
            double lNum = f.num;
            Object java = f.java;
            PlainClass type = f.javaClass;
            Object r = right.evalJava(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                return number(l, lNum) != number(r, f.num);
            }
            if (l == JAVA || r == JAVA) {
                return !javaEquals(f, l, lNum, java, type, r, false);
            }
            return !looseEquals(l, lNum, r, f.num);
        }
    }

    static final class NotEqualNumber extends NumberCondition {
        NotEqualNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                return number(l, f.num) != right;
            }
            return !looseEquals(l, 0, NUMBER, right);
        }
    }

    static final class StrictEqual extends Condition {
        StrictEqual(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.evalJava(f);
            double lNum = f.num;
            Object java = f.java;
            PlainClass type = f.javaClass;
            Object r = right.evalJava(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                return number(l, lNum) == number(r, f.num);
            }
            if (l == JAVA || r == JAVA) {
                return javaEquals(f, l, lNum, java, type, r, true);
            }
            return strictEquals(l, lNum, r, f.num);
        }
    }

    static final class StrictEqualNumber extends NumberCondition {
        StrictEqualNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                return number(l, f.num) == right;
            }
            return strictEquals(l, 0, NUMBER, right);
        }
    }

    static final class StrictNotEqual extends Condition {
        StrictNotEqual(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.evalJava(f);
            double lNum = f.num;
            Object java = f.java;
            PlainClass type = f.javaClass;
            Object r = right.evalJava(f);
            if (l == NUMBER && r == NUMBER || isNumber(l) && isNumber(r)) {
                return number(l, lNum) != number(r, f.num);
            }
            if (l == JAVA || r == JAVA) {
                return !javaEquals(f, l, lNum, java, type, r, true);
            }
            return !strictEquals(l, lNum, r, f.num);
        }
    }

    static final class StrictNotEqualNumber extends NumberCondition {
        StrictNotEqualNumber(TreeNode left, double right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.eval(f);
            if (isNumber(l)) {
                return number(l, f.num) != right;
            }
            return !strictEquals(l, 0, NUMBER, right);
        }
    }

    /** Compares to null or undefined with ==, or != if negated. */
    static final class IsNullish extends TreeNode {
        private final TreeNode operand;
        private final boolean negated;

        IsNullish(TreeNode operand, boolean negated) {
            this.operand = operand;
            this.negated = negated;
        }

        @Override
        Object eval(TreeFrame f) {
            return test(f) ? TRUE : FALSE;
        }

        @Override
        boolean test(TreeFrame f) {
            Object value = operand.evalJava(f);
            if (value == null || value == UNDEFINED) {
                return !negated;
            }
            return value == NUMBER || value == JAVA || value == INTEGER
                    ? negated
                    : ScriptRuntime.eq(value, null) != negated;
        }
    }

    static final class In extends Condition {
        In(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.value(f);
            return ScriptRuntime.in(l, right.value(f), f.cx);
        }
    }

    static final class InstanceOf extends Condition {
        InstanceOf(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        boolean test(TreeFrame f) {
            Object l = left.value(f);
            return ScriptRuntime.instanceOf(l, right.value(f), f.cx);
        }
    }

    static final class UnsignedShift extends Binary {
        UnsignedShift(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            double lNum = f.num;
            Object r = right.eval(f);
            double rNum = f.num;
            double x = l == NUMBER ? lNum : ScriptRuntime.toNumber(l);
            int shift = r == NUMBER ? toInt(rNum) : ScriptRuntime.toInt32(r);
            f.num = (toInt(x) & 0xFFFFFFFFL) >>> (shift & 0x1F);
            return NUMBER;
        }
    }

    static final class And extends Binary {
        And(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (l == TRUE || l != FALSE && l != UNDEFINED && l != null && TreeNode.isTrue(f, l)) {
                return right.eval(f);
            }
            return l;
        }

        @Override
        boolean test(TreeFrame f) {
            return left.test(f) && right.test(f);
        }
    }

    static final class Or extends Binary {
        Or(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            if (l != TRUE && (l == FALSE || l == UNDEFINED || l == null || !TreeNode.isTrue(f, l))) {
                return right.eval(f);
            }
            return l;
        }

        @Override
        boolean test(TreeFrame f) {
            return left.test(f) || right.test(f);
        }
    }

    static final class Coalesce extends Binary {
        Coalesce(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            Object l = left.eval(f);
            return isNullish(l) ? right.eval(f) : l;
        }
    }

    static final class Comma extends Binary {
        Comma(TreeNode left, TreeNode right) {
            super(left, right);
        }

        @Override
        Object eval(TreeFrame f) {
            left.run(f);
            return right.eval(f);
        }

        @Override
        void run(TreeFrame f) {
            left.run(f);
            right.run(f);
        }

        @Override
        boolean test(TreeFrame f) {
            left.run(f);
            return right.test(f);
        }
    }

    static final class Conditional extends TreeNode {
        private final TreeNode condition, ifTrue, ifFalse;

        Conditional(TreeNode condition, TreeNode ifTrue, TreeNode ifFalse) {
            this.condition = condition;
            this.ifTrue = ifTrue;
            this.ifFalse = ifFalse;
        }

        @Override
        Object eval(TreeFrame f) {
            return condition.test(f) ? ifTrue.eval(f) : ifFalse.eval(f);
        }

        @Override
        Object evalJava(TreeFrame f) {
            return condition.test(f) ? ifTrue.evalJava(f) : ifFalse.evalJava(f);
        }

        @Override
        void run(TreeFrame f) {
            if (condition.test(f)) {
                ifTrue.run(f);
            } else {
                ifFalse.run(f);
            }
        }

        @Override
        boolean test(TreeFrame f) {
            return condition.test(f) ? ifTrue.test(f) : ifFalse.test(f);
        }
    }

    static final class Not extends TreeNode {
        private final TreeNode operand;

        Not(TreeNode operand) {
            this.operand = operand;
        }

        @Override
        Object eval(TreeFrame f) {
            return operand.test(f) ? FALSE : TRUE;
        }

        @Override
        boolean test(TreeFrame f) {
            return !operand.test(f);
        }
    }

    static final class Negate extends TreeNode {
        private final TreeNode operand;

        Negate(TreeNode operand) {
            this.operand = operand;
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = operand.eval(f);
            if (isNumber(value)) {
                f.num = -number(value, f.num);
                return NUMBER;
            }
            return result(f, ScriptRuntime.negate(ScriptRuntime.toNumeric(value)));
        }
    }

    static final class ToNumber extends TreeNode {
        private final TreeNode operand;

        ToNumber(TreeNode operand) {
            this.operand = operand;
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = operand.eval(f);
            if (value != NUMBER) {
                f.num = ScriptRuntime.toNumber(value);
            }
            return NUMBER;
        }
    }

    static final class BitNot extends TreeNode {
        private final TreeNode operand;

        BitNot(TreeNode operand) {
            this.operand = operand;
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = operand.eval(f);
            if (isNumber(value)) {
                f.num = ~toInt(number(value, f.num));
                return NUMBER;
            }
            return result(f, ScriptRuntime.bitwiseNOT(ScriptRuntime.toNumeric(value)));
        }
    }

    static final class TypeOf extends TreeNode {
        private final TreeNode operand;

        TypeOf(TreeNode operand) {
            this.operand = operand;
        }

        @Override
        Object eval(TreeFrame f) {
            Object value = operand.eval(f);
            return value == NUMBER ? "number" : ScriptRuntime.typeof(value);
        }
    }

    static final class Void extends TreeNode {
        private final TreeNode operand;

        Void(TreeNode operand) {
            this.operand = operand;
        }

        @Override
        Object eval(TreeFrame f) {
            operand.run(f);
            return UNDEFINED;
        }
    }

    static int toInt(double d) {
        int i = (int) d;
        return i == d ? i : ScriptRuntime.toInt32(d);
    }

    /** Computes x % y, which has no fast instruction on common processors, with integers first. */
    static double remainder(double x, double y) {
        int a = (int) x, b = (int) y;
        if (a == x && b == y && a > 0 && b > 0) {
            return a % b;
        }
        return x % y;
    }
}
