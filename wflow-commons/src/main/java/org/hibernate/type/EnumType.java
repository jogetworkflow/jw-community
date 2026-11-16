package org.hibernate.type;

import java.io.Serializable;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Properties;
import org.hibernate.HibernateException;
import org.hibernate.MappingException;
import org.hibernate.type.descriptor.WrapperOptions;
import org.hibernate.usertype.EnhancedUserType;
import org.hibernate.usertype.ParameterizedType;

/**
 * Stands in for Hibernate's {@code org.hibernate.type.EnumType}, which Hibernate 7 removed, so that
 * plugin {@code .hbm.xml} mappings written for Hibernate 6 or earlier still load. Plugins such as
 * AI Agent Builder 8.2.x map enum columns like this:
 * <pre>
 *   &lt;property name="status" column="status"&gt;
 *     &lt;type name="org.hibernate.type.EnumType"&gt;
 *       &lt;param name="enumClass"&gt;com.acme.Status&lt;/param&gt;
 *       &lt;param name="useNamed"&gt;true&lt;/param&gt;
 *     &lt;/type&gt;
 *   &lt;/property&gt;
 * </pre>
 * Hibernate resolves the type name through its class loader service, so this class is found without
 * any change to the plugin.
 *
 * <p>It honours the parameters of Hibernate 6.6's class for this {@code hbm.xml} case, with the same
 * column type: {@code enumClass} (required; the enum, looked up through the thread context class loader
 * first, which is the plugin's while its session factory is built); {@code useNamed} (true stores the
 * constant's name in a {@code varchar}, otherwise its ordinal in a {@code tinyint}, or a
 * {@code smallint} for more than 128 constants); and the legacy {@code type}, a JDBC type code that
 * takes precedence over {@code useNamed} (a character type stores the name, any other the ordinal).
 * The annotation-driven case ({@code @Enumerated}) is not handled. It uses JDBC directly rather than
 * Hibernate's internal type SPI.</p>
 *
 * @deprecated Kept only so that existing plugin mappings keep working; map enums with
 * {@code @Enumerated} or a custom {@code UserType} instead.
 */
@Deprecated
public class EnumType<T extends Enum<T>> implements EnhancedUserType<T>, ParameterizedType, Serializable {

    public static final String ENUM = "enumClass";
    public static final String NAMED = "useNamed";
    public static final String TYPE = "type";

    private Class<T> enumClass;
    private boolean isOrdinal;
    private int sqlType;

    public Class<T> getEnumClass() {
        return enumClass;
    }

    public boolean isOrdinal() {
        return isOrdinal;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void setParameterValues(Properties parameters) {
        String enumClassName = parameters.getProperty(ENUM);
        if (enumClassName == null || enumClassName.trim().isEmpty()) {
            throw new MappingException("org.hibernate.type.EnumType requires the '" + ENUM + "' parameter");
        }
        try {
            enumClass = (Class<T>) classForName(enumClassName.trim()).asSubclass(Enum.class);
        } catch (ClassNotFoundException e) {
            throw new HibernateException("Enum class not found: " + enumClassName, e);
        }

        if (parameters.containsKey(TYPE)) {
            sqlType = Integer.parseInt(parameters.getProperty(TYPE).trim());
            isOrdinal = !isCharacterType(sqlType);
        } else {
            // ordinal unless useNamed is true, the default Hibernate 6.6 used for hbm.xml mappings
            isOrdinal = !Boolean.parseBoolean(parameters.getProperty(NAMED, "false").trim());
            if (isOrdinal) {
                sqlType = enumClass.getEnumConstants().length > 128 ? Types.SMALLINT : Types.TINYINT;
            } else {
                sqlType = Types.VARCHAR;
            }
        }
    }

    /** The thread context class loader first, as Hibernate 6.6 did, then this class's loader. */
    private static Class<?> classForName(String name) throws ClassNotFoundException {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader != null) {
            try {
                return Class.forName(name, true, classLoader);
            } catch (ClassNotFoundException e) {
                // fall back to this class's loader
            }
        }
        return Class.forName(name, true, EnumType.class.getClassLoader());
    }

    private static boolean isCharacterType(int sqlType) {
        switch (sqlType) {
            case Types.CHAR:
            case Types.VARCHAR:
            case Types.LONGVARCHAR:
            case Types.NCHAR:
            case Types.NVARCHAR:
            case Types.LONGNVARCHAR:
            case Types.CLOB:
            case Types.NCLOB:
                return true;
            default:
                return false;
        }
    }

    @Override
    public int getSqlType() {
        return sqlType;
    }

    @Override
    public Class<T> returnedClass() {
        return enumClass;
    }

    @Override
    public boolean equals(T x, T y) {
        return x == y;
    }

    @Override
    public int hashCode(T x) {
        return x == null ? 0 : x.hashCode();
    }

    @Override
    public T nullSafeGet(ResultSet rs, int position, WrapperOptions options) throws SQLException {
        if (isOrdinal) {
            int ordinal = rs.getInt(position);
            if (rs.wasNull()) {
                return null;
            }
            T[] constants = enumClass.getEnumConstants();
            if (ordinal < 0 || ordinal >= constants.length) {
                throw new HibernateException("Unknown ordinal " + ordinal + " for enum " + enumClass.getName());
            }
            return constants[ordinal];
        }
        String name = rs.getString(position);
        if (name == null) {
            return null;
        }
        return Enum.valueOf(enumClass, name.trim());
    }

    @Override
    public void nullSafeSet(PreparedStatement st, T value, int index, WrapperOptions options) throws SQLException {
        if (value == null) {
            st.setNull(index, sqlType);
        } else if (isOrdinal) {
            st.setInt(index, value.ordinal());
        } else {
            st.setString(index, value.name());
        }
    }

    @Override
    public T deepCopy(T value) {
        return value;
    }

    @Override
    public boolean isMutable() {
        return false;
    }

    @Override
    public Serializable disassemble(T value) {
        return value;
    }

    @Override
    @SuppressWarnings("unchecked")
    public T assemble(Serializable cached, Object owner) {
        return (T) cached;
    }

    @Override
    public T replace(T original, T target, Object owner) {
        return original;
    }

    @Override
    public String toSqlLiteral(T value) {
        return isOrdinal ? Integer.toString(value.ordinal()) : "'" + value.name() + "'";
    }

    @Override
    public String toString(T value) {
        return value == null ? null : value.name();
    }

    @Override
    public T fromStringValue(CharSequence sequence) {
        return sequence == null ? null : Enum.valueOf(enumClass, sequence.toString().trim());
    }
}
