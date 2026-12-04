package com.rentease.http;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Access rules for an API handler (like the Node backend's endpoint() options). Every API
 * handler needs a signed-in user unless isPublic is true; `roles` limits it further.
 * Checked in this order: signed in (401), role (403), then HTTP method (405).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface Endpoint {
    String[] roles() default {};

    boolean isPublic() default false;

    /** Accepts multipart/form-data with files (currently profile photos and payment receipts). */
    boolean uploads() default false;
}
