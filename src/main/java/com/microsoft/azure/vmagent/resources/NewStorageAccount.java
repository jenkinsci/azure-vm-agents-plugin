package com.microsoft.azure.vmagent.resources;

import com.microsoft.azure.vmagent.Messages;
import hudson.Extension;
import hudson.Util;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * A storage account created by the plugin if it doesn't exist.
 */
public class NewStorageAccount extends AzureStorageAccount {

    private static final long serialVersionUID = 1L;

    private final String name;

    /**
     * @param name the name, or null to generate one from the resource group and template names
     */
    @DataBoundConstructor
    public NewStorageAccount(String name) {
        this.name = Util.fixEmptyAndTrim(name);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof NewStorageAccount that && isUseEntraId() == that.isUseEntraId()
                && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, isUseEntraId());
    }

    @Extension(ordinal = 2)
    @Symbol("new")
    public static class DescriptorImpl extends AzureStorageAccountDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.NewStorageAccount_displayName();
        }
    }
}
