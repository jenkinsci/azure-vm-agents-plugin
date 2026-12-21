package com.microsoft.azure.vmagent.resources;

import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.resources.models.ResourceGroup;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.jenkins.credentials.AzureResourceManagerCache;
import hudson.Extension;
import hudson.RelativePath;
import hudson.Util;
import hudson.util.ListBoxModel;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * A resource group that already exists.
 */
public class ExistingResourceGroup extends AzureResourceGroup {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = Logger.getLogger(ExistingResourceGroup.class.getName());

    private final String name;

    @DataBoundConstructor
    public ExistingResourceGroup(String name) {
        this.name = Util.fixEmptyAndTrim(name);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof ExistingResourceGroup that && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(name);
    }

    @Extension(ordinal = 1)
    @Symbol("existing")
    public static class DescriptorImpl extends AzureResourceGroupDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.ExistingResourceGroup_displayName();
        }

        @POST
        public ListBoxModel doFillNameItems(@RelativePath("..") @QueryParameter String azureCredentialsId) {
            Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);
            ListBoxModel model = new ListBoxModel();
            model.add("--- Select Resource Group ---", "");
            if (StringUtils.isBlank(azureCredentialsId)) {
                return model;
            }
            try {
                AzureResourceManager azureClient = AzureResourceManagerCache.get(azureCredentialsId);
                if (azureClient == null) {
                    return model;
                }
                Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                for (ResourceGroup resourceGroup : azureClient.resourceGroups().list()) {
                    names.add(resourceGroup.name());
                }
                names.forEach(model::add);
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Cannot list resource groups: ", e);
            }
            return model;
        }
    }
}
