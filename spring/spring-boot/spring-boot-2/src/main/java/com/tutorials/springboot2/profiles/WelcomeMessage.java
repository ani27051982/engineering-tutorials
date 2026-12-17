package com.tutorials.springboot2.profiles;

/**
 * A message whose implementation depends on the active Spring profile.
 *
 * <p>Code depends on this interface only; {@link ProfileConfiguration} decides which implementation
 * exists at runtime. That is the usual way to swap behaviour per environment (e.g. a fake mail
 * sender locally, a real one in production) without {@code if (env == ...)} checks in the code.
 *
 * @author Animesh Kumar Dubey
 */
public interface WelcomeMessage {

    /**
     * @return the text shown to visitors
     */
    String text();
}
