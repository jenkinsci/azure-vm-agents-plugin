package com.microsoft.azure.vmagent.disktype;

import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import com.azure.resourcemanager.compute.models.DiskStorageAccountTypes;
import hudson.Extension;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * Premium SSD disks.
 */
public class PremiumSSD extends ZoneRedundantDataDiskType {

    private static final long serialVersionUID = 1L;

    @DataBoundConstructor
    public PremiumSSD() {
    }

    @Override
    public String getSku() {
        return isZoneRedundant() ? DiskStorageAccountTypes.PREMIUM_ZRS.toString() : DiskSkuTypes.PREMIUM_LRS.toString();
    }

    @Extension(ordinal = DataDiskType.ORDER_PREMIUMSSD)
    @Symbol("premiumSSD")
    public static class DescriptorImpl extends CachedDataDiskTypeDescriptor {
        @Override
        public String getDisplayName() {
            return "Premium SSD";
        }
    }
}
