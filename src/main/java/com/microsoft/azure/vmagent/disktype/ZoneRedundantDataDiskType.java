package com.microsoft.azure.vmagent.disktype;

import org.kohsuke.stapler.DataBoundSetter;

/**
 * A type of disk that can be cached, and that can keep copies in more than one availability zone.
 */
public abstract class ZoneRedundantDataDiskType extends CachedDataDiskType {

    private static final long serialVersionUID = 1L;

    private boolean zoneRedundant;

    /**
     * @return whether the disk keeps copies in three availability zones of its region, rather than in one data
     *     center
     */
    public boolean isZoneRedundant() {
        return zoneRedundant;
    }

    @DataBoundSetter
    public void setZoneRedundant(boolean zoneRedundant) {
        this.zoneRedundant = zoneRedundant;
    }
}
