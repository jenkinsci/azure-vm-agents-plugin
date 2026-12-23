package com.microsoft.azure.vmagent.security;

import com.microsoft.azure.vmagent.Messages;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import java.io.Serial;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * A VM without secure boot or a vTPM. A template keeps none rather than this.
 */
public class StandardSecurity extends SecurityType {

    @Serial
    private static final long serialVersionUID = 1L;

    @DataBoundConstructor
    public StandardSecurity() {
    }

    @CheckForNull
    @Override
    public String getAzureSecurityType() {
        return null;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof StandardSecurity;
    }

    @Override
    public int hashCode() {
        return StandardSecurity.class.hashCode();
    }

    @Extension(ordinal = ORDER_STANDARD)
    @Symbol("standard")
    public static class DescriptorImpl extends SecurityTypeDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.Security_Type_Standard();
        }
    }
}
