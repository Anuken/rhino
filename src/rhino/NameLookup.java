/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package rhino;

import rhino.module.ModuleScope;

/**
 * Where a name in the source of a function was found, for the next time it is looked up from the
 * same place. The scopes of the calls and blocks around it always have the same layouts, unless
 * variables were added to one, which replaces its {@link ScopeSlotMap}. Everything further out is
 * cached until a binding is added or removed, see {@link SlotMapOwner#bindingsVersion}.
 */
final class NameLookup {
    private static final int MAX_MISSES = 16;

    /** How many lookups use no cache after that many misses, until the next try. */
    private static final int MAX_SKIPS = 100;

    // on iOS, reading fields of other classes checks if they're initialized
    private static final Object NOT_FOUND = Scriptable.NOT_FOUND,
            UNINITIALIZED = UniqueTag.UNINITIALIZED;

    // how many scopes out it is
    private final int hops;
    // for a variable of a call or block
    private final ScopeLayout layout;
    private final int index;
    // for anything else, the innermost scope that has no layout
    private final VarScope outer;
    // the same if there are no scopes with layouts in it, or null
    private final VarScope direct;
    private final int version;
    // what has the slot, or null if the slot can't be used to set the variable
    private final SlotMapOwner<?> owner;
    // null if the value is constant
    private final Slot<?> slot;
    private final Object constant;
    private final int misses;
    private int skips;

    private NameLookup(
            int hops,
            ScopeLayout layout,
            int index,
            VarScope outer,
            SlotMapOwner<?> owner,
            Slot<?> slot,
            Object constant,
            int misses) {
        this.hops = hops;
        this.layout = layout;
        this.index = index;
        this.outer = outer;
        direct = hops == 0 ? outer : null;
        this.owner = owner;
        this.slot = slot;
        this.constant = constant;
        this.misses = misses;
        version = SlotMapOwner.bindingsVersion;
    }

    /** Returns the scope map a name was found in, or null if this doesn't apply. */
    ScopeSlotMap map(VarScope scope) {
        if (layout == null) {
            return null;
        }
        for (int i = hops; i > 0; i--) {
            if (scope instanceof ScopeObject
                    && ((ScopeObject) scope).getMap() instanceof ScopeSlotMap) {
                scope = scope.getParentScope();
            } else {
                return null;
            }
        }
        if (scope instanceof ScopeObject) {
            SlotMap<VarScope> map = ((ScopeObject) scope).getMap();
            if (map instanceof ScopeSlotMap && ((ScopeSlotMap) map).layout == layout) {
                return (ScopeSlotMap) map;
            }
        }
        return null;
    }

    int index() {
        return index;
    }

    /** Returns the slot a name was found in if storing a value in it is all it takes to set it. */
    Slot<?> writableSlot(VarScope scope) {
        if (slot == null
                || owner == null
                || owner.isSealed()
                || version != SlotMapOwner.bindingsVersion
                || slot.getClass() != StandardSlot.class
                || (slot.getAttributes()
                                & (ScriptableObject.READONLY
                                        | ScriptableObject.UNINITIALIZED_CONST))
                        != 0) {
            return null;
        }
        for (int i = hops; i > 0; i--) {
            if (scope instanceof ScopeObject
                    && ((ScopeObject) scope).getMap() instanceof ScopeSlotMap) {
                scope = scope.getParentScope();
            } else {
                return null;
            }
        }
        return scope == outer && slot.stored() != UniqueTag.UNINITIALIZED ? slot : null;
    }

    /** Returns the value of the name like {@link TreeNode#eval}, or NOT_FOUND if unknown. */
    Object read(TreeFrame f) {
        if (f.scope == direct && version == SlotMapOwner.bindingsVersion) {
            Slot<?> slot = this.slot;
            Object value = slot != null ? slot.read(f) : constant;
            return value == UNINITIALIZED ? NOT_FOUND : value;
        }
        return search(f);
    }

