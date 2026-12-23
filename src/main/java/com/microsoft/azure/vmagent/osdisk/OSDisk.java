package com.microsoft.azure.vmagent.osdisk;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import java.io.Serial;
import java.io.Serializable;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * The OS disk of the agents: a managed disk, or an ephemeral disk on the VM host.
 */
public abstract class OSDisk extends AbstractDescribableImpl<OSDisk> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    // the order of the kinds in the form
    static final int ORDER_MANAGED = 2;
    static final int ORDER_EPHEMERAL = 1;

    /**
     * The size in GB; 0 for the image's size.
     */
    private int size;

    public int getSize() {
        return size;
    }

    @DataBoundSetter
    public void setSize(int size) {
        this.size = Math.max(size, 0);
    }

    /**
     * @return the OS disk of a template configured before OS disks had settings of their own, null for a managed
     *     disk with the default settings
     */
    @CheckForNull
    public static OSDisk of(@CheckForNull EphemeralOSDisk ephemeral, int size,
                            @CheckForNull String storageAccountType) {
        OSDisk disk;
        if (ephemeral != null) {
            // an ephemeral disk is on the VM host, and has no storage account type of its own; a copy, as templates
            // saved by the builder can share one
            EphemeralOSDisk copy = new EphemeralOSDisk();
            copy.setPlacement(ephemeral.getPlacement());
            disk = copy;
        } else if (size > 0 || Util.fixEmptyAndTrim(storageAccountType) != null) {
            ManagedOSDisk managed = new ManagedOSDisk();
            managed.setStorageAccountType(storageAccountType);
            disk = managed;
        } else {
            return null;
        }
        disk.setSize(size);
        return disk;
    }

    /**
     * The descriptor of a kind of OS disk.
     */
    public abstract static class OSDiskDescriptor extends Descriptor<OSDisk> {
    }
}
