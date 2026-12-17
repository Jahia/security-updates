package org.jahia.services.notification;

import java.net.UnknownHostException;

/**
 * Test double of the class that Jahia 8.2.3.6 and later ship, absent from the Jahia 8.2.2.0 API the module compiles
 * against. The module recognises its exception by name, and detects the class to know that Jahia screens outbound
 * requests itself.
 */
public class SsrfProtectionDnsResolver {

    /** Same name and super class as Jahia's. */
    public static class SsrfBlockedException extends UnknownHostException {
        private static final long serialVersionUID = 1L;

        public SsrfBlockedException(String message) {
            super(message);
        }
    }
}
