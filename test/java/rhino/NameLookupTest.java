/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Runs the same code again after the names it uses were bound to something else. */
public class NameLookupTest {
    private static void check(String expected, String script) {
        for (boolean interpreted : new boolean[] {true, false}) {
            try (Context cx = Context.enter()) {
                cx.setLanguageVersion(Context.VERSION_ES6);
                cx.setInterpretedMode(interpreted);
                var scope = new ImporterTopLevel(cx);
                Object result = cx.evaluateString(scope, script, "test", 1);
                assertEquals(expected, Context.toString(result), "interpreted: " + interpreted);
            }
        }
    }

    @Test
    public void globals() {
        check(
                "1,2,ReferenceError,3,4",
                "var out = []; globalThis.a = 1;"
                        + "function f() { try { return a } catch (e) { return e.name } }"
                        + "out.push(f()); f(); a = 2; out.push(f()); delete globalThis.a;"
                        + "out.push(f()); globalThis.a = 3; out.push(f());"
                        + "Object.defineProperty(globalThis, 'a', {get: () => 4}); out.push(f());"
                        + "out.join()");
    }

    @Test
    public void prototypeOfGlobal() {
        check(
                "1,2,1",
                "Object.prototype.a = 1; function f() { return a } var out = [f(), 0, 0]; f();"
                        + "globalThis.a = 2; out[1] = f(); delete globalThis.a; out[2] = f();"
                        + "out.join()");
    }

    @Test
    public void lexicalGlobals() {
        try (Context cx = Context.enter()) {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInterpretedMode(true);
            var scope = new ImporterTopLevel(cx);
            cx.evaluateString(
                    scope,
                    "Object.prototype.a = 1; function f() { return a }; f(); f()",
                    "",
                    1);
            scope.defineProperty("a", 2, ScriptableObject.EMPTY);
            Object result = cx.evaluateString(scope, "f()", "", 1);
            assertEquals(2, Context.toNumber(result));
        }
    }

    @Test
    public void evalAddsVariable() {
        check(
                "1,5,1",
                "var a = 1; function f(code) { eval(code); return (function() { return a })() }"
                        + "[f(''), f('var a = 5'), f('')].join()");
    }

    @Test
    public void evalAfterClosure() {
        check(
                "1,5,6",
                "var a = 1; function f() { var b = 0; function g() { return a }"
                        + "var x = g(); g(); eval('var a = 5'); var y = g(); eval('a = 6');"
                        + "return [x, y, g()].join() } f()");
    }

    @Test
    public void withObject() {
        check(
                "1,2,1,3",
                "var a = 1; function f(o) { with (o) { return (() => a)() } }"
                        + "[f({}), f({a: 2}), f({}), f({a: 3})].join()");
    }

    @Test
    public void functionInDifferentScopes() {
        check(
                "0,1,2;0,1,2;13",
                "var fs = [], gs = []; for (let i = 0; i < 3; i++) { fs.push(() => i);"
                        + "const c = i; gs.push(() => c) }"
                        + "function counter() { let n = 0; return { add(x) { n += x; n++; return n } } }"
                        + "var c1 = counter(), c2 = counter(); c1.add(1); c2.add(5); c1.add(10);"
                        + "fs.map(f => f()).join() + ';' + gs.map(f => f()).join() + ';' + (c1.add(-1))");
    }

    @Test
    public void uninitialized() {
        check(
                "ReferenceError,ReferenceError,7,TypeError",
                "var out = []; function t(f) { try { return f() } catch (e) { return e.name } }"
                        + "function f() { var g = () => a, h = () => { a = 8 };"
                        + "out.push(t(g)); out.push(t(g)); const a = 7; out.push(t(g)); out.push(t(h)) }"
                        + "f(); out.join()");
    }

    @Test
    public void catchVariable() {
        check(
                "x:1,y:2,z:3",
                "var out = []; function f(e0) { try { throw e0 } catch (e) { var i = 0; i++;"
                        + "return (() => e + ':' + (n += i))() } } var n = 0;"
                        + "[f('x'), f('y'), f('z')].join()");
    }

