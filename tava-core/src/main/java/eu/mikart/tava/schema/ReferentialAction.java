package eu.mikart.tava.schema;

/** Referential action performed by a foreign key when a referenced row is updated or deleted. */
public enum ReferentialAction {
    /** Rejects the update or delete when referencing rows exist (standard default). */
    NO_ACTION("NO ACTION"),
    /** Rejects the update or delete immediately when referencing rows exist. */
    RESTRICT("RESTRICT"),
    /** Propagates the delete or update to referencing rows. */
    CASCADE("CASCADE"),
    /** Sets referencing columns to {@code NULL}. */
    SET_NULL("SET NULL"),
    /** Sets referencing columns to their default value. */
    SET_DEFAULT("SET DEFAULT");

    private final String sql;

    ReferentialAction(String sql) {
        this.sql = sql;
    }

    /**
     * Returns the SQL clause token for this action.
     *
     * @return SQL referential action keyword
     */
    public String sql() {
        return sql;
    }
}
