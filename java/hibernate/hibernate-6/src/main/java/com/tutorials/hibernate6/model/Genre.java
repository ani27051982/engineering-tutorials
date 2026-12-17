package com.tutorials.hibernate6.model;

/**
 * The genre of a {@link Book}, stored as its name (see {@code @Enumerated(EnumType.STRING)} on
 * {@link Book#getGenre()}).
 *
 * <p>Why not the default, {@code EnumType.ORDINAL}? The ordinal is the position in this list, so
 * inserting a constant in the middle (or reordering) silently changes the meaning of every row
 * already in the database. Names survive reordering; only renaming needs a data migration.
 *
 * @author Animesh Kumar Dubey
 */
public enum Genre {
    /** Novels and stories. */
    FICTION,
    /** Natural sciences. */
    SCIENCE,
    /** History and society. */
    HISTORY,
    /** Software development. */
    PROGRAMMING
}
