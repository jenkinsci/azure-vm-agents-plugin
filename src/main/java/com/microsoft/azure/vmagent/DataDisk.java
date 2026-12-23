package com.microsoft.azure.vmagent;

import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import com.microsoft.azure.vmagent.disktype.DataDiskType;
import hudson.Extension;
import hudson.model.Describable;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import java.io.Serializable;
import java.util.Objects;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

public class DataDisk implements Describable<DataDisk>, Serializable {

    private static final long serialVersionUID = -9077525603499087689L;

    private final int diskSize;

    private DataDiskType diskType;

    // the settings of a disk saved before disk types, which make its type when it is read
    private String diskCache;
    private String storageAccountType;
    private Integer iops;
    private Integer throughputMBps;

    @DataBoundConstructor
    public DataDisk(int diskSize) {
        this.diskSize = diskSize;
        // a Standard HDD disk, kept so that changes to its settings stay
        this.diskType = DataDiskType.of(null, null, null, null);
    }

    /**
     * A disk of the type with the SKU, such as {@code Premium_LRS}.
     */
    public DataDisk(int diskSize, String diskCache, String storageAccountType) {
        this(diskSize);
        this.diskType = DataDiskType.of(storageAccountType, diskCache, null, null);
    }

    protected Object readResolve() {
        diskType = getDiskType();
        diskCache = null;
        storageAccountType = null;
        iops = null;
        throughputMBps = null;
        return this;
    }

    public int getDiskSize() {
        return this.diskSize;
    }

    /**
     * @return the type of the disk, a Standard HDD disk if it has none
     */
    public DataDiskType getDiskType() {
        return diskType != null ? diskType : DataDiskType.of(storageAccountType, diskCache, iops, throughputMBps);
    }

    @DataBoundSetter
    public void setDiskType(DataDiskType diskType) {
        this.diskType = diskType;
    }

    /**
     * @return the caching of the disk's type
     * @deprecated the caching is a setting of the disk's type, see {@link #getDiskType()}
     */
    @Deprecated
    public String getDiskCache() {
        return getDiskType().getDiskCache();
    }

    /**
     * @return the SKU of the disk's type, such as {@code Premium_LRS}
     * @deprecated see {@link #getDiskType()}
     */
    @Deprecated
    public String getStorageAccountType() {
        return getDiskType().getSku();
    }





    /**
     * @return whether the disk sets its own performance, which a VM can only do for a disk created on its own and
     *     attached
     */
    public boolean hasPerformance() {
        return getDiskType().getIops() != null || getDiskType().getThroughputMBps() != null;
    }

    /**
     * @return whether the disk is an Ultra disk, which the VM must be enabled for
     */
    public boolean isUltra() {
        return DiskSkuTypes.ULTRA_SSD_LRS.toString().equalsIgnoreCase(getDiskType().getSku());
    }

    /**
     * @return the caching to deploy: Premium SSD v2 and Ultra disks have none
     */
    public String getDeployedDiskCache() {
        return getDiskType().getDiskCache();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DataDisk other && diskSize == other.diskSize && getDiskType().equals(other.getDiskType());
    }

    @Override
    public int hashCode() {
        return Objects.hash(diskSize, getDiskType());
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<DataDisk> {

        @Override
        public String getDisplayName() {
            return "Data Disk";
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
    }
}
