/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Runs the same property accesses and calls several times, for Java objects of several classes. */
public class JavaSiteTest {
    public static class Fields {
        public static int count = 5;
        public static final String NAME = "fields";
        public float f = 0.1f;
        public double d = 0.1;
        public int i = 1;
        public short s = 2;
        public byte b = 3;
        public char c = 'c';
        public long l = 4;
        public boolean z = true;
        public String string = "s";
        public Object object;
        public Integer boxed = 7;
        public Fields next;
        public final int constant = 9;
        public Runnable run = () -> count = 100;
        private int hidden = 11;

        public int getHidden() {
            return hidden;
        }

        public void setHidden(int value) {
            hidden = value;
        }

        // a method with the name of a field
        public String string() {
            return "method";
        }

        public Fields self() {
            return this;
        }

        public Object nothing() {
            return null;
        }

        public void run() {}
    }

    public static class Arrays {
        public float[] floats = {1, 2, 3};
        public int[][] nested = {{1}, {7, 8}};
        public Object any = new String[] {"any"};
        public String[] strings;

        public Arrays() {
            this("s", "t");
        }

        public Arrays(String... strings) {
            this.strings = strings;
        }

        public Arrays(float[] floats, String string) {
            this.floats = floats;
            strings = new String[] {string};
        }
    }

    public static class Other {
        public String f = "other";
        public int i = 40;

        public String self() {
            return "other self";
        }
    }

    public static class Overloads {
        public String of(int value) {
            return "int " + value;
        }

        public String of(String value) {
            return "string " + value;
        }

        public String of(Fields value) {
            return "fields " + (value == null);
        }

        public String of(float a, float b) {
            return "floats " + a + " " + b;
        }

        public String all(Object... values) {
            return "all " + values.length;
        }

        public float add(float a, int b, boolean c, double d) {
            return a + b + (c ? 1 : 0) + (float) d;
        }

        public String longs(long a, short b, char c, byte d) {
            return a + " " + b + " " + c + " " + d;
        }

        public Object same(Object value) {
            return value;
        }

        public int fail(int value) {
            throw new IllegalStateException("failed " + value);
        }

        public String type(Object value) {
            return value == null ? "null" : value.getClass().getSimpleName();
        }

        public char letter() {
            return 'a';
        }
    }

    /** More overloads of the same name than {@link Overloads}, so the same index is another method. */
    public static class MoreOverloads {
        public String of(int value) {
            return "more int";
        }

        public String of(Object value) {
            return "more object";
        }

        public String of(String value) {
            return "more string";
        }

        public String of(boolean value) {
            return "more boolean";
        }

        public String of(List<?> value) {
            return "more list";
        }

        public String of(double a, double b) {
            return "more doubles";
        }
    }

    public static class Box<T> {
        public T value;
        public List<T> list = new ArrayList<>();

        public void set(T value) {
            this.value = value;
        }

        public String type() {
            return value.getClass().getSimpleName();
        }
    }

    public static class Boxes {
        public Box<Float> floats = new Box<>();
        public Box<Integer> ints = new Box<>();
    }

    /** Evaluates the body of a function of a, b and i for i = 0..3, and joins the results. */
    private static void check(String expected, String body) {
        check(expected, body, false);
        check(expected, body, true);
        MethodCaller.instance = new ReflectiveCaller();
        try {
            check(expected, body, true);
        } finally {
            MethodCaller.instance = null;
        }
    }

    private static void check(String expected, String body, boolean interpreted) {
        try (Context cx = Context.enter()) {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInterpretedMode(interpreted);
            cx.getWrapFactory().setJavaPrimitiveWrap(false);
            Fields.count = 5;
            var scope = new ImporterTopLevel(cx);
            for (Class<?> cl :
                    new Class<?>[] {
                        Fields.class, Other.class, Overloads.class, MoreOverloads.class, Box.class,
                        Boxes.class, Arrays.class
                    }) {
                scope.defineProperty(
                        cl.getSimpleName(),
                        cx.getWrapFactory().wrapJavaClass(cx, scope, cl),
                        ScriptableObject.EMPTY);
            }
            String script =
                    "var x = new Fields(), y = new Other(), o = new Overloads(), out = [];"
                            + "x.next = new Fields(); function f(i) {"
                            + body
                            + "} for (var i = 0; i < 4; i++) {"
                            + "try { out.push(f(i)) } catch (e) { out.push(e.name) } }"
                            + "out.join('|')";
            Object result = cx.evaluateString(scope, script, "test", 1);
            assertEquals(expected, Context.toString(result), "interpreted: " + interpreted);
        }
    }

