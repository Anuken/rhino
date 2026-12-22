/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Runs the same code again after the objects it uses, or their prototypes, changed. */
public class PropertySiteTest {
    private static void check(String expected, String script) {
        for (boolean interpreted : new boolean[] {true, false}) {
            try (Context cx = Context.enter()) {
                cx.setLanguageVersion(Context.VERSION_ES6);
                cx.setInterpretedMode(interpreted);
                var scope = cx.initStandardObjects();
                Object result = cx.evaluateString(scope, script, "test", 1);
                assertEquals(expected, Context.toString(result), "interpreted: " + interpreted);
            }
        }
    }

    @Test
    public void inherited() {
        check(
                "1,1,2,own,2,3,undefined,4",
                "function A() { this.x = 1 } A.prototype.f = 1; var a = new A(), out = [];"
                        + "function f(o) { return o.f }"
                        + "out.push(f(a), f(a)); A.prototype.f = 2; out.push(f(a));"
                        + "var b = new A(); b.f = 'own'; out.push(f(b), f(a));"
                        + "Object.defineProperty(A.prototype, 'f', {get() { return 3 },"
                        + "configurable: true}); out.push(f(a));"
                        + "delete A.prototype.f; out.push(String(f(a)));"
                        + "Object.setPrototypeOf(a, {f: 4}); out.push(f(a)); out.join()");
    }

    @Test
    public void settersOfPrototypes() {
        check(
                "1,1,undefined,set 2,undefined,3",
                "function A() {} var log, out = []; function set(o, v) { o.x = v; return o.x }"
                        + "out.push(set(new A(), 1), set(new A(), 1));"
                        + "Object.defineProperty(A.prototype, 'x', {set(v) { log = 'set ' + v },"
                        + "configurable: true}); out.push(String(set(new A(), 2)), log);"
                        + "Object.defineProperty(Object.prototype, 'y', {value: 0});"
                        + "function A2() { this.y = 5 } out.push(String(new A2().z));"
                        + "delete A.prototype.x; out.push(set(new A(), 3)); out.join()");
    }

    @Test
    public void readOnly() {
        check(
                "1,1,1,2,TypeError,undefined",
                "'use strict'; function set(o, n) { try { o.x = n; return o.x }"
                        + "catch (e) { return e.name } }"
                        + "function make() { return {x: 0} } var out = [set(make(), 1)];"
                        + "var a = make(); set(a, 1); out.push(a.x); set(a, 1); Object.freeze(a);"
                        + "set(a, 2); out.push(a.x, set(make(), 2), set(a, 3));"
                        + "var b = Object.preventExtensions({y: 1}); set(b, 1);"
                        + "out.push(String(b.x)); out.join()");
    }

    @Test
    public void order() {
        check(
                "x,y,z|y,z,x|y=2,x=5|1,x|true,false,3",
                "function A() { this.x = 1; this.y = 2 } var a = new A(); a.z = 3;"
                        + "var out = [Object.keys(a).join()]; delete a.x; a.x = 5;"
                        + "out.push(Object.keys(a).join());"
                        + "Object.defineProperty(a, 'z', {enumerable: false}); var s = [];"
                        + "for (var k in a) s.push(k + '=' + a[k]); out.push(s.join());"
                        + "var b = {x: 1}; b[1] = 2; out.push(Object.keys(b).join());"
                        + "out.push(['z' in a, 'w' in a, a.z].join()); out.join('|')");
    }

    @Test
    public void manyProperties() {
        check(
                "300,44850,0,299",
                "var o = {}, code = ''; for (var i = 0; i < 300; i++) code += 'o.p' + i + '=i++;';"
                        + "new Function('o', 'var i = 0;' + code)(o); var sum = 0;"
                        + "var d = {}; for (var k in o) { d[k] = o[k]; sum += d[k] }"
                        + "[Object.keys(d).length, sum, d.p0, o.p299].join()");
    }

    @Test
    public void numbers() {
        check(
                "NaN,3,string,2.5,true,-Infinity",
                "function A() { this.n = 0; this.m = 1 } var a = new A(), out = [];"
                        + "function add(o, v) { o.n += v; return o.n }"
                        + "out.push(add(new A(), NaN)); add(a, 1); out.push(add(a, 2));"
                        + "a.n = 'string'; out.push(a.n); a.n = 2; a.n += 0.5; out.push(a.n);"
                        + "a.m++; ++a.m; out.push(a.m === 3 && Object.values(a)[1] === 3);"
                        + "a['n'] = -1 / 0; out.push(a.n); out.join()");
    }

    @Test
    public void missing() {
        check(
                "undefined,undefined,1,undefined,2,3,4,undefined",
                "function f(o) { return o.p } function A() {} var a = new A(), out = [];"
                        + "function test(o) { out.push(String(f(o))) } test(a); test(a);"
                        + "A.prototype.p = 1; test(a); delete A.prototype.p; test(a);"
                        + "Object.prototype.p = 2; test(a); a.p = 3; test(a);"
                        + "delete Object.prototype.p; var m = new Map(); f(m); Map.prototype.p = 4;"
                        + "test(m); delete Map.prototype.p; test(m); out.join()");
    }

    @Test
    public void arrays() {
        check(
                "1,2,own,3,1",
                "function f(a) { return a.p } Array.prototype.p = 1; var a = [], out = [f(a)];"
                        + "Array.prototype.p = 2; out.push(f(a)); a.p = 'own'; out.push(f(a));"
                        + "var b = []; Object.setPrototypeOf(b, {p: 3}); out.push(f(b));"
                        + "var c = [5]; c.length = 1; delete Array.prototype.p;"
                        + "out.push(f(c) === undefined && Object.keys(c).length); out.join()");
    }
}
