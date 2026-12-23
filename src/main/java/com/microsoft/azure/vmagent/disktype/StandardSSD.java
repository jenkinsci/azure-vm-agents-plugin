package com.microsoft.azure.vmagent.disktype;

import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import com.azure.resourcemanager.compute.models.DiskStorageAccountTypes;
import hudson.Extension;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * Standard SSD disks.
 */
public class StandardSSD extends ZoneRedundantDataDiskType {

    private static final long serialVersionUID = 1L;

    @DataBoundConstructor
    public StandardSSD() {
    }

    @Override
    public String getSku() {
        return isZoneRedundant() ? DiskStorageAccountTypes.STANDARD_SSD_ZRS.toString()
                : DiskSkuTypes.STANDARD_SSD_LRS.toString();
    }

    @Extension(ordinal = DataDiskType.ORDER_STANDARDSSD)
    @Symbol("standardSSD")
    public static class DescriptorImpl extends CachedDataDiskTypeDescriptor {
        @Override
        public String getDisplayName() {
            return "Standard SSD";
        }
    }
}
