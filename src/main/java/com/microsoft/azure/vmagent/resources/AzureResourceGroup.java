package com.microsoft.azure.vmagent.resources;

import hudson.model.Describable;
import hudson.model.Descriptor;
import java.io.Serializable;

/**
 * The resource group of a cloud: one the plugin creates, or an existing one.
 */
public abstract class AzureResourceGroup implements Describable<AzureResourceGroup>, Serializable {

    private static final long serialVersionUID = 1L;

    public abstract String getName();

    public abstract static class AzureResourceGroupDescriptor extends Descriptor<AzureResourceGroup> {
    }
}