    private Object search(TreeFrame f) {
        VarScope scope = f.scope;
        for (int i = hops; i > 0; i--) {
            if (scope instanceof ScopeObject
                    && ((ScopeObject) scope).getMap() instanceof ScopeSlotMap) {
                scope = scope.getParentScope();
            } else {
                return NOT_FOUND;
            }
        }
        Object value;
        if (layout != null) {
            if (!(scope instanceof ScopeObject)) {
                return NOT_FOUND;
            }
            SlotMap<VarScope> map = ((ScopeObject) scope).getMap();
            if (!(map instanceof ScopeSlotMap) || ((ScopeSlotMap) map).layout != layout) {
                return NOT_FOUND;
            }
            value = ((ScopeSlotMap) map).read(f, index);
        } else if (scope == outer && version == SlotMapOwner.bindingsVersion) {
            value = slot != null ? slot.read(f) : constant;
        } else {
            return NOT_FOUND;
        }
        return value == UNINITIALIZED ? NOT_FOUND : value;
    }

    /** Looks for a name to replace a lookup that failed, which is null for the first one. */
    static NameLookup find(Context cx, VarScope scope, String name, NameLookup old) {
        int misses = old == null ? 0 : old.misses + 1;
        if (cx.useDynamicScope) {
            return new NameLookup(0, null, 0, null, null, null, null, 0);
        }
        if (misses > MAX_MISSES) {
            // bindings may only change a lot while scripts are loaded
            if (old.skips < MAX_SKIPS) {
                old.skips++;
                return old;
            }
            misses = MAX_MISSES;
        }
        int hops = 0;
        while (scope instanceof ScopeObject
                && ((ScopeObject) scope).getMap() instanceof ScopeSlotMap) {
            ScopeSlotMap map = (ScopeSlotMap) ((ScopeObject) scope).getMap();
            int index = map.layout.indexOf(name);
            if (index >= 0 && map.has(name)) {
                return new NameLookup(hops, map.layout, index, null, null, null, null, misses);
            }
            scope = scope.getParentScope();
            hops++;
        }

        VarScope outer = scope;
        for (; scope != null; scope = scope.getParentScope()) {
            Class<?> type = scope.getClass();
            if (type == TopLevel.class || type == ImporterTopLevel.class) {
                return findGlobal(hops, outer, (TopLevel) scope, name, misses);
            } else if (type != ModuleScope.class
                    && type != DeclarationScope.class
                    && type != ScopeObject.class) {
                break;
            }
            Slot<?> slot = ((ScopeObject) scope).watch(name);
            if (slot != null) {
                return cached(hops, outer, (ScopeObject) scope, slot, misses);
            }
        }
        return new NameLookup(0, null, 0, null, null, null, null, misses);
    }

    private static NameLookup cached(
            int hops, VarScope outer, SlotMapOwner<?> owner, Slot<?> slot, int misses) {
        if (slot.getClass() != StandardSlot.class
                && (!(slot instanceof LazyLoadSlot) || slot.stored() instanceof LazilyLoadedCtor)) {
            return new NameLookup(0, null, 0, null, null, null, null, misses);
        }
        return new NameLookup(hops, null, 0, outer, owner, slot, null, misses);
    }

    private static NameLookup findGlobal(
            int hops, VarScope outer, TopLevel top, String name, int misses) {
        Slot<?> slot = top.watch(name);
        SlotMapOwner<?> owner = top;
        Scriptable object = top.getGlobalThis();
        while (slot == null && object != null) {
            Class<?> type = object.getClass();
            if (type != TopLevel.GlobalThis.class
                    && type != ImporterTopLevel.ImporterGlobalThis.class
                    && type != NativeObject.class) {
                break;
            }
            slot = ((ScriptableObject) object).watch(name);
            // setting an inherited property would add another
            owner = object == top.getGlobalThis() ? (ScriptableObject) object : null;
            if (slot == null && object instanceof ImporterTopLevel.ImporterGlobalThis) {
                Object imported =
                        ((ImporterTopLevel.ImporterGlobalThis) object)
                                .getPackageProperty(name, top.getGlobalThis());
                if (imported != NOT_FOUND) {
                    return new NameLookup(hops, null, 0, outer, null, null, imported, misses);
                }
            }
            object = object.getPrototype();
        }
        return slot == null
                ? new NameLookup(0, null, 0, null, null, null, null, misses)
                : cached(hops, outer, owner, slot, misses);
    }
}
