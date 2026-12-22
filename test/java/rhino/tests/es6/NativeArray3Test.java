/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino.tests.es6;

import org.junit.jupiter.api.Test;
import rhino.Undefined;
import rhino.testutils.Utils;

/** Tests for NativeArray support. */
public class NativeArray3Test {

    @Test
    public void iteratorPrototype() {
        String code = "Array.prototype.values === [][Symbol.iterator]";

        Utils.assertWithAllModes_ES6(true, code);
    }

    @Test
    public void iteratorInstances() {
        String code = "[1, 2][Symbol.iterator] === [][Symbol.iterator]";

        Utils.assertWithAllModes_ES6(true, code);
    }

    @Test
    public void iteratorPrototypeName() {
        String code = "Array.prototype.values.name;";

        Utils.assertWithAllModes_ES6("values", code);
    }

    @Test
    public void iteratorInstanceName() {
        String code = "[][Symbol.iterator].name;";

        Utils.assertWithAllModes_ES6("values", code);
    }

    @Test
    public void redefineIterator() {
        String code =
                "var res = '';\n"
                        + "var arr = ['hello', 'world'];\n"
                        + "res += arr[Symbol.iterator].toString().includes('return i;');\n"
                        + "res += ' - ';\n"
                        + "arr[Symbol.iterator] = function () { return i; };\n"
                        + "res += arr[Symbol.iterator].toString().includes('return i;');\n"
                        + "res += ' - ';\n"
                        + "delete arr[Symbol.iterator];\n"
                        + "res += arr[Symbol.iterator].toString().includes('return i;');\n"
                        + "res;";

        Utils.assertWithAllModes_ES6("false - true - false", code);
    }

    @Test
    public void switchOnIndex() {
        final String script =
                "function f(x) {\n"
                        + "  switch (['a', 'b'].indexOf(x)) { case 0: return 'A'; case 1: return 'B'; }\n"
                        + "  return 'none';\n"
                        + "}\n"
                        + "f('a') + f('b') + f('c')";
        Utils.assertWithAllModes_ES6("ABnone", script);
    }

    @Test
    public void popHole() {
        Utils.assertWithAllModes_ES6(Undefined.instance, "[1, , ].pop(); [, ].pop()");
    }

    /** What arrays inherit is only looked up again after it changed. */
    @Test
    public void changedDefaults() {
        final String script =
                "class A extends Array {}\n"
                        + "function test() {\n"
                        + "  return ([1].slice(0) instanceof A) + ' ' + [].concat([1, 2, 3]).length + ';';\n"
                        + "}\n"
                        + "let result = test(), proto = Array.prototype, species = Symbol.species;\n"
                        + "proto.constructor = A; result += test(); proto.constructor = Array;\n"
                        + "result += test();\n"
                        + "let old = Object.getOwnPropertyDescriptor(Array, species);\n"
                        + "Object.defineProperty(Array, species, {get: () => A}); result += test();\n"
                        + "Object.defineProperty(Array, species, old); result += test();\n"
                        + "Object.prototype[Symbol.isConcatSpreadable] = false; result += test();\n"
                        + "result";
        Utils.assertWithAllModes_ES6(
                "false 3;true 3;false 3;true 3;false 3;false 2;", script);
    }
}
