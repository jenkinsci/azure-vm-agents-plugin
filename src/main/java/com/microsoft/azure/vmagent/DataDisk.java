package com.microsoft.azure.vmagent;

import com.azure.resourcemanager.compute.models.CachingTypes;
import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import com.azure.resourcemanager.storage.models.SkuName;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.model.Describable;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;

import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

import java.io.Serializable;

public class DataDisk implements Describable<DataDisk>, Serializable {

    private static final long serialVersionUID = -9077525603499087689L;

    private final int diskSize;
    private final String diskCache;
    private final String storageAccountType;

    @DataBoundConstructor
    public DataDisk(int diskSize, String diskCache, String storageAccountType) {
        this.diskSize = diskSize;
        this.diskCache = diskCache;
        this.storageAccountType = storageAccountType;
    }

    public int getDiskSize() {
        return this.diskSize;
    }

    public String getDiskCache() {
        return StringUtils.isBlank(this.diskCache) ? CachingTypes.NONE.toString() : this.diskCache;
    }

    public String getStorageAccountType() {
        return StringUtils.isBlank(this.storageAccountType) ? SkuName.STANDARD_LRS.toString() : this.storageAccountType;
    }

    /** Read-write IOPS of a Premium SSD v2 or Ultra disk; null for the default for its size. */
    private Integer iops;

    /** Read-write throughput in MB/s of a Premium SSD v2 or Ultra disk; null for the default for its size. */
    private Integer throughputMBps;

    @CheckForNull
    public Integer getIops() {
        return iops;
    }

    @DataBoundSetter
    public void setIops(Integer iops) {
        this.iops = iops == null || iops <= 0 ? null : iops;
    }

    @CheckForNull
    public Integer getThroughputMBps() {
        return throughputMBps;
    }

    @DataBoundSetter
    public void setThroughputMBps(Integer throughputMBps) {
        this.throughputMBps = throughputMBps == null || throughputMBps <= 0 ? null : throughputMBps;
    }

    /**
     * @return whether the disk sets its own performance, which a VM can only do for a disk created on its own and
     *     attached
     */
    public boolean hasPerformance() {
        return isUncached(getStorageAccountType()) && (iops != null || throughputMBps != null);
    }

    /**
     * @return whether the disk is an Ultra disk, which the VM must be enabled for
     */
    public boolean isUltra() {
        return DiskSkuTypes.ULTRA_SSD_LRS.toString().equalsIgnoreCase(getStorageAccountType());
    }

    /**
     * @return the caching to deploy: Premium SSD v2 and Ultra disks support none
     */
    public String getDeployedDiskCache() {
        return isUncached(getStorageAccountType()) ? CachingTypes.NONE.toString() : getDiskCache();
    }

    private static boolean isUncached(String storageAccountType) {
        return DiskSkuTypes.PREMIUM_V2_LRS.toString().equalsIgnoreCase(storageAccountType)
                || DiskSkuTypes.ULTRA_SSD_LRS.toString().equalsIgnoreCase(storageAccountType);
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<DataDisk> {

        @Override
        public String getDisplayName() {
            return "Data Disk";
        }

        public ListBoxModel doFillDiskCacheItems() {
            ListBoxModel model = new ListBoxModel();
            model.add("--- Select Disk Cache ---", "");

            model.add(CachingTypes.NONE.toString());
            model.add(CachingTypes.READ_ONLY.toString());
            model.add(CachingTypes.READ_WRITE.toString());
            return model;
        }

        public ListBoxModel doFillStorageAccountTypeItems() {
            ListBoxModel model = new ListBoxModel();
            model.add("--- Select Storage Account Type ---", "");

            model.add(DiskSkuTypes.STANDARD_LRS.toString());
            model.add(DiskSkuTypes.STANDARD_SSD_LRS.toString());
            model.add(DiskSkuTypes.PREMIUM_LRS.toString());
            model.add(DiskSkuTypes.PREMIUM_V2_LRS.toString());
            model.add(DiskSkuTypes.ULTRA_SSD_LRS.toString());
            return model;
        }

        @POST
        public FormValidation doCheckDiskSize(@QueryParameter String value) {
            try {
                int diskSize = Integer.parseInt(value);
                if (diskSize < 1) {
                    return FormValidation.error("Disk size must be greater than 0 GB");
                }
            } catch (NumberFormatException e) {
                return FormValidation.error("Disk size must be a valid integer");
            }
            return FormValidation.ok();
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the number
        public FormValidation doCheckIops(@QueryParameter String value, @QueryParameter String storageAccountType) {
            return checkPerformance(value, storageAccountType);
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the number
        public FormValidation doCheckThroughputMBps(@QueryParameter String value,
                                                    @QueryParameter String storageAccountType) {
            return checkPerformance(value, storageAccountType);
        }

        private static FormValidation checkPerformance(String value, String storageAccountType) {
            if (StringUtils.isBlank(value)) {
                return FormValidation.ok();
            }
            try {
                if (Integer.parseInt(value.trim()) < 1) {
                    return FormValidation.error("Must be a whole number greater than 0, or empty for the default");
                }
            } catch (NumberFormatException e) {
                return FormValidation.error("Must be a whole number greater than 0, or empty for the default");
            }
            if (!isUncached(storageAccountType)) {
                return FormValidation.warning("Only Premium SSD v2 (PremiumV2_LRS) and Ultra (UltraSSD_LRS) disks "
                        + "can set their performance, so this is ignored");
            }
            return FormValidation.ok();
        }

        @POST
        public FormValidation doCheckStorageAccountType(
                @QueryParameter String value,
                @QueryParameter String diskCache) {
            if (StringUtils.isBlank(value)) {
                return FormValidation.ok();
            }

            if (isUncached(value) && !StringUtils.isBlank(diskCache)
                    && !CachingTypes.NONE.toString().equalsIgnoreCase(diskCache)) {
                return FormValidation.error("Disk caching is not supported for the selected storage account type."
                        + " Please select 'None' for Disk Cache.");
            }

            return FormValidation.ok();
        }
    }
}
