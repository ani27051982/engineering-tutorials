package com.tutorials.springboot2.autoconfig;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the ISBN auto-configuration, bound from {@code tutorial.isbn.*}.
 *
 * <p>This one uses classic JavaBean (setter) binding, which is what most Boot 2 auto-configurations
 * use; compare it with the constructor binding in {@code config.CatalogProperties}.
 *
 * @author Animesh Kumar Dubey
 */
@ConfigurationProperties(prefix = "tutorial.isbn")
public class IsbnProperties {

    /** Whether the auto-configuration registers an {@link IsbnValidator} at all. */
    private boolean enabled = true;

    /** Whether the validator checks the ISBN check digit. */
    private boolean verifyChecksum = true;

    /** @return whether the auto-configuration is active */
    public boolean isEnabled() {
        return enabled;
    }

    /** @param enabled whether the auto-configuration is active */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** @return whether check digits are verified */
    public boolean isVerifyChecksum() {
        return verifyChecksum;
    }

    /** @param verifyChecksum whether check digits are verified */
    public void setVerifyChecksum(boolean verifyChecksum) {
        this.verifyChecksum = verifyChecksum;
    }
}
