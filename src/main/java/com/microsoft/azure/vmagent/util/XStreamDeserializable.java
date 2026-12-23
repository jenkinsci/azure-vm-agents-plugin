package com.microsoft.azure.vmagent.util;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code transient} field that is read from saved configuration, to be converted by {@code readResolve}.
 *
 * <p>Jenkins reads every transient field for now, but skips those without an annotation of this simple name when
 * {@code hudson.util.RobustReflectionConverter.TRANSIENT_FIELD_STRICT_MODE} is set, which a later version is to make
 * the default. Jenkins 2.580 has {@code jenkins.security.XStreamDeserializable}; this one works with older versions
 * too, as Jenkins only looks at the name.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface XStreamDeserializable {
}
