package com.microsoft.azure.vmagent.resources;

import com.azure.core.http.rest.PagedIterable;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.storage.models.StorageAccount;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.jenkins.credentials.AzureResourceManagerCache;
import hudson.Extension;
import hudson.RelativePath;
import hudson.Util;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * A storage account in the cloud's resource group.
 */
public class ExistingStorageAccount extends AzureStorageAccount {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = Logger.getLogger(ExistingStorageAccount.class.getName());

    private final String name;

    private boolean useEntraId;

    @DataBoundConstructor
    public ExistingStorageAccount(String name) {
        this.name = Util.fixEmptyAndTrim(name);
    }

    @Override
    public String getName() {
        return name;
    }

    /**
     * @return whether to access the storage account with the template's user assigned managed identity
     */
    public boolean isUseEntraId() {
        return useEntraId;
    }

    @DataBoundSetter
    public void setUseEntraId(boolean useEntraId) {
        this.useEntraId = useEntraId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof ExistingStorageAccount that && useEntraId == that.useEntraId
                && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, useEntraId);
    }

    @Extension(ordinal = 1)
    @Symbol("existing")
    public static class DescriptorImpl extends AzureStorageAccountDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.ExistingStorageAccount_displayName();
        }

        @POST
        public ListBoxModel doFillNameItems(
                @RelativePath("..") @QueryParameter("cloudName") String cloudName,
                @RelativePath("..") @QueryParameter String storageAccountType) {
            Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);
            ListBoxModel model = new ListBoxModel();
            AzureVMCloud cloud = Jenkins.get().getCloud(cloudName) instanceof AzureVMCloud c ? c : null;
            if (cloud == null || StringUtils.isBlank(cloud.getAzureCredentialsId())) {
                return model;
            }
            try {
                AzureResourceManager azureClient = AzureResourceManagerCache.get(cloud.getAzureCredentialsId());
                if (azureClient == null) {
                    return model;
                }
                PagedIterable<StorageAccount> storageAccounts =
                        azureClient.storageAccounts().listByResourceGroup(cloud.getResourceGroupName());
                for (StorageAccount storageAccount : storageAccounts) {
                    if (storageAccount.skuType().name().toString().equalsIgnoreCase(storageAccountType)) {
                        model.add(storageAccount.name());
                    }
                }
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Cannot list storage accounts: ", e);
            }
            return model;
        }

        @POST
        public FormValidation doCheckUseEntraId(
                @QueryParameter boolean value, @RelativePath("..") @QueryParameter boolean enableUAMI) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }
            if (value && !enableUAMI) {
                return FormValidation.error(Messages.AzureVMAgentTemplate_EntraIdNeedsUami());
            }
            return FormValidation.ok();
        }
    }
}
