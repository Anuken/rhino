/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

/** */
package rhino.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Member;
import org.junit.jupiter.api.Test;
import rhino.ClassShutter;
import rhino.Context;
import rhino.EvaluatorException;
import rhino.RhinoException;
import rhino.TopLevel;

/**
 * @author Norris Boyd
 */
public class ClassShutterExceptionTest {
    private static Context.ClassShutterSetter classShutterSetter;

    /** Define a ClassShutter that prevents access to all Java classes. */
    static class OpaqueShutter implements ClassShutter {
        @Override
        public boolean visibleToScripts(String name) {
            return false;
        }
    }

    /** Hides the members whose names start with "hidden". */
    static class MemberShutter implements ClassShutter {
        @Override
        public boolean visibleToScripts(String name) {
            return true;
        }

        @Override
        public boolean visibleToScripts(Member member) {
            return !member.getName().startsWith("hidden");
        }
    }

    public static class Members {
        public int shown = 1;
        public int hiddenField = 2;
        public static int hiddenStatic = 3;

        public String shownMethod() {
            return "shown";
        }

        public String hiddenMethod() {
            return "hidden";
        }
    }

    public Object helper(String source) {
        return helper(source, new OpaqueShutter());
    }

    public Object helper(String source, ClassShutter shutter) {
        try (Context cx = Context.enter()) {
            Context.ClassShutterSetter setter = cx.getClassShutterSetter();
            try {
                TopLevel globalScope = cx.initStandardObjects();
                if (setter == null) {
                    setter = classShutterSetter;
                } else {
                    classShutterSetter = setter;
                }
                setter.setClassShutter(shutter);
                return Context.toString(cx.evaluateString(globalScope, source, "test source", 1));
            } finally {
                setter.setClassShutter(null);
            }
        }
    }

    @Test
    public void classShutterException() {
        try {
            helper("java.lang.System.out.println('hi');");
            fail();
        } catch (RhinoException e) {
            // OpaqueShutter should prevent access to java.lang...
            return;
        }
    }

    @Test
    public void hiddenMembers() {
        assertEquals(
                "1,undefined,undefined,shown,hidden",
                helper(
                        "var t = Packages.rhino.tests.ClassShutterExceptionTest.Members, m = new t();"
                                + "var s; try { s = t.hiddenStatic } catch (e) { s = 'hidden' }"
                                + "[m.shown, typeof m.hiddenField, typeof m.hiddenMethod, m.shownMethod(), s].join()",
                        new MemberShutter()));
    }

    @Test
    public void throwingException() {
        // JavaScript exceptions with no reference to Java
        // should not be affected by the ClassShutter
        helper("try { throw 3; } catch (e) { }");
    }

    @Test
    public void throwingEcmaError() {
        try {
            // JavaScript exceptions with no reference to Java
            // should not be affected by the ClassShutter
            helper("friggin' syntax error!");
            fail("Should have thrown an exception");
        } catch (EvaluatorException e) {
            // should have thrown an exception for syntax error
        }
    }

    @Test
    public void throwingEvaluatorException() {
        // JavaScript exceptions with no reference to Java
        // should not be affected by the ClassShutter
        helper("try { eval('for;if;else'); } catch (e) { }");
    }
}
