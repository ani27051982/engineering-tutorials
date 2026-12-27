package microservices.backendforfrontend;

import java.util.ArrayList;
import java.util.List;

/**
 * The general-purpose product domain service shared by every client. It knows nothing about
 * screens: it returns whole {@link Product}s and leaves shaping to the backends for frontends.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogService {

    private final List<Product> products;

    /**
     * Creates the service.
     *
     * @param products the catalog, in the order lists and related items use
     */
    public CatalogService(List<Product> products) {
        this.products = List.copyOf(products);
    }

    /**
     * Number of products.
     *
     * @return the count
     */
    public int count() {
        return products.size();
    }

    /**
     * A slice of the catalog.
     *
     * @param offset first index
     * @param limit maximum number of products
     * @return products {@code offset .. offset + limit}, empty past the end
     */
    public List<Product> listProducts(long offset, int limit) {
        if (offset >= products.size()) {
            return List.of();
        }
        return products.subList((int) offset, (int) Math.min(products.size(), offset + limit));
    }

    /**
     * One product.
     *
     * @param id product id
     * @return the product
     * @throws UnknownProductException if no product has this id
     */
    public Product getProduct(String id) {
        for (Product p : products) {
            if (p.id().equals(id)) {
                return p;
            }
        }
        throw new UnknownProductException("unknown product " + id);
    }

    /**
     * Products of the same category, in catalog order, the product itself excluded.
     *
     * @param id product id
     * @param limit maximum number returned
     * @return related products
     * @throws UnknownProductException if no product has this id
     */
    public List<Product> relatedProducts(String id, int limit) {
        Product product = getProduct(id);
        List<Product> out = new ArrayList<>();
        for (Product p : products) {
            if (out.size() == limit) {
                break;
            }
            if (p.category().equals(product.category()) && !p.id().equals(id)) {
                out.add(p);
            }
        }
        return out;
    }
}
