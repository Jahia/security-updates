package org.jahia.community.securityupdates.api;

/**
 * OSGi service that gives the security updates of the modules installed on this Jahia node.
 */
public interface SecurityUpdates {

    /**
     * Reads the report of the last check. It starts no check and calls no store.
     *
     * @return the report, never null
     */
    SecurityUpdatesReport getReport();
}
