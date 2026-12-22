/* -*- Mode: java; tab-width: 8; indent-tabs-mode: nil; c-basic-offset: 4 -*-
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import java.util.ArrayDeque;

/**
 * This class represents a string composed of two components, each of which may be a {@code
 * java.lang.String} or another ConsString.
 *
 * <p>This string representation is optimized for concatenation using the "+" operator. Instead of
 * immediately copying both components to a new character array, ConsString keeps references to the
 * original components and only converts them to a String if either toString() is called or a
 * certain depth level is reached.
 *
 * <p>Note that instances of this class are only immutable if both parts are immutable, i.e. either
 * Strings or ConsStrings that are ultimately composed of Strings.
 *
 * <p>Both the name and the concept are borrowed from V8.
 */
public class ConsString implements CharSequence {

    private CharSequence left, right;
    private final int length;
    private boolean isFlat;

    public ConsString(CharSequence str1, CharSequence str2) {
        if (!(str1 instanceof String) && !(str1 instanceof ConsString)) {
            str1 = str1.toString();
        }
        if (!(str2 instanceof String) && !(str2 instanceof ConsString)) {
            str2 = str2.toString();
        }
        left = str1;
        right = str2;
        length = left.length() + right.length();
        isFlat = false;
    }

    @Override
    public String toString() {
        return isFlat ? (String) left : flatten();
    }

    private synchronized String flatten() {
        if (!isFlat) {
            String leftString = flatString(left), rightString = flatString(right);
            left =
                    leftString != null && rightString != null
                            ? leftString.concat(rightString)
                            : join();
            right = "";
            isFlat = true;
        }
        return (String) left;
    }

    /** Returns the string of a part, or null if that has several parts itself. */
    private static String flatString(CharSequence part) {
        if (part instanceof String) {
            return (String) part;
        }
        ConsString cons = (ConsString) part;
        return cons.isFlat ? (String) cons.left : null;
    }

    /** Joins all parts, starting with the last one as most strings are built by appending. */
    private String join() {
        char[] chars = new char[length];
        int end = length;
        // left parts that come before a right part with several parts
        ArrayDeque<CharSequence> stack = null;
        CharSequence next = this;
        while (next != null) {
            String str = flatString(next);
            if (str == null) {
                ConsString cons = (ConsString) next;
                str = flatString(cons.right);
                if (str == null) {
                    if (stack == null) {
                        stack = new ArrayDeque<>();
                    }
                    stack.addFirst(cons.left);
                    next = cons.right;
                    continue;
                }
                next = cons.left;
            } else {
                next = stack == null || stack.isEmpty() ? null : stack.removeFirst();
            }
            end -= str.length();
            str.getChars(0, str.length(), chars, end);
        }
        return new String(chars);
    }

    @Override
    public int length() {
        return length;
    }

    @Override
    public char charAt(int index) {
        String str = isFlat ? (String) left : flatten();
        return str.charAt(index);
    }

    @Override
    public CharSequence subSequence(int start, int end) {
        String str = isFlat ? (String) left : flatten();
        return str.substring(start, end);
    }
}
