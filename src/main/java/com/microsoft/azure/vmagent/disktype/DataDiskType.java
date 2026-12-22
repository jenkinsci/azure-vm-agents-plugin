package com.microsoft.azure.vmagent.disktype;

import com.azure.resourcemanager.compute.models.CachingTypes;
import com.azure.resourcemanager.compute.models.DiskSkuTypes;
import com.azure.resourcemanager.compute.models.DiskStorageAccountTypes;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import java.io.Serializable;
import java.util.Objects;
import org.apache.commons.lang3.StringUtils;

/**
 * The type of a managed data disk, with the settings that only that type has.
 */
public abstract class DataDiskType extends AbstractDescribableImpl<DataDiskType> implements Serializable {

    private static final long serialVersionUID = 1L;

    // the order of the types in the form, from the cheapest
    static final int ORDER_STANDARDHDD = 5;
    static final int ORDER_STANDARDSSD = 4;
    static final int ORDER_PREMIUMSSD = 3;
    static final int ORDER_PREMIUMSSDV2 = 2;
    static final int ORDER_ULTRADISK = 1;

    /**
     * @return the SKU of the disk, such as {@code Premium_LRS}
     */
    public abstract String getSku();

    /**
     * @return the caching of the disk
     */
    public String getDiskCache() {
        return CachingTypes.NONE.toString();
    }

    /**
     * @return the read-write IOPS of the disk, null for the default for its size
     */
    @CheckForNull
    public Integer getIops() {
        return null;
    }

    /**
     * @return the read-write throughput in MB/s of the disk, null for the default for its size
     */
    @CheckForNull
    public Integer getThroughputMBps() {
        return null;
    }

    /**
     * @return the type of a disk configured before disk types, by its SKU; a Standard HDD disk if it had none
     *     or one that isn't known
     */
    public static DataDiskType of(@CheckForNull String sku, @CheckForNull String diskCache, @CheckForNull Integer iops,
                                  @CheckForNull Integer throughputMBps) {
        PerformanceDataDiskType performance = null;
        CachedDataDiskType cached;
        if (DiskSkuTypes.ULTRA_SSD_LRS.toString().equalsIgnoreCase(sku)) {
            performance = new UltraDisk();
        } else if (DiskSkuTypes.PREMIUM_V2_LRS.toString().equalsIgnoreCase(sku)) {
            performance = new PremiumSSDv2();
        }
        if (performance != null) {
            performance.setIops(iops);
            performance.setThroughputMBps(throughputMBps);
            return performance;
        }
        ZoneRedundantDataDiskType redundant = null;
        if (DiskSkuTypes.PREMIUM_LRS.toString().equalsIgnoreCase(sku)
                || DiskStorageAccountTypes.PREMIUM_ZRS.toString().equalsIgnoreCase(sku)) {
            redundant = new PremiumSSD();
        } else if (DiskSkuTypes.STANDARD_SSD_LRS.toString().equalsIgnoreCase(sku)
                || DiskStorageAccountTypes.STANDARD_SSD_ZRS.toString().equalsIgnoreCase(sku)) {
            redundant = new StandardSSD();
        }
        if (redundant != null) {
            redundant.setZoneRedundant(StringUtils.endsWithIgnoreCase(sku, "_ZRS"));
            cached = redundant;
        } else {
            cached = new StandardHDD();
        }
        cached.setDiskCache(diskCache);
        return cached;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DataDiskType other && getClass() == other.getClass()
                && StringUtils.equals(getSku(), other.getSku())
                && StringUtils.equals(getDiskCache(), other.getDiskCache())
                && Objects.equals(getIops(), other.getIops())
                && Objects.equals(getThroughputMBps(), other.getThroughputMBps());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getSku(), getDiskCache(), getIops(), getThroughputMBps());
    }

    /**
     * The descriptor of a disk type.
     */
    public abstract static class DataDiskTypeDescriptor extends Descriptor<DataDiskType> {
    }
}
