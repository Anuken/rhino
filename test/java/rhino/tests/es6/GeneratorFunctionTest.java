/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino.tests.es6;

import org.junit.jupiter.api.Test;
import rhino.testutils.Utils;

/*
 * Tests for GeneratorFunction
 */
public class GeneratorFunctionTest {

    @Test
    public void arguments() {
        String code =
                "function* foo() { yield 'Hello!'; };\n"
                        + "'' + Object.getOwnPropertyDescriptor(foo, 'arguments');";
        Utils.assertWithAllModes_ES6("undefined", code);
    }

    @Test
    public void argumentsAccess() {
        String code =
                "function* foo() { yield 'Hello!'; };\n"
                        + "let res = '';\n"
                        + "try { foo.arguments; res += 'no ex'; } catch (e) { res += e.message; };\n"
                        + "try { foo.arguments = 7; res += ' no ex'; } catch (e) { res += ' ' + e.message; };";
        // todo Utils.assertWithAllModes_ES6("This operation is not allowed. This operation is not
        // allowed.", code);
        Utils.assertWithAllModes_ES6("no ex no ex", code);
    }

    @Test
    public void throwAfterInnerTryCatchIsCaught() {
        String code =
                "function* g() {\n"
                        + "  try {\n"
                        + "    try { yield 1; } catch (e) {}\n"
                        + "    yield 2;\n"
                        + "    throw 'boom';\n"
                        + "  } catch (e) { yield 'caught ' + e; }\n"
                        + "}\n"
                        + "[...g()].join();";
        Utils.assertWithAllModes_ES6("1,2,caught boom", code);
    }

    @Test
    public void yieldInFinallyDuringReturn() {
        String code =
                "function* g() {\n"
                        + "  try {\n"
                        + "    try { yield 1; } finally { yield 'f'; }\n"
                        + "  } catch (e) { yield 'caught'; }\n"
                        + "}\n"
                        + "var it = g(), r = [];\n"
                        + "it.next();\n"
                        + "for (var x of [it.return('R'), it.next(), it.next()]) r.push(x.value + ':' + x.done);\n"
                        + "r.join();";
        Utils.assertWithAllModes_ES6("f:false,R:true,undefined:true", code);
    }

    @Test
    public void yieldInCatchKeepsCatchScope() {
        String code =
                "function* g() {\n"
                        + "  try {\n"
                        + "    for (const x of [1]) { if (x) throw 'T'; return; }\n"
                        + "  } catch (e) { yield 0; yield e; } finally { this.f = 1; }\n"
                        + "}\n"
                        + "[...g()].join();";
        Utils.assertWithAllModes_ES6("0,T", code);
    }

    @Test
    public void yieldSavesOnlyAssignedLocals() {
        String code =
                "function R() {}\n"
                        + "function* g() {\n"
                        + "  try { yield String(new R() instanceof R); } finally {}\n"
                        + "  try { yield ({ a: 1 }).a; } catch (e) { yield e; }\n"
                        + "}\n"
                        + "[...g()].join();";
        Utils.assertWithAllModes_ES6("true,1", code);
    }

    @Test
    public void yieldInSpreadAndLiteral() {
        String code =
                "function* g() {\n"
                        + "  var a = [0, ...(yield 1)];\n"
                        + "  var o = { ...(yield 2), b: yield, c: 1 };\n"
                        + "  return a.join() + ' ' + o.x + o.b + o.c;\n"
                        + "}\n"
                        + "var it = g();\n"
                        + "it.next(); it.next([5]); it.next({ x: 'X' });\n"
                        + "it.next('B').value;";
        Utils.assertWithAllModes_ES6("0,5 XB1", code);
    }

    @Test
    public void returnInFinallyOverridesReturn() {
        String code =
                "function* g() { try { yield 1; } finally { return 'done'; } }\n"
                        + "var it = g(); it.next();\n"
                        + "var r = it.return('R');\n"
                        + "r.value + ':' + r.done + ':' + it.next().done;";
        Utils.assertWithAllModes_ES6("done:true:true", code);
    }

    @Test
    public void returnValueIsEvaluatedBeforeFinally() {
        String code =
                "var log = [];\n"
                        + "function* g() {\n"
                        + "  try { return (yield 1) + 1; } finally { log.push((yield 2)); }\n"
                        + "}\n"
                        + "function* n() { try { log.push('n'); return null; } finally { log.push('f'); } }\n"
                        + "function* b() { for (;;) { try { return 1; } finally { break; } } }\n"
                        + "var it = g();\n"
                        + "log.push(it.next().value, it.next(5).value, it.next('sent').value);\n"
                        + "log.push(String(n().next().value), String(b().next().value));\n"
                        + "log.join();";
        Utils.assertWithAllModes_ES6("sent,1,2,6,n,f,null,undefined", code);
    }

    @Test
    public void returnFromNestedTry() {
        String code =
                "var log = [];\n"
                        + "function* g(x) {\n"
                        + "  try {\n"
                        + "    try {\n"
                        + "      try { if (x) return 'r'; } finally { log.push(1); }\n"
                        + "    } catch (e) { log.push(e); }\n"
                        + "    yield 'y';\n"
                        + "  } finally { log.push(2); }\n"
                        + "}\n"
                        + "log.push(g(true).next().value, [...g(false)].join()); log.join();";
        Utils.assertWithAllModes_ES6("1,2,1,2,r,y", code);
    }

    @Test
    public void temporariesOfOperatorsAreNotSaved() {
        String code =
                "function R(x) { this.x = x; }\n"
                        + "function* g(x) {\n"
                        + "  if (x) { yield x ** 3; } else { yield new R(1).x; }\n"
                        + "  yield (x - 1) * (yield 5);\n"
                        + "}\n"
                        + "[...g(3)].join() + ' ' + [...g(0)].join();";
        Utils.assertWithAllModes_ES6("27,5,NaN 1,5,NaN", code);
    }

    /** A generator that threw is finished, whatever it threw. */
    @Test
    public void nextAfterError() {
        String code =
                "let log = '';\n"
                        + "function* g() { try { yield 1; missing; } finally { log += 'f'; } }\n"
                        + "let i = g(); i.next();\n"
                        + "try { i.next(); } catch (e) { log += e.name; }\n"
                        + "log + i.next().done;";
        Utils.assertWithAllModes_ES6("fReferenceErrortrue", code);
    }

    @Test
    public void breakOutOfNestedFinally() {
        String code =
                "let log = '';\n"
                        + "function f() {\n"
                        + "  for (let i = 0; i < 2; i++) {\n"
                        + "    try {\n"
                        + "      try { try {} catch { continue; } finally { break; } } finally { log += 'a'; }\n"
                        + "    } finally { log += 'b'; }\n"
                        + "  }\n"
                        + "}\n"
                        + "f(); log;";
        Utils.assertWithAllModes_ES6("ab", code);
    }
}
