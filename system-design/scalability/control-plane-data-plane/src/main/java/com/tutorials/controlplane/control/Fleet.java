package com.tutorials.controlplane.control;

import com.tutorials.controlplane.data.Report;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.StoreException;
import java.util.ArrayList;
import java.util.List;

/**
 * What the control plane knows about the data servers. Each of them writes a report into the
 * object store now and then. Nobody waits for these reports. Without them the control plane is
 * blind, and the customers notice nothing.
 *
 * @author Animesh Kumar Dubey
 */
public final class Fleet {

    private final ObjectStore store;

    /**
     * Creates the view.
     *
     * @param store where the reports are
     */
    public Fleet(ObjectStore store) {
        this.store = store;
    }

    /**
     * Reads all reports.
     *
     * @return the ones that can be read, by name of the server; empty if the store does not answer
     */
    public List<Report> reports() {
        List<Report> out = new ArrayList<>();
        try {
            for (String name : store.list(Report.PREFIX)) {
                store.get(name).flatMap(o -> Report.parse(o.bytes())).ifPresent(out::add);
            }
        } catch (StoreException e) {
            // What we have so far is fine: a decision is only made on enough reports.
        }
        return out;
    }
}