    @Test
    public void parameters() {
        check(
                "2,9,3;4,5",
                "function f(a, a) { return (() => [a, arguments[2], arguments[3]].join())() }"
                        + "function g(arguments) { return (() => arguments)() }"
                        + "function h(x) { arguments[0] = 5; return (() => [arguments.length + 3, x].join())() }"
                        + "[f(1, 2, 9, 3), h(4)].join(';')");
    }

    @Test
    public void imports() {
        check(
                "ReferenceError,0,java.util.BitSet",
                "var out = []; function f() { try { return new BitSet().cardinality() }"
                        + "catch (e) { return e.name } } out.push(f()); f(); importPackage(java.util);"
                        + "out.push(f()); f(); out.push(new BitSet().getClass().getName()); out.join()");
    }

    @Test
    public void argumentsVariable() {
        check(
                "object,function,5,object,7",
                "function a() { eval(''); var b = typeof arguments; var arguments; return b }"
                        + "function c() { eval(''); return typeof arguments; function arguments() {} }"
                        + "function d(arguments) { eval(''); return arguments }"
                        + "function* e(x = typeof arguments) { var arguments = 7; yield x; yield arguments }"
                        + "[a(), c(), d(5), ...e()].join()");
    }

    @Test
    public void setGlobals() {
        check(
                "1.5,2.5,3.5,TypeError,1,x3,true",
                "var a = 0.5; let b = 1; const c = 1; Object.prototype.inherited = 1;"
                        + "function inc() { a++; b += 0.5; return a }"
                        + "function setConst() { try { c = 2 } catch (e) { return e.name } }"
                        + "function setInherited(v) { inherited = v }"
                        + "var out = [inc(), inc(), inc()]; setConst(); out.push(setConst(), c);"
                        + "for (var i = 0; i < 4; i++) setInherited('x' + i);"
                        + "out.push(inherited, Object.prototype.inherited === 1);"
                        + "delete Object.prototype.inherited; out.join()");
    }

    @Test
    public void iteratorWithReplacedNext() {
        check(
                "1,2,3,1,2,3",
                "var proto = Object.getPrototypeOf([][Symbol.iterator]()), next = proto.next;"
                        + "var out = [];"
                        + "for (var x of [1, 2, 3]) {"
                        + "  out.push(x);"
                        + "  proto.next = function() {"
                        + "    var r = next.call(this); return {done: r.done, value: r.value * 10} };"
                        + "}"
                        + "proto.next = next; for (var x of [1, 2, 3]) out.push(x); out.join()");
    }

    /** Only the variables that closures use are in scope objects. */
    @Test
    public void capturedVariables() {
        String each = "function each(n, f) { for (let i = 0; i < n; i++) f(i) }";
        check(
                "2,5,8,1,1",
                "function f() { var out = []; for (let i = 0; i < 3; i++) {"
                        + "let k = i * 2, m = 2; out.push(() => i + k); k += m }"
                        + "for (let i = 0; i < 2; i++) out.push(() => 1);"
                        + "return out.map(f => f()).join() } f()");
        check(
                "2,number,undefined,12",
                each
                        + "function f(a, ...r) { let [p, q] = r, {length} = r;"
                        + "each(1, a => { q += r.length }); let n = 0;"
                        + "for (const v of r) n += v; for (const v of r) each(1, () => { n += v });"
                        + "return [length, typeof p, typeof missing, q + n - 3] }"
                        + "f(1, 2, 3).join()");
        // calls that are too deep for trees run bytecode
        check(
                "41,1625406",
                each
                        + "function deep(n, sum) { let a = n * 2; const c = n + 1;"
                        + "for (let i = 0; i < 2; i++) each(1, x => { sum += c + i + x });"
                        + "try { if (n == 0) throw 'e' } catch (e) { sum += e.length }"
                        + "if (n > 0) sum += deep(n - 1, 1) + a; return sum }"
                        + "[deep(3, 1), deep(900, 2)].join()");
        check(
                "2,4,2,4",
                "function f() { var out = []; for (var i = 0; i < 2; i++) {"
                        + "out.push([x * 2 for (x of [1, 2])]) } return out.join() } f()");
    }
}
