package com.microsoft.azure.vmagent.resources;

import com.microsoft.azure.vmagent.Messages;
import hudson.RelativePath;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import java.io.Serializable;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * The storage account of an agent template: a new one, or an existing one.
 */
public abstract class AzureStorageAccount extends AbstractDescribableImpl<AzureStorageAccount>
        implements Serializable {

    private static final long serialVersionUID = 1L;

    private boolean useEntraId;

    /**
     * @return the name, or null to generate one
     */
    public abstract String getName();

    /**
     * @return a copy of the storage account, so that changing one does not change the other
     */
    public AzureStorageAccount copy() {
        return (AzureStorageAccount) Jenkins.XSTREAM2.fromXML(Jenkins.XSTREAM2.toXML(this));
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

    public abstract static class AzureStorageAccountDescriptor extends Descriptor<AzureStorageAccount> {

        @POST
        public FormValidation doCheckUseEntraId(
                @QueryParameter boolean value, @RelativePath("..") @QueryParameter boolean userAssignedIdentity) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }
            if (value && !userAssignedIdentity) {
                return FormValidation.error(Messages.AzureVMAgentTemplate_EntraIdNeedsUami());
            }
            return FormValidation.ok();
        }
    }
}
