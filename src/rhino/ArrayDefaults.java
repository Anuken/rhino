package rhino;

/**
 * What arrays inherit from the built-in prototypes, for as long as scripts don't change it: copies
 * of them are created by the built-in constructor, and they can be spread by concat().
 */
final class ArrayDefaults {
    private final Scriptable prototype;
    private final Slot<?> constructor;
    private final AccessorSlot species;
    private final Object constructorFunction, speciesGetter;
    private final int version;

    private ArrayDefaults(
            Scriptable prototype, Slot<?> constructor, AccessorSlot species, int version) {
        this.prototype = prototype;
        this.constructor = constructor;
        this.species = species;
        constructorFunction = constructor.stored();
        speciesGetter = species.getter;
        this.version = version;
    }

    /** Returns whether an object is an array these defaults apply to. */
    static boolean applyTo(Object value, VarScope scope) {
        if (!(value instanceof NativeArray) || !((NativeArray) value).hasOnlyElements()) {
            return false;
        }
        Scriptable prototype = ((NativeArray) value).prototypeObject;
        TopLevel top = ScriptableObject.getTopLevelScope(scope);
        ArrayDefaults defaults = top.arrayDefaults;
        if (defaults == null || defaults.version != SlotMapOwner.bindingsVersion) {
            defaults = top.arrayDefaults = find(top);
        }
        return defaults != null
                && defaults.prototype == prototype
                && defaults.constructor.stored() == defaults.constructorFunction
                && defaults.species.getter == defaults.speciesGetter;
    }

    private static ArrayDefaults find(TopLevel top) {
        Scriptable prototype = TopLevel.getBuiltinPrototype(top, TopLevel.Builtins.Array);
        Function function = top.getBuiltinCtor(TopLevel.Builtins.Array);
        if (!(prototype instanceof NativeArray) || !(function instanceof ScriptableObject)) {
            return null;
        }
        Slot<?> constructor = ((NativeArray) prototype).watch("constructor");
        Slot<?> species = ((ScriptableObject) function).watch(SymbolKey.SPECIES);
        if (constructor == null
                || constructor.getClass() != StandardSlot.class
                || constructor.stored() != function
                || !(species instanceof AccessorSlot)
                || ScriptableObject.getProperty(function, SymbolKey.SPECIES) != function) {
            return null;
        }
        for (Scriptable object = prototype; object != null; object = object.getPrototype()) {
            if (!(object instanceof ScriptableObject)
                    || ((ScriptableObject) object).watch(SymbolKey.IS_CONCAT_SPREADABLE) != null) {
                return null;
            }
        }
        return new ArrayDefaults(
                prototype, constructor, (AccessorSlot) species, SlotMapOwner.bindingsVersion);
    }
}
