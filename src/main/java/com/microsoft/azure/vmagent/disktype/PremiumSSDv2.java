package com.microsoft.azure.vmagent.disktype;

import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import hudson.Extension;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * Premium SSD v2 disks.
 */
public class PremiumSSDv2 extends PerformanceDataDiskType {

    private static final long serialVersionUID = 1L;

    @DataBoundConstructor
    public PremiumSSDv2() {
    }

    @Override
    public String getSku() {
        return DiskSkuTypes.PREMIUM_V2_LRS.toString();
    }

    @Extension(ordinal = DataDiskType.ORDER_PREMIUMSSDV2)
    @Symbol("premiumSSDv2")
    public static class DescriptorImpl extends PerformanceDataDiskTypeDescriptor {
        @Override
        public String getDisplayName() {
            return "Premium SSD v2 (PremiumV2_LRS)";
        }
    }
}