    private static String repeat(String value) {
        return value + "|" + value + "|" + value + "|" + value;
    }

    @Test
    public void readFields() {
        String floats = String.valueOf((double) 0.1f);
        check(
                repeat(floats + ",0.1,1,2,3,4,true,s,,7,9,fields,5"),
                "return [x.f, x.d, x.i, x.s, x.b, x.l, x.z, x.string, x.object, x.boxed,"
                        + "x.constant, Fields.NAME, Fields.count].join()");
        check(repeat("number,string,object,true"), "return [typeof x.i, typeof x.string,"
                + "typeof x.next, x.object === null].join()");
    }

    @Test
    public void writeFields() {
        check(
                "0.5,0,0,0,0,0,true,0,0|1.5,1,1,1,1,1,false,1,1|2.5,2,2,2,2,2,true,2,2"
                        + "|3.5,3,3,3,3,3,false,3,3",
                "x.f = i + 0.5; x.d = i; x.i = i + 0.9; x.s = i; x.b = i; x.l = i;"
                        + "x.z = i % 2 == 0; x.string = i; x.object = i;"
                        + "return [x.f, x.d, x.i, x.s, x.b, x.l, x.z, x.string, x.object].join()");
        check(repeat("9,1,true,3"), "x.next = x; x.object = y; var v = x.constant = 3;"
                + "return [x.constant, x.next.next.i, x.object === y, v].join()");
    }

    @Test
    public void valuesThatDontFit() {
        check(
                "InternalError|-3|InternalError|InternalError",
                "return x.i = [3e9, -3.7, NaN, null][i], x.i");
        check("5,5|true,x|null,x|x,NaN", "x.string = [5, true, null, 'x'][i];"
                + "try { x.f = [5, true, null, 'x'][i] } catch (e) { return x.string + ',x' }"
                + "return x.string + ',' + x.f");
    }

    @Test
    public void updates() {
        check(
                "0,2,2,1.5,6,s0|2,4,4,3,7,s01|4,6,6,6,8,s012|6,8,8,12,9,s0123",
                "if (i == 0) { x.i = 0; x.f = 0.75 } var a = x.i++, b = ++x.i;"
                        + "x.f *= 2; Fields.count += 1; x.string += i;"
                        + "return [a, b, x.i, x.f, Fields.count, x.string].join()");
        check("12|13|14|15", "x.next.hidden++; return x.next.hidden");
        check("2|4|8|16", "x.next.next = x; x.next.next.next.i *= 2; return x.next.i");
    }

    @Test
    public void variables() {
        check(
                repeat("true,true,2,object,NaN,1,true"),
                "var a = x.self(), b = a, n = x.self(); const c = b.self(); let s = new Set([a, b, c]);"
                        + "s.add(c.self()); s.add(y); var type = typeof c; n++;"
                        + "function pass(p, q) { p = p.self(); q = [p, q]; return q[0] === a && p.i == x.i }"
                        + "return [a === b, c == x, s.size, type, n, [a].indexOf(c) + 1,"
                        + "pass(c, x.self())].join()");
    }

    @Test
    public void severalClasses() {
        check(
                "1,true|other,false|0.5,false|,false",
                "x.f = 1; var o = [x, y, {f: 0.5}, 'string'][i]; return [o.f, o.next != null].join()");
        check(
                "true|other self|script|TypeError",
                "var o = [x, y, {self: () => 'script'}, {}][i], s = o.self();"
                        + "return s === x ? true : s");
        check("5|InternalError|5|InternalError", "return [Fields, Other][i % 2].count");
    }

    @Test
    public void manyClasses() {
        check(
                repeat("2,1,4,3,0,1,10,3"),
                "var s = []; for (var o of [[1, 2], [1], 'four', 'abc', [], 'a',"
                        + "java.lang.reflect.Array.newInstance(java.lang.Integer.TYPE, 10),"
                        + "{length: 3}]) s.push(o.length); return s.join()");
    }

    @Test
    public void overloads() {
        check(
                "int 3|string a|fields false|fields true",
                "var v = [3, 'a', x, x.nothing()][i];"
                        + "return i == 3 ? o.of(Fields.prototype && null || x.nothing() || x)"
                        + ".replace('false', 'true') : o.of(v)");
        check(
                "int 1|floats 1.5 2.0|InternalError|int 7",
                "return i == 0 ? o.of(1) : i == 1 ? o.of(1.5, 2) : i == 2 ? o.of(1, 2, 3) : o.of(7)");
        check("all 0|all 1|all 2|all 3", "return o.all.apply(o, [1, 2, 3].slice(0, i))");
        // an overload that a site found for one class isn't used for the methods of another
        check(
                "fields false|more object|fields false|more object",
                "return [o, new MoreOverloads()][i % 2].of(x)");
        check(repeat("all 0,all 1,all 2"), "return [o.all(), o.all(i), o.all(i, x)].join()");
    }

