package rhino.tests;

import org.junit.jupiter.api.Test;
import rhino.testutils.Utils;

/** Runs the same code often and with different objects, so that what it remembers gets used. */
class InlineCacheTest {
    /** Checks what the last of several calls of a function with this body returns. */
    private static void check(String expected, String... body) {
        Utils.assertWithAllModes_ES6(
                expected,
                "function test() {\n"
                        + String.join("\n", body)
                        + "\n}\n"
                        + "for (var run = 0; run < 20; run++) test();\n"
                        + "String(test());");
    }

    @Test
    void incrementsNames() {
        Utils.assertWithAllModes_ES6(
                "1,3,3,1,1,6,number,1,2",
                "var n, s, b;\n"
                        + "function test() {\n"
                        + "  n = 1; s = '5'; b = 1n;\n"
                        + "  return [n++, ++n, n--, --n, n, (s++, s), typeof s, b++, b];\n"
                        + "}\n"
                        + "for (var run = 0; run < 20; run++) test();\n"
                        + "String(test());");
        check(
                "2,TypeError,ReferenceError",
                "var count = 0, errors = [];",
                "(function() { count++; (function() { ++count; })(); })();",
                "const c = 1;",
                "try { (function() { c++; })(); } catch (e) { errors.push(e.name); }",
                "try { missing++; } catch (e) { errors.push(e.name); }",
                "return [count].concat(errors);");
    }

    @Test
    void incrementsProperties() {
        check(
                "1,3,2,10,11,10,NaN",
                "function Base() { this.n = 1; }",
                "Base.prototype.inherited = 10;",
                "var o = new Base();",
                "return [o.n++, ++o.n, --o.n, o.inherited++, o.inherited,",
                "    Base.prototype.inherited, o.missing++];");
        check(
                "5,6,2,12,1,1",
                "var gets = 0, sets = 0;",
                "var o = { get a() { gets++; return 5; }, set a(v) { sets += v; } };",
                "var frozen = Object.freeze({ a: 1 });",
                "return [o.a++, ++o.a, gets, sets, frozen.a++, frozen.a];");
        check(
                "1,2,3,4",
                "function increment(o) { return o.c++; }",
                "return [increment({ c: 1 }), increment({ a: 1, c: 2 }), increment({ b: 1, c: 3 }),",
                "    increment(Object.create({ c: 4 }))];");
    }

    @Test
    void incrementsJavaFields() {
        check(
                "3,5,5",
                "var p = new java.awt.Point(3, 4);",
                "return [p.x++, ++p.y, p.x + 1];");
    }

    @Test
    void createsLiterals() {
        check(
                "a,b;2;true;1,a,b;x,y,z",
                "var twice = { a: 1, b: 1, a: 2 };",
                "var proto = { inherited: true };",
                "var child = { a: 1, __proto__: proto };",
                "var numbers = { b: 1, a: 1, 1: 1 };",
                "delete numbers.b; numbers.b = 1;",
                "var nested = { x: { y: 1 }, y: [1], z: function() { return 1; } };",
                "return [Object.keys(twice), twice.a, child.inherited, Object.keys(numbers),",
                "    Object.keys(nested)].join(';');");
    }

    @Test
    void createsLiteralsInGenerators() {
        check(
                "1,2,3",
                "function* f() { return { a: (yield 1), b: (yield 2), c: 3 }; }",
                "var g = f();",
                "g.next(); g.next(1);",
                "var o = g.next(2).value;",
                "return [o.a, o.b, o.c];");
    }

    @Test
    void callsWithTheRightThis() {
        check(
                "o,o,o,true,true,true,o,true,true",
                "var o = { n: 'o', f: function() { return this === o ? 'o' : this; },",
                "    s: function() { 'use strict'; return this === undefined; } };",
                "var key = 'f', strict = o.s, nothing = null;",
                "return [o.f(), o[key](), o?.f(), strict(), (0, o.s)(), strict?.(), o.f?.(),",
                "    nothing?.f() === undefined, o.missing?.() === undefined];");
        check(
                "string,b,b",
                "class A { m() { return this.n; } }",
                "class B extends A {",
                "    constructor() { super(); this.n = 'b'; }",
                "    m() { return super.m() + ',' + super['m'](); }",
                "}",
                "String.prototype.kind = function() { 'use strict'; return typeof this; };",
                "return ['a'.kind(), new B().m()];");
    }

    @Test
    void addsPropertiesOverPrototypeDefaults() {
        check(
                "2,1,1,1,set",
                "function Plain() { this.x = 2; }",
                "Plain.prototype.x = 1;",
                "function ReadOnly() { this.x = 2; }",
                "Object.defineProperty(ReadOnly.prototype, 'x', { value: 1 });",
                "var calls = [];",
                "function Accessor() { this.x = 2; }",
                "Object.defineProperty(Accessor.prototype, 'x',",
                "    { get: function() { return 1; }, set: function() { calls.push('set'); } });",
                "return [new Plain().x, Plain.prototype.x, new ReadOnly().x, new Accessor().x, calls];");
        check(
                "2,1",
                "function Changed() { this.x = 2; }",
                "Changed.prototype.x = 1;",
                "var first = new Changed().x;",
                "Object.defineProperty(Changed.prototype, 'x', { writable: false });",
                "return [first, new Changed().x];");
    }

    @Test
    void findsPropertiesOfObjectsWithDifferentLayouts() {
        check(
                "1,2,3,4,5,6,7,changed",
                "function get(o) { return o.v; }",
                "function A() { this.v = 1; } function B() { this.a = 0; this.v = 2; }",
                "function C() {} C.prototype.v = 3; function D() {} D.prototype.v = 4;",
                "var e = { b: 1, v: 5 }, f = { c: 1, v: 6 }, g = [1]; g.v = 7;",
                "var results = [];",
                "for (var i = 0; i < 3; i++)",
                "    results = [new A(), new B(), new C(), new D(), e, f, g].map(get);",
                "C.prototype.v = 'changed';",
                "return results.concat(get(new C()));");
    }

    @Test
    void indexesArrays() {
        check(
                "2,,,2,,p;1,2,3,1.5,-1;4,5",
                "var a = [1, 2, 3];",
                "var read = [a[1], a[1.5], a[-1], a['1'], a[4294967295]];",
                "a[1.5] = 9; a[-1] = 8;",
                "Array.prototype[7] = 'p';",
                "read.push(a[7]);",
                "delete Array.prototype[7];",
                "var keys = Object.keys(a).map(function(k) { return k < 3 && k >= 0 && k % 1 == 0 ? +k + 1 : k; });",
                "var b = [1]; b.length = 3; b.push(4);",
                "return read + ';' + keys + ';' + b.length + ',' + b.push(5);");
    }
}
