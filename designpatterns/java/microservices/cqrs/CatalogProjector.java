package microservices.cqrs;

import java.util.List;

/**
 * Copies new events from the write model's log into the read model.
 *
 * <p>The read side is eventually consistent: it only changes when {@link #project()} runs. Here
 * that step is explicit so tests can observe a stale read; in production a background worker runs
 * it continuously.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogProjector {

    private final CatalogWriteModel writeModel;
    private final ProductListView view;

    /**
     * Creates the projector.
     *
     * @param writeModel where events come from
     * @param view where they go
     */
    public CatalogProjector(CatalogWriteModel writeModel, ProductListView view) {
        this.writeModel = writeModel;
        this.view = view;
    }

    /**
     * Applies every event after the view's checkpoint. Reading from the checkpoint, not from the
     * start, is what makes a second call apply nothing.
     *
     * @return how many events were applied
     */
    public int project() {
        List<CatalogEvent> events = writeModel.eventsAfter(view.checkpoint());
        events.forEach(view::apply);
        return events.size();
    }

    /**
     * How far the view is behind.
     *
     * @return number of events not applied yet
     */
    public long lag() {
        return writeModel.lastPosition() - view.checkpoint();
    }
}
