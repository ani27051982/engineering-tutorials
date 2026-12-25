package com.tutorials.controlplane.store;

import java.util.List;
import java.util.Optional;

/**
 * The only thing that both planes share: named objects, without any logic. S3 and its relatives
 * can do all of this.
 *
 * @author Animesh Kumar Dubey
 */
public interface ObjectStore {

    /**
     * Reads an object.
     *
     * @param name its name
     * @return the object, empty if there is none
     * @throws StoreException if the store does not answer
     */
    Optional<StoredObject> get(String name) throws StoreException;

    /**
     * Writes an object, whether it is there or not. If the writer dies in the middle, half an object
     * may stay behind. S3 is better than that, a shared folder is not. The publisher counts on the worse one.
     *
     * @param name  its name
     * @param bytes the content
     * @throws StoreException if the store does not answer
     */
    void put(String name, byte[] bytes) throws StoreException;

    /**
     * Replaces an object in one step, but only if nobody else has done so in the meantime. For small objects.
     *
     * @param name  its name
     * @param bytes the new content
     * @param tag   the tag of the content to replace, or null if there must be no object yet
     * @return false if the object has another tag now; nothing was changed
     * @throws StoreException if the store does not answer
     */
    boolean putIf(String name, byte[] bytes, String tag) throws StoreException;

    /**
     * Lists objects.
     *
     * @param prefix how their names begin
     * @return the names, sorted
     * @throws StoreException if the store does not answer
     */
    List<String> list(String prefix) throws StoreException;

    /**
     * Removes an object, if it is there.
     *
     * @param name its name
     * @throws StoreException if the store does not answer
     */
    void delete(String name) throws StoreException;
}
