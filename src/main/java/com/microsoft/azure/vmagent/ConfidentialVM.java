package com.microsoft.azure.vmagent;

import hudson.Extension;
import hudson.RelativePath;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * Deploys the agents as Azure confidential VMs, whose memory is encrypted by the processor (AMD SEV-SNP or Intel
 * TDX). It takes the place of trusted launch: a confidential VM has secure boot and a vTPM too.
 */
public class ConfidentialVM extends AbstractDescribableImpl<ConfidentialVM> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Only the VM guest state (vTPM and UEFI state) is encrypted confidentially. */
    public static final String VM_GUEST_STATE_ONLY = "VMGuestStateOnly";

    /** The OS disk is encrypted confidentially too, with a key bound to the VM's vTPM. */
    public static final String DISK_WITH_VM_GUEST_STATE = "DiskWithVMGuestState";

    /**
     * The OS disk's {@code securityEncryptionType}; null for {@link #VM_GUEST_STATE_ONLY}.
     */
    private String securityEncryptionType;

    @DataBoundConstructor
    public ConfidentialVM() {
    }

    public String getSecurityEncryptionType() {
        return securityEncryptionType == null ? VM_GUEST_STATE_ONLY : securityEncryptionType;
    }

    @DataBoundSetter
    public void setSecurityEncryptionType(String securityEncryptionType) {
        this.securityEncryptionType = Util.fixEmptyAndTrim(securityEncryptionType);
    }

    /**
     * @return whether the OS disk is encrypted confidentially, not only the VM guest state
     */
    public boolean encryptsOSDisk() {
        return DISK_WITH_VM_GUEST_STATE.equals(getSecurityEncryptionType());
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ConfidentialVM other
                && Objects.equals(getSecurityEncryptionType(), other.getSecurityEncryptionType());
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(getSecurityEncryptionType());
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<ConfidentialVM> {

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // a fixed list
        public ListBoxModel doFillSecurityEncryptionTypeItems() {
            ListBoxModel model = new ListBoxModel();
            model.add(Messages.Confidential_VM_Guest_State_Only(), VM_GUEST_STATE_ONLY);
            model.add(Messages.Confidential_VM_Disk_With_Guest_State(), DISK_WITH_VM_GUEST_STATE);
            return model;
        }

        /**
         * Checks the settings of the template that can't go with a confidential VM. Those of the ephemeral OS disk
         * are checked when the agents are deployed.
         */
        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only looks at the submitted values
        public FormValidation doCheckSecurityEncryptionType(
                @QueryParameter String value,
                @RelativePath("..") @QueryParameter boolean trustedLaunch,
                @RelativePath("..") @QueryParameter boolean acceleratedNetworking,
                @RelativePath("..") @QueryParameter String diskEncryptionSetId) {
            if (trustedLaunch) {
                return FormValidation.error(Messages.Confidential_VM_Not_Trusted_Launch());
            }
            if (acceleratedNetworking) {
                return FormValidation.error(Messages.Confidential_VM_No_Accelerated_Networking());
            }
            if (Util.fixEmptyAndTrim(diskEncryptionSetId) != null && !DISK_WITH_VM_GUEST_STATE.equals(value)) {
                return FormValidation.error(Messages.Confidential_VM_Disk_Encryption_Set_Needs_OS_Disk_Encryption());
            }
            return FormValidation.ok();
        }
    }
}
