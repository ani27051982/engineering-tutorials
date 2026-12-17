package microservices.apicomposition;

/**
 * Downstream: user profiles. A thrown {@link RuntimeException} means the call
 * failed.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface UserService {

    /**
     * Calls the service.
     *
     * @param userId user id
     * @return the user
     */
    User getUser(String userId);
}
