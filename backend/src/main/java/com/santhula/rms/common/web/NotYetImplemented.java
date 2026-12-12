package com.santhula.rms.common.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a controller method that exists only because its generated {@code *Api} interface requires it, while the
 * operation is still being built during a milestone. It answers 501 NOT_IMPLEMENTED. PermissionContractTest treats
 * it as not implemented, so the operation must stay listed in not-yet-implemented-operations.txt; remove the
 * annotation (and the list entry) when the method is written.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface NotYetImplemented {
}
