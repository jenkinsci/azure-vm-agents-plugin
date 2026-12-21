package com.microsoft.azure.vmagent.resources;

import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import java.io.Serializable;

/**
 * The storage account of an agent template: a new one, or an existing one.
 */
public abstract class AzureStorageAccount extends AbstractDescribableImpl<AzureStorageAccount>
        implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * @return the name, or null to generate one
     */
    public abstract String getName();

    public abstract static class AzureStorageAccountDescriptor extends Descriptor<AzureStorageAccount> {
    }
}
