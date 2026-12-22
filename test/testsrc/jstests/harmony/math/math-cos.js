load("testsrc/assert.js");
// results that are not exact may differ in the last bit between platforms, as the spec allows

assertEquals(Math.cos(NaN), NaN);
assertEquals(Math.cos(0), 1);
assertEquals(Math.cos(-0), 1);
assertEquals(Math.cos(Infinity), NaN);
assertEquals(Math.cos(-Infinity), NaN);
assertEqualsDelta(Math.cos(1), 0.5403023058681398, Math.abs(0.5403023058681398) * 4e-16);
assertEqualsDelta(Math.cos(-1), 0.5403023058681398, Math.abs(0.5403023058681398) * 4e-16);
assertEqualsDelta(Math.cos(0.5), 0.8775825618903728, Math.abs(0.8775825618903728) * 4e-16);
assertEquals(Math.cos(3.141592653589793), -1);
assertEquals(Math.cos(1e-20), 1);
assertEqualsDelta(Math.cos(3), -0.9899924966004454, Math.abs(-0.9899924966004454) * 4e-16);
assertEqualsDelta(Math.cos(100), 0.8623188722876839, Math.abs(0.8623188722876839) * 4e-16);
assertEqualsDelta(Math.cos(1e+22), 0.523214785395139, Math.abs(0.523214785395139) * 4e-16);
assertEqualsDelta(Math.cos(Number.MAX_VALUE), -0.9999876894265599, Math.abs(-0.9999876894265599) * 4e-16);

"success";
