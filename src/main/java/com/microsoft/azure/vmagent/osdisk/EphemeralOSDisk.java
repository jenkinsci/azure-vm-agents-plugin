package com.microsoft.azure.vmagent.osdisk;

import com.microsoft.azure.vmagent.Messages;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.Util;
import hudson.util.ListBoxModel;
import java.io.Serial;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.verb.POST;

/**
 * An OS disk on the VM host instead of a managed disk: faster and free, but lost when the VM is stopped.
 */
public class EphemeralOSDisk extends OSDisk {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Where the disk goes, such as {@code NvmeDisk}; null leaves it to Azure.
     */
    private String placement;

    @DataBoundConstructor
    public EphemeralOSDisk() {
    }

    @CheckForNull
    public String getPlacement() {
        return placement;
    }

    @DataBoundSetter
    public void setPlacement(String placement) {
        this.placement = Util.fixEmptyAndTrim(placement);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof EphemeralOSDisk other && getSize() == other.getSize()
                && Objects.equals(placement, other.placement);
    }

    @Override
    public int hashCode() {
        return Objects.hash(getSize(), placement);
    }

    @Extension(ordinal = OSDisk.ORDER_EPHEMERAL)
    @Symbol("ephemeral")
    public static class DescriptorImpl extends OSDiskDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.OS_Disk_Ephemeral();
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // a fixed list
        public ListBoxModel doFillPlacementItems() {
            ListBoxModel model = new ListBoxModel();
            model.add(Messages.Ephemeral_OS_Disk_Placement_Default(), "");
            model.add(Messages.Ephemeral_OS_Disk_Placement_ResourceDisk(), "ResourceDisk");
            model.add(Messages.Ephemeral_OS_Disk_Placement_CacheDisk(), "CacheDisk");
            model.add(Messages.Ephemeral_OS_Disk_Placement_NvmeDisk(), "NvmeDisk");
            return model;
        }
    }
}
