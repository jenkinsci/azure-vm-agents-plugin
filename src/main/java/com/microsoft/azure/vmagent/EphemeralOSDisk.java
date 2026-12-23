package com.microsoft.azure.vmagent;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.util.ListBoxModel;
import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.verb.POST;

/**
 * An OS disk on the VM host instead of a managed disk: faster and free, but lost when the VM is stopped.
 */
public class EphemeralOSDisk extends AbstractDescribableImpl<EphemeralOSDisk> implements Serializable {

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
        return o instanceof EphemeralOSDisk other && Objects.equals(placement, other.placement);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(placement);
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<EphemeralOSDisk> {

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
