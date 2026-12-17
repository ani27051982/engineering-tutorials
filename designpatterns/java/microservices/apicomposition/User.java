package microservices.apicomposition;

/**
 * A customer, owned by the user service.
 *
 * @param id user id
 * @param name display name
 *
 * @author Animesh Kumar Dubey
 */
public record User(String id, String name) {
}
