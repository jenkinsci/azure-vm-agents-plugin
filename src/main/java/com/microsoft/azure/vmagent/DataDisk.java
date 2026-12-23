package com.microsoft.azure.vmagent;

import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import com.microsoft.azure.vmagent.disktype.DataDiskType;
import com.microsoft.azure.vmagent.disktype.PerformanceDataDiskType;
import com.microsoft.azure.vmagent.disktype.ZoneRedundantDataDiskType;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.model.Describable;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import java.io.Serializable;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

public class DataDisk implements Describable<DataDisk>, Serializable {

    private static final long serialVersionUID = -9077525603499087689L;

    private static final Pattern SOURCE_RESOURCE_ID = Pattern.compile(
            "/subscriptions/[^/]+/resourceGroups/[^/]+/providers/Microsoft\\.Compute/(snapshots|disks)/[^/]+",
            Pattern.CASE_INSENSITIVE);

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





    /** The snapshot or managed disk the disk starts as a copy of; null for an empty disk. */
    private String sourceResourceId;

    @CheckForNull
    public String getSourceResourceId() {
        return sourceResourceId;
    }

    @DataBoundSetter
    public void setSourceResourceId(String sourceResourceId) {
        this.sourceResourceId = StringUtils.trimToNull(sourceResourceId);
    }

    /**
     * @return whether the disk starts as a copy of a snapshot or managed disk
     */
    public boolean hasSource() {
        return sourceResourceId != null;
    }

    /**
     * @return whether the ID is that of a snapshot or managed disk
     */
    public static boolean isSourceResourceId(String id) {
        return id != null && SOURCE_RESOURCE_ID.matcher(id).matches();
    }

    /**
     * @return whether the disk sets its own performance, which a VM can only do for a disk created on its own and
     *     attached
     */
    public boolean hasPerformance() {
        return getDiskType().getIops() != null || getDiskType().getThroughputMBps() != null;
    }

    /**
     * @return whether the disk is created on its own and attached to the VM: to set its performance or copy a
     *     snapshot or disk, which a VM can't do for the disks it creates
     */
    public boolean isStandalone() {
        return hasPerformance() || hasSource();
    }

    /**
     * @return whether the disk is kept in one availability zone, and so must be in the zone of a zonal VM; a
     *     zone-redundant disk is regional and attaches to a VM in any zone
     */
    public boolean isZonal() {
        return !(getDiskType() instanceof ZoneRedundantDataDiskType type && type.isZoneRedundant());
    }

    /**
     * @return whether the disk is a Premium SSD v2 or Ultra disk, which are zonal and have no caching
     */
    public boolean isUncached() {
        return getDiskType() instanceof PerformanceDataDiskType;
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
        return o instanceof DataDisk other && diskSize == other.diskSize && getDiskType().equals(other.getDiskType())
                // Azure resource IDs are the same whatever their case
                && StringUtils.equalsIgnoreCase(sourceResourceId, other.sourceResourceId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(diskSize, getDiskType(),
                sourceResourceId == null ? null : sourceResourceId.toLowerCase(Locale.ROOT));
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<DataDisk> {

        @Override
        public String getDisplayName() {
            return "Data Disk";
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the number
        public FormValidation doCheckDiskSize(@QueryParameter String value,
                                              @QueryParameter String sourceResourceId) {
            boolean copy = StringUtils.isNotBlank(sourceResourceId);
            try {
                int diskSize = Integer.parseInt(StringUtils.trimToEmpty(value));
                if (diskSize < 0 || diskSize == 0 && !copy) {
                    return FormValidation.error(copy
                            ? "Disk size must be 0 for the size of the snapshot or disk, or greater"
                            : "Disk size must be greater than 0 GB");
                }
                if (copy && diskSize > 0) {
                    return FormValidation.warning("The copy is grown to this size, and fails to deploy if the "
                            + "snapshot or disk is larger. Use 0 to keep its size.");
                }
            } catch (NumberFormatException e) {
                return FormValidation.error("Disk size must be a valid integer");
            }
            return FormValidation.ok();
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the format of the ID
        public FormValidation doCheckSourceResourceId(@QueryParameter String value) {
            if (StringUtils.isBlank(value) || isSourceResourceId(value.trim())) {
                return FormValidation.ok();
            }
            return FormValidation.error("Must be the resource ID of a snapshot or managed disk, such as "
                    + "/subscriptions/<subscription>/resourceGroups/<group>/providers/Microsoft.Compute/snapshots/"
                    + "<name>");
        }
    }
}
