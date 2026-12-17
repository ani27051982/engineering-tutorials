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

    /**
     * Runnable demo of the CQRS lesson: commands go to the write model, which validates them and
     * records events; the read side (a denormalised list per category) only changes when the
     * projector applies those events, so it is briefly stale and {@code lag()} says by how much.
     * A rejected command records no event.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.cqrs.CatalogProjector}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== CQRS: write model, projector, list view ==");
        CatalogWriteModel catalog = new CatalogWriteModel();
        ProductListView view = new ProductListView();
        CatalogProjector projector = new CatalogProjector(catalog, view);
        catalog.createProduct("p1", "Mug", "kitchen", 1200);
        catalog.createProduct("p2", "Kettle", "kitchen", 3500);
        catalog.adjustStock("p1", 10);
        // Eventual consistency: the query side has not seen the events yet.
        System.out.println("3 commands, before project -> kitchen " + view.listCategory("kitchen") + ", lag " + projector.lag());
        System.out.println("project() -> applied " + projector.project() + ", lag " + projector.lag());
        System.out.println("kitchen -> " + view.listCategory("kitchen"));
        catalog.changePrice("p2", 2999);
        catalog.createProduct("p3", "Lamp", "living", 4500);
        System.out.println("changePrice(p2), createProduct(p3), project() -> applied " + projector.project()
                + ", categories " + view.categories() + ", checkpoint " + view.checkpoint());
        System.out.println("kitchen -> " + view.listCategory("kitchen"));
        System.out.println("project() with nothing new -> applied " + projector.project());
        try {
            catalog.changePrice("p1", 0);
        } catch (CommandRejectedException e) {
            System.out.println("changePrice(p1, 0) -> error: " + e.getMessage() + "; lastPosition still "
                    + catalog.lastPosition());
        }
    }
}
