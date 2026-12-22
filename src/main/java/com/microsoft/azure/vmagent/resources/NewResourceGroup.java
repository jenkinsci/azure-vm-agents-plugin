package com.microsoft.azure.vmagent.resources;

import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.util.Constants;
import hudson.Extension;
import hudson.Util;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * A resource group created by the plugin if it doesn't exist.
 */
public class NewResourceGroup extends AzureResourceGroup {

    private static final long serialVersionUID = 1L;

    private final String name;

    /**
     * @param name the name, {@value Constants#DEFAULT_RESOURCE_GROUP_NAME} if empty
     */
    @DataBoundConstructor
    public NewResourceGroup(String name) {
        this.name = Util.fixEmptyAndTrim(name) == null ? Constants.DEFAULT_RESOURCE_GROUP_NAME : name.trim();
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof NewResourceGroup that && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(name);
    }

    @Extension(ordinal = 2)
    @Symbol("new")
    public static class DescriptorImpl extends AzureResourceGroupDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.NewResourceGroup_displayName();
        }

        public String getDefaultName() {
            return Constants.DEFAULT_RESOURCE_GROUP_NAME;
        }
    }
}
