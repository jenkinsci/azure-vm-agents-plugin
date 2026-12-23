package com.microsoft.azure.vmagent.security;

import com.microsoft.azure.vmagent.Messages;
import hudson.Extension;
import java.io.Serial;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * A trusted launch VM, with secure boot and a vTPM.
 */
public class TrustedLaunch extends SecurityType {

    @Serial
    private static final long serialVersionUID = 1L;

    @DataBoundConstructor
    public TrustedLaunch() {
    }

    @Override
    public String getAzureSecurityType() {
        return "TrustedLaunch";
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof TrustedLaunch;
    }

    @Override
    public int hashCode() {
        return TrustedLaunch.class.hashCode();
    }

    @Extension(ordinal = ORDER_TRUSTED_LAUNCH)
    @Symbol("trustedLaunch")
    public static class DescriptorImpl extends SecurityTypeDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.Security_Type_Trusted_Launch();
        }
    }
}
