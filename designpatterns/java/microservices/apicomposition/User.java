package microservices.apicomposition;

/**
 * A customer, owned by the user service.
 *
 * @param id user id
 * @param name display name
 */
public record User(String id, String name) {
}