    @Test
    public void conversions() {
        check("3.5|6.5|6.5|8.5", "return o.add(i, i / 1, i % 2 == 1, 3.5) + (i > 1 ? -i + 1 : 0)"
                + ".valueOf()");
        check("0 0 a 0|1 1 a 1|2 2 a 2|3 3 a 3", "return o.longs(i, i, 'a', i)");
        check(
                "-3 0 a 0|9007199254740992 0 a 0|-9223372036854775808 0 a 0|"
                        + "Cannot convert 9223372036854776000 to java.lang.Long",
                "var v = [-3.7, 9007199254740992, -9223372036854775808, 9223372036854775808][i];"
                        + "try { return o.longs(v, 0, 'a', 0) } catch (e) { return e.message.split(' (')[0] }");
        check("Double|String|Fields|null", "return o.type([1.5, 'a', x, null][i])");
        check(
                repeat("Can't find method rhino.JavaSiteTest$Overloads.longs(number,number,string,boolean)."),
                "try { return o.longs(1, 2, 'a', true) } catch (e) { return e.message.split(' (')[0] }");
        check(repeat("true,true,97,string"), "return [o.same(x) === x, o.same(o.same(x)) == x,"
                + "o.letter(), typeof o.same('a')].join()");
    }

    @Test
    public void generics() {
        check(
                repeat("Float,Integer"),
                "var b = new Boxes(); b.floats.set(i); b.ints.set(i);"
                        + "var c = b.floats; c.set(i); return [c.type(), b.ints.type()].join()");
    }

    @Test
    public void nestedCalls() {
        check(
                "6|7|8|9",
                "return o.add(o.add(i, 1, true, 1), o.add(1, 1, false, x.i), false,"
                        + "o.same(o.same(0)))");
        check(
                "2584|2584|2584|2584",
                "function fib(n) { return n < 2 ? 1 : o.same(fib(n - 1) + o.same(fib(n - 2))) }"
                        + "return fib(17)");
    }

    @Test
    public void exceptions() {
        check(
                "1,ok|1,ok|1,ok|1,ok",
                "var n = 0; for (var k = 0; k < 20; k++) {"
                        + "try { o.add(1, 2, true, o.fail(k)) } catch (e) {"
                        + "if (e.javaException.getMessage() == 'failed ' + k) n++ } }"
                        + "return n / 20 + ',' + (o.add(1, 1, true, 0) == 3 ? 'ok' : 'wrong')");
        check(repeat("TypeError"), "return x.nothing().self()");
    }

    @Test
    public void fieldsAndMethods() {
        check(repeat("s,method"), "return [x.string, x.string()].join()");
        check(repeat("100"), "Fields.count = 1; x.run.run(); return Fields.count");
        check(repeat("true"), "return x.self == x.self && x.self().self() === x");
    }

    @Test
    public void comparisons() {
        check(
                repeat("true,false,true,true,false,true,false,true"),
                "var s = x.self(); return [x.self() == s, x.self() == x.next, s === x.self(),"
                        + "x.self() != null, x.nothing() != undefined, x.nothing() == null,"
                        + "x.self() == 'a', x.self() !== 'a'].join()");
        check(repeat("yes,no,yes"), "return [x.self() ? 'yes' : 'no', x.nothing() ? 'yes' : 'no',"
                + "!x.object && x.next.self() ? 'yes' : 'no'].join()");
    }

    @Test
    public void arrays() {
        String lang = "java.lang.reflect.Array.newInstance(java.lang.";
        for (String type : new String[] {"Float", "Double", "Integer", "Short", "Byte", "Long"}) {
            check(
                    "0,0,1,2,9|0,0,1,3,9|0,0,1,4,9|0,0,1,5,9",
                    "var a = " + lang + type + ".TYPE, 9), old = a[0]; a[1] = 1; a[i / 1 + 2] = 4;"
                            + "a[2] = i + 1; a[2]++; return [old, a[3] * 0, a[1], a[2], a.length].join()");
        }
        check(
                "true,false,x,null,true|true,false,x,null,true|true,false,x,null,true"
                        + "|true,false,x,null,true",
                "var a = " + lang + "Boolean.TYPE, 2), b = " + lang + "String, 2);"
                        + "a[0] = true; b[0] = 'x'; var c = " + lang + "Object, 1); c[0] = x;"
                        + "return [a[0], a[1], b[0], String(b[1]), c[0] === x].join()");
        check(
                "InternalError|InternalError||InternalError",
                "var a = " + lang + "Integer.TYPE, 2);"
                        + "if (i == 0) a[2] = 1; if (i == 1) a[0] = 3e9; if (i == 2) return a[2];"
                        + "a[0] = 'a'");
    }

