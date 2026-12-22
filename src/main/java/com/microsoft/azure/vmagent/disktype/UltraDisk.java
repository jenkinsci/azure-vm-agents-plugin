package com.microsoft.azure.vmagent.disktype;

import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import hudson.Extension;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * Ultra Disk disks.
 */
public class UltraDisk extends PerformanceDataDiskType {

    private static final long serialVersionUID = 1L;

    @DataBoundConstructor
    public UltraDisk() {
    }

    @Override
    public String getSku() {
        return DiskSkuTypes.ULTRA_SSD_LRS.toString();
    }

    @Extension(ordinal = DataDiskType.ORDER_ULTRADISK)
    @Symbol("ultraDisk")
    public static class DescriptorImpl extends PerformanceDataDiskTypeDescriptor {
        @Override
        public String getDisplayName() {
            return "Ultra Disk (UltraSSD_LRS)";
        }
    }
}
