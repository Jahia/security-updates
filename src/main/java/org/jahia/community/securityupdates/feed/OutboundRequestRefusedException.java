package org.jahia.community.securityupdates.feed;

import java.net.UnknownHostException;

/**
 * A store request refused by the module's own outbound screening (Jahia before 8.2.3.6), because its host resolves to
 * an internal address. An {@link UnknownHostException}, like Jahia's {@code SsrfBlockedException}, so that the HTTP
 * client fails the connection the same way; {@code StoreClient} tells it apart from a host that does not resolve.
 */
public class OutboundRequestRefusedException extends UnknownHostException {

    private static final long serialVersionUID = 1L;

    public OutboundRequestRefusedException(String message) {
        super(message);
    }

    OutboundRequestRefusedException(String message, Throwable cause) {
        super(message);
        initCause(cause);
    }
}
