package com.microsoft.azure.vmagent.identity;

import com.microsoft.azure.vmagent.Messages;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import java.io.Serial;
import java.io.Serializable;
import java.util.Locale;
import java.util.Objects;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * A user assigned managed identity that the agents' VMs have.
 */
public class UserAssignedIdentity extends AbstractDescribableImpl<UserAssignedIdentity> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * The identity's resource ID.
     */
    private final String id;

    @DataBoundConstructor
    public UserAssignedIdentity(String id) {
        this.id = Util.fixEmptyAndTrim(id);
    }

    @CheckForNull
    public String getId() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        // resource IDs are the same whatever their case
        return o instanceof UserAssignedIdentity other
                && (id == null ? other.id == null : id.equalsIgnoreCase(other.id));
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id == null ? null : id.toLowerCase(Locale.ROOT));
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<UserAssignedIdentity> {

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only looks at the submitted value
        public FormValidation doCheckId(@QueryParameter String value) {
            return Util.fixEmptyAndTrim(value) == null
                    ? FormValidation.error(Messages.User_Assigned_Identity_Required()) : FormValidation.ok();
        }
    }
}
