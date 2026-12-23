package com.microsoft.azure.vmagent.disktype;

import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import hudson.Extension;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * Standard HDD disks.
 */
public class StandardHDD extends CachedDataDiskType {

    private static final long serialVersionUID = 1L;

    @DataBoundConstructor
    public StandardHDD() {
    }

    @Override
    public String getSku() {
        return DiskSkuTypes.STANDARD_LRS.toString();
    }

    @Extension(ordinal = DataDiskType.ORDER_STANDARDHDD)
    @Symbol("standardHDD")
    public static class DescriptorImpl extends CachedDataDiskTypeDescriptor {
        @Override
        public String getDisplayName() {
            return "Standard HDD (Standard_LRS)";
        }
    }
}
