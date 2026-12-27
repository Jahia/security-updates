package org.jahia.community.securityupdates.api;

import java.util.List;
import java.util.Objects;

/**
 * An installed module with known security issues, and the version that fixes them. Immutable.
 */
public final class SecurityUpdate {

    private final String moduleName;
    private final String groupId;
    private final String installedVersion;
    private final String fixedVersion;
    private final boolean jahiaAdvisory;
    private final List<String> advisories;

    public SecurityUpdate(String moduleName, String groupId, String installedVersion, String fixedVersion,
                          boolean jahiaAdvisory, List<String> advisories) {
        this.moduleName = Objects.requireNonNull(moduleName, "moduleName");
        this.groupId = groupId;
        this.installedVersion = installedVersion;
        this.fixedVersion = fixedVersion;
        this.jahiaAdvisory = jahiaAdvisory;
        this.advisories = List.copyOf(advisories);
    }

    /** @return the symbolic name of the module */
    public String getModuleName() {
        return moduleName;
    }

    /** @return the Maven groupId of the module, or null when it is not known */
    public String getGroupId() {
        return groupId;
    }

    /** @return the version that the last check found on this node; the module can have changed since */
    public String getInstalledVersion() {
        return installedVersion;
    }

    /**
     * @return the smallest version that fixes every issue of this update. It can require a later Jahia than the one of
     * this server: check it before an installation.
     */
    public String getFixedVersion() {
        return fixedVersion;
    }

    /** @return true for the advisories of a store feed, whoever runs that store, false for versions that the owner of the module flagged on the store */
    public boolean isJahiaAdvisory() {
        return jahiaAdvisory;
    }

    /** @return the ids of the advisories or of the owner reports, the most severe first; a long list is cut */
    public List<String> getAdvisories() {
        return advisories;
    }
}
