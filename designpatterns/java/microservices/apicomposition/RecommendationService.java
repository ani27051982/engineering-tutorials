package microservices.apicomposition;

import java.util.List;

/**
 * Downstream: product recommendations (nice to have). A thrown {@link
 * RuntimeException} means the call failed.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface RecommendationService {

    /**
     * Calls the service.
     *
     * @param userId user id
     * @return recommended skus, possibly empty
     */
    List<String> recommend(String userId);
}
