package com.tutorials.controlplane.control;

/**
 * What an operator may do. Each role may also do what the ones before it may.
 *
 * @author Animesh Kumar Dubey
 */
public enum Role {
    /** Looks at things. */
    VIEWER,
    /** Prepares changes. */
    EDITOR,
    /** Makes changes real, and takes them back. */
    PUBLISHER
}
