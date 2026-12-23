package com.microsoft.azure.vmagent.security;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import java.io.Serial;
import java.io.Serializable;

/**
 * The security type of the agents' VMs: standard, trusted launch, or confidential.
 *
 * @see <a href="https://learn.microsoft.com/rest/api/compute/virtual-machines/create-or-update#securitytypes">the
 *     security types</a>
 */
public abstract class SecurityType extends AbstractDescribableImpl<SecurityType> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    // the order of the kinds in the form
    static final int ORDER_STANDARD = 3;
    static final int ORDER_TRUSTED_LAUNCH = 2;
    static final int ORDER_CONFIDENTIAL = 1;

    /**
     * @return the {@code securityType} of the VM's security profile, null for a standard VM, which has none
     */
    @CheckForNull
    public abstract String getAzureSecurityType();

    /**
     * The descriptor of a security type.
     */
    public abstract static class SecurityTypeDescriptor extends Descriptor<SecurityType> {
    }
}
