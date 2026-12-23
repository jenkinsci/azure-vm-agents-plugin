package com.microsoft.azure.vmagent.osdisk;

import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import com.microsoft.azure.vmagent.Messages;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.Util;
import hudson.util.ListBoxModel;
import java.io.Serial;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.verb.POST;

/**
 * A managed OS disk, kept while the VM is stopped.
 */
public class ManagedOSDisk extends OSDisk {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * The disk's type, such as {@code Premium_LRS}; null for the template's storage account type.
     */
    private String storageAccountType;

    @DataBoundConstructor
    public ManagedOSDisk() {
    }

    @CheckForNull
    public String getStorageAccountType() {
        return storageAccountType;
    }

    @DataBoundSetter
    public void setStorageAccountType(String storageAccountType) {
        this.storageAccountType = Util.fixEmptyAndTrim(storageAccountType);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ManagedOSDisk other && getSize() == other.getSize()
                && Objects.equals(storageAccountType, other.storageAccountType);
    }

    @Override
    public int hashCode() {
        return Objects.hash(getSize(), storageAccountType);
    }

    @Extension(ordinal = OSDisk.ORDER_MANAGED)
    @Symbol("managed")
    public static class DescriptorImpl extends OSDiskDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.OS_Disk_Managed();
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // a fixed list
        public ListBoxModel doFillStorageAccountTypeItems() {
            ListBoxModel model = new ListBoxModel();
            model.add(Messages.OS_Disk_Storage_Account_Type_Default(), "");
            model.add(DiskSkuTypes.STANDARD_LRS.toString());
            model.add(DiskSkuTypes.STANDARD_SSD_LRS.toString());
            model.add(DiskSkuTypes.PREMIUM_LRS.toString());
            return model;
        }
    }
}
