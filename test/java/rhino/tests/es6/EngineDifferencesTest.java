/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino.tests.es6;

import org.junit.jupiter.api.Test;
import rhino.testutils.Utils;

/** Tests code that used to run differently in the compiler or in the interpreters. */
public class EngineDifferencesTest {
    @Test
    public void computedKeys() {
        Utils.assertWithAllModes_ES6(
                "{\"0\":1,\"1\":0,\"2\":\"k\"} 1 {\"0\":2,\"2\":2}",
                Utils.lines(
                        "function f() {",
                        "  var i = 0;",
                        "  var o = {[i++]: i, [i--]: i, [i + 2]: 'k'};",
                        "  var k = i + 1;",
                        "  var {[k]: a, ...rest} = {0: 2, 1: 1, 2: 2};",
                        "  return JSON.stringify(o) + ' ' + a + ' ' + JSON.stringify(rest);",
                        "}",
                        "f();"));
    }

    @Test
    public void comparisonsAreNotNumbers() {
        Utils.assertWithAllModes_ES6(
                "boolean number {\"true\":8} true",
                Utils.lines(
                        "function types(a, b) { return typeof a + ' ' + typeof b; }",
                        "function f() {",
                        "  var i = 1, j = 2, o = {true: 5};",
                        "  o[i < j]++; ++o[j > i]; o[i < j] += 1;",
                        "  return types(i < j, i + j) + ' ' + JSON.stringify(o) + ' ' + (i < j);",
                        "}",
                        "f();"));
    }

    @Test
    public void incrementsPastTheIntRange() {
        Utils.assertWithAllModes_ES6(
                "2147483648 -2147483649 2147483648",
                Utils.lines(
                        "var max = 2147483647, min = -2147483648, o = {p: max};",
                        "max++; --min; o.p++;",
                        "max + ' ' + min + ' ' + o.p;"));
    }

    @Test
    public void strictModeEndsWithException() {
        Utils.assertWithAllModes_ES6(
                "1 2 3",
                Utils.lines(
                        "function fail() { 'use strict'; throw 1; }",
                        "function f() {",
                        "  try { fail(); } catch (e) { undeclared1 = 1; }",
                        "  try { try { fail(); } finally { undeclared2 = 2; } } catch (e) {}",
                        "}",
                        "f();",
                        "try { fail(); } catch (e) { undeclared3 = 3; }",
                        "undeclared1 + ' ' + undeclared2 + ' ' + undeclared3;"));
    }

    @Test
    public void restParameters() {
        Utils.assertWithAllModes_ES6(
                "5:6 7: 1:2,3 1:2,3 4:1.5,2,3 1:2 1:",
                Utils.lines(
                        "function f(a, ...r) { return a + ':' + r.join(); }",
                        "function g() {",
                        "  var n = 1.5;",
                        "  return [f(5, 6), f(7), f.apply(null, [1, 2, 3]), f.bind(null, 1)(2, 3),",
                        "    f.bind(null, 4, n)(n + 0.5, n * 2), f.call(null, 1, 2),",
                        "    f.apply(null, [1])].join(' ');",
                        "}",
                        "g();"));
    }

    @Test
    public void finallyThrowsOnce() {
        Utils.assertWithAllModes_ES6(
                "f,TypeError,f,1,3",
                Utils.lines(
                        "var log = [];",
                        "function test(fail) {",
                        "  for (var i = 0; i < 2; i++) {",
                        "    try { if (fail) continue; } catch (e) { log.push('c'); }",
                        "    finally { log.push('f'); fail(); }",
                        "  }",
                        "}",
                        "try { test(1); } catch (e) { log.push(e.name); }",
                        "try { test(() => { throw 1; }); } catch (e) { log.push(e); }",
                        "function thrice() {",
                        "  try { throw 1; return 0; } catch (e) { throw 2; } finally { throw 3; }",
                        "}",
                        "try { thrice(); } catch (e) { log.push(e); }",
                        "log.join();"));
    }
}