    @Test
    public void scriptProperties() {
        check(
                "0,undefined|1,1|2,2|3,3",
                "var o = {a: i}; if (i > 0) o.b = o.a; return o.a + ',' + o.b");
        check(
                "1,1,g1|2,1,g2|3,1,g3|4,1,g4",
                "f.o = f.o || Object.create({b: 1, get c() { return 'g' + this.a }}, "
                        + "{a: {value: 0, writable: true}}); f.o.a++; return [f.o.a, f.o.b, f.o.c].join()");
        check(
                "0,TypeError|0,TypeError|0,TypeError|0,TypeError",
                "'use strict'; var o = Object.freeze({a: 0}), e; try { o.a = 1 } catch (x) { e = x.name }"
                        + "return o.a + ',' + e");
        check(
                "1,,5,4,undefined|1,,5,4,undefined|1,,5,4,undefined|1,,5,4,undefined",
                "var a = [1, , 3]; a[2] = 5; a[3] = 0; a[3] += 4; return a.concat(a[9]).join()"
                        + ".replace(/,$/, ',undefined')");
        check("3|4|5|6", "var a = [0, 1, 2]; a.length += i; return a.length");
    }

    @Test
    public void javaArrays() {
        check(
                "2.5,any,8,2,3,true,all 2,ab|3.5,any,8,2,3,true,all 2,ab|"
                        + "4.5,any,8,2,3,true,all 2,ab|5.5,any,8,2,3,true,all 2,ab",
                "var a = f.a = f.a || new Arrays('a', 'b'); if (i == 0) a.floats[1] = 1.5;"
                        + "a.floats[1] += 1; a.nested[0] = a.nested[1];"
                        + "return [a.floats[1], a.any[0], a.nested[0][1], a.nested.length,"
                        + "a.floats.length, a.floats === a.floats, o.all(a.strings),"
                        + "a.strings[0] + a.strings[1]].join()");
        check(
                "1||InternalError|InternalError",
                "var a = new Arrays(); return i < 2 ? a.floats[i * 9] : i == 2 ? a.floats[9] = 1"
                        + ": a.floats.missing");
    }

    @Test
    public void constructors() {
        check(
                "s,t,1|a,,1|4,,4|a,b,1",
                "var a = i == 0 ? new Arrays() : i == 1 ? new Arrays('a') : i == 2 ?"
                        + "new Arrays(new Arrays('4').floats, '4') : new Arrays('a', 'b');"
                        + "return [a.strings[0], a.strings[1], i == 2 ? 4 : a.floats[0]].join()");
        check(
                repeat("0.1,true,false,true"),
                "var a = new Fields(), b = new Fields(); a.next = b; return [a.d,"
                        + "a.next === b, a == b, new Fields() instanceof Fields].join()");
        check("InternalError|InternalError|InternalError|InternalError", "return new Fields(1)");
    }

    @Test
    public void math() {
        check(
                repeat("3,-3,4,-0,3,7,1,NaN,2,8,NaN,0"),
                "return [Math.floor(3.5), Math.trunc(-3.5), Math.round(3.5),"
                        + "1 / Math.round(-0.2) < 0 ? '-0' : '0', Math.sqrt(9), Math.max(3, '7'),"
                        + "Math.min(1, {valueOf: () => 5}), Math.max(1, NaN), Math.abs(-2),"
                        + "Math.pow(2, 3), Math.sin(Infinity), Math.floor(null)].join()");
        check(
                "-Infinity,9|-Infinity,9|script,9|script,9",
                "if (i == 2) Math.max = () => 'script'; return [Math.max(), Math.max.call ? 9 : 0].join()");
    }

    @Test
    public void adapters() {
        check(
                "3,1,2,java|6,2,4,java|9,3,6,java|12,4,8,java",
                "if (!f.a) f.a = new JavaAdapter(Fields, {speed: 0, step() {"
                        + "this.speed++; this.i = this.speed * 2; return this.speed + this.i },"
                        + "string() { return 'script' }}, );"
                        + "var a = f.a; return [a.step(), a.speed, a.i, 'java'].join()");
        // static fields can only be set through their class
        check(
                "5,5|5,5|5,5|5,5",
                "if (!f.a) f.a = new JavaAdapter(Fields, {}); f.a.count = i;"
                        + "return [f.a.count, Fields.count].join()");
    }
}
