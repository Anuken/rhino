# Rhino

Used for Mindustry. Doesn't follow the upstream repo's structure, so I don't recommend using this unless you know what you are doing.

- Works on Android, iOS and desktop.
- Language level: roughly ES2023, and most of ES2024 and ES2025. ES modules, Atomics, Intl and the RegExp d and v flags aren't supported.
- Adds: classes (including private members), async/await, async generators, new.target, tagged templates, full destructuring and call spread, iterator helpers, WeakRef, Float16Array and RegExp.escape.
- Fixes let/const scoping, integer overflow, generator and iterator cleanup, overriding default interface methods from scripts, and a few other bugs.
- Removes E4X/XML, serialization and SecurityController.
- Compared to Rhino 1.9.3, runs about 2.8x faster interpreted and 1.6x faster compiled. Calling Java is about 3.4x faster interpreted and 2.5x faster compiled.
