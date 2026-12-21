package com.microsoft.azure.vmagent.resources;

import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import java.io.Serializable;

/**
 * The resource group of a cloud: one the plugin creates, or an existing one.
 */
public abstract class AzureResourceGroup extends AbstractDescribableImpl<AzureResourceGroup>
        implements Serializable {

    private static final long serialVersionUID = 1L;

    public abstract String getName();

    public abstract static class AzureResourceGroupDescriptor extends Descriptor<AzureResourceGroup> {
    }
}
