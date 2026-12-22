load("testsrc/assert.js");
// results that are not exact may differ in the last bit between platforms, as the spec allows

assertEquals(Math.exp(NaN), NaN);
assertEquals(Math.exp(0), 1);
assertEquals(Math.exp(-0), 1);
assertEquals(Math.exp(Infinity), Infinity);
assertEquals(Math.exp(-Infinity), 0);
assertEqualsDelta(Math.exp(1), 2.718281828459045, Math.abs(2.718281828459045) * 4e-16);
assertEqualsDelta(Math.exp(-1), 0.36787944117144233, Math.abs(0.36787944117144233) * 4e-16);
assertEqualsDelta(Math.exp(0.5), 1.6487212707001282, Math.abs(1.6487212707001282) * 4e-16);
assertEquals(Math.exp(1e-20), 1);
assertEqualsDelta(Math.exp(10), 22026.465794806718, Math.abs(22026.465794806718) * 4e-16);
assertEqualsDelta(Math.exp(100), 2.6881171418161356e+43, Math.abs(2.6881171418161356e+43) * 4e-16);
assertEqualsDelta(Math.exp(709), 8.218407461554972e+307, Math.abs(8.218407461554972e+307) * 4e-16);
assertEquals(Math.exp(710), Infinity);
assertEquals(Math.exp(-745), Number.MIN_VALUE);
assertEquals(Math.exp(-746), 0);

"success";
