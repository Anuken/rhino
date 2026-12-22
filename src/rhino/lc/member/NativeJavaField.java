package rhino.lc.member;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import rhino.lc.ReflectUtils;
import rhino.lc.type.TypeInfo;
import rhino.lc.type.TypeInfoFactory;

/**
 * @author ZZZank
 */
public final class NativeJavaField {
    private final Field field;
    private final boolean isFinal;
    private final TypeInfo type;
    private final boolean generic;

    /** What interpreted code uses to access this field, created on first use. */
    public volatile Object accessor;

    public NativeJavaField(Field field, TypeInfoFactory typeFactory) {
        this.field = field;
        this.isFinal = Modifier.isFinal(field.getModifiers());
        TypeInfo type;
        boolean generic;
        try {
            var genericType = field.getGenericType();
            type = typeFactory.create(genericType);
            generic = !(genericType instanceof Class);
        } catch (RuntimeException | LinkageError | AssertionError e) {
            ExecutableBox.genericFailed(field, e);
            type = typeFactory.create(field.getType());
            generic = false;
        }
        this.type = type;
        this.generic = generic;
        ReflectUtils.skipAccessCheck(field, field);
    }

    public Field raw() {
        return field;
    }

    public TypeInfo type() {
        return type;
    }

    /** Whether the declared type uses type parameters, so that it can depend on the owner type. */
    public boolean isGeneric() {
        return generic;
    }

    public Object get(Object javaObject) throws IllegalAccessException {
        return field.get(javaObject);
    }

    /** Note: will do nothing when called on a final field */
    public void set(Object javaObject, Object value) throws IllegalAccessException {
        if (isFinal) {
            // treat Java final the same as JavaScript [[READONLY]]
            return;
        }
        field.set(javaObject, value);
    }
}
